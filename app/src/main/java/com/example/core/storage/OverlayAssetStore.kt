package com.example.core.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.common.StreamSizeLimitExceededException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

data class ImportedOverlayAsset(
    val assetId: String,
    val width: Int,
    val height: Int,
    val hasAlpha: Boolean
) {
    val aspectRatio: Float
        get() = if (height > 0) width.toFloat() / height.toFloat() else 1f
}

/**
 * Manages app-private secondary photo assets used by Double Exposure.
 * Files are content-hash named, capped to 4096 px long edge, saved as JPEG q95 (or PNG when alpha
 * is present), and pruned automatically when drafts/snapshots/history no longer reference them.
 */
object OverlayAssetStore {

    const val DIR_NAME = "overlay_assets"
    const val MAX_LONG_EDGE_PX = 4096
    const val JPEG_QUALITY = 95
    const val MAX_IMPORT_BYTES = 50L * 1024L * 1024L

    private val SAFE_ID_REGEX = Regex("^[a-f0-9]{12,64}\\.(jpg|png)$")

    fun rootDir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun isValidAssetId(assetId: String): Boolean = SAFE_ID_REGEX.matches(assetId)

    fun resolveFile(context: Context, assetId: String): File? =
        resolveFileInRoot(rootDir(context), assetId)

    /** Pure-JVM overload for testing path traversal safety and missing-asset handling. */
    fun resolveFileInRoot(root: File, assetId: String): File? {
        val clean = assetId.trim()
        if (!isValidAssetId(clean)) return null
        val candidate = File(root, clean)
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val canonicalFile = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        if (canonicalFile.parentFile != canonicalRoot) return null
        return candidate.takeIf { it.exists() && it.isFile }
    }

    /**
     * Copies and downsizes (long edge <= 4096 px) the picked system Photo Picker URI into
     * app-private storage under a content-hash filename without buffering unbounded bytes in RAM.
     */
    fun importFromUri(context: Context, uri: Uri): AppResult<ImportedOverlayAsset> {
        val root = rootDir(context)
        val srcTmpFile = try {
            File.createTempFile("overlay_import_", ".tmp", root)
        } catch (t: Throwable) {
            return AppResult.Error("Could not prepare temp file for photo.", cause = t, reason = ErrorReason.IO_FAILURE)
        }

        var decoded: Bitmap? = null
        var finalBmp: Bitmap? = null
        try {
            val digestHex = try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    copyStreamBoundedWithSha256(input, srcTmpFile, MAX_IMPORT_BYTES)
                }
            } catch (e: StreamSizeLimitExceededException) {
                return AppResult.Error(
                    "Selected photo exceeds the 50 MB size limit.",
                    cause = e,
                    reason = ErrorReason.IO_FAILURE
                )
            } catch (t: Throwable) {
                return AppResult.Error("Could not read selected photo.", cause = t, reason = ErrorReason.IO_FAILURE)
            } ?: return AppResult.Error("Selected photo is unavailable.", reason = ErrorReason.IO_FAILURE)

            if (srcTmpFile.length() == 0L) {
                return AppResult.Error("Selected photo is empty.", reason = ErrorReason.CORRUPTED_IMAGE)
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(srcTmpFile.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) {
                return AppResult.Error("Unsupported image format.", reason = ErrorReason.UNSUPPORTED_MIME)
            }

            val sample = computeSampleSize(srcW, srcH, MAX_LONG_EDGE_PX)
            decoded = BitmapFactory.decodeFile(
                srcTmpFile.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            ) ?: return AppResult.Error("Could not decode selected photo.", reason = ErrorReason.CORRUPTED_IMAGE)

            val scaled = scaleDownIfNeeded(decoded, MAX_LONG_EDGE_PX)
            finalBmp = scaled
            if (scaled !== decoded) {
                decoded.recycle()
                decoded = null
            }

            val hasAlpha = scaled.hasAlpha() && detectTransparency(scaled)
            val ext = if (hasAlpha) "png" else "jpg"
            val assetId = "${digestHex.take(24)}.$ext"
            val outFile = File(root, assetId)

            if (!outFile.exists()) {
                val outTmpFile = File(root, "$assetId.tmp")
                try {
                    val compressed = FileOutputStream(outTmpFile).use { fos ->
                        val ok = if (hasAlpha) {
                            scaled.compress(Bitmap.CompressFormat.PNG, 100, fos)
                        } else {
                            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
                        }
                        fos.flush()
                        ok
                    }
                    if (!compressed) {
                        outTmpFile.delete()
                        return AppResult.Error("Failed encoding second photo.", reason = ErrorReason.IO_FAILURE)
                    }
                    if (!outTmpFile.renameTo(outFile)) {
                        outTmpFile.copyTo(outFile, overwrite = true)
                        outTmpFile.delete()
                    }
                } catch (t: Throwable) {
                    outTmpFile.delete()
                    return AppResult.Error("Failed saving second photo.", cause = t, reason = ErrorReason.IO_FAILURE)
                }
            }
            return AppResult.Success(ImportedOverlayAsset(assetId, scaled.width, scaled.height, hasAlpha))
        } finally {
            finalBmp?.let { if (!it.isRecycled) it.recycle() }
            decoded?.let { if (!it.isRecycled) it.recycle() }
            srcTmpFile.delete()
        }
    }

    /**
     * Streams [input] into [destFile] with a hard byte cap while computing its lowercase SHA-256 hex digest.
     * Throws [StreamSizeLimitExceededException] if more than [maxBytes] bytes are read.
     */
    internal fun copyStreamBoundedWithSha256(
        input: InputStream,
        destFile: File,
        maxBytes: Long = MAX_IMPORT_BYTES
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        try {
            FileOutputStream(destFile).use { fos ->
                while (true) {
                    val remaining = maxBytes - total
                    val maxToRead = if (remaining >= buffer.size) {
                        buffer.size
                    } else {
                        (remaining.toInt() + 1).coerceAtMost(buffer.size)
                    }
                    val read = input.read(buffer, 0, maxToRead)
                    if (read == -1) break
                    if (read == 0) continue
                    total += read
                    if (total > maxBytes) {
                        throw StreamSizeLimitExceededException(maxBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    }
                    md.update(buffer, 0, read)
                    fos.write(buffer, 0, read)
                }
                fos.flush()
            }
        } catch (t: Throwable) {
            destFile.delete()
            throw t
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Loads an overlay bitmap capped to [maxLongEdgePx] for GL upload or export. */
    fun loadBitmap(context: Context, assetId: String, maxLongEdgePx: Int = 2048): Bitmap? {
        val file = resolveFile(context, assetId) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxLongEdgePx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    /** Removes any unreferenced overlay files from app-private storage. */
    fun pruneOrphans(context: Context, referencedAssetIds: Set<String>): Int =
        pruneOrphansInRoot(rootDir(context), referencedAssetIds)

    /** Pure-JVM overload for deterministic orphan cleanup tests. */
    fun pruneOrphansInRoot(root: File, referencedAssetIds: Set<String>): Int {
        if (!root.exists() || !root.isDirectory) return 0
        val children = root.listFiles() ?: return 0
        var deleted = 0
        for (file in children) {
            if (file.isFile && file.name !in referencedAssetIds && !file.name.endsWith(".tmp")) {
                if (file.delete()) deleted++
            }
        }
        return deleted
    }

    internal fun computeSampleSize(w: Int, h: Int, maxEdge: Int): Int {
        if (maxEdge <= 0) return 1
        var sample = 1
        val longEdge = max(w, h)
        while (longEdge / (sample * 2) >= maxEdge) {
            sample *= 2
        }
        return sample
    }

    private fun scaleDownIfNeeded(bmp: Bitmap, maxEdge: Int): Bitmap {
        val longEdge = max(bmp.width, bmp.height)
        if (longEdge <= maxEdge) return bmp
        val factor = maxEdge.toFloat() / longEdge.toFloat()
        val nw = (bmp.width * factor).roundToInt().coerceAtLeast(1)
        val nh = (bmp.height * factor).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, nw, nh, true)
    }

    private fun detectTransparency(bmp: Bitmap): Boolean {
        val stepX = max(1, bmp.width / 32)
        val stepY = max(1, bmp.height / 32)
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                if (((bmp.getPixel(x, y) ushr 24) and 0xFF) < 250) return true
                x += stepX
            }
            y += stepY
        }
        return false
    }
}
