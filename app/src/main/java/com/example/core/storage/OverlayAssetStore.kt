package com.example.core.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import java.io.File
import java.io.FileOutputStream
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
     * app-private storage under a content-hash filename.
     */
    fun importFromUri(context: Context, uri: Uri): AppResult<ImportedOverlayAsset> {
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (t: Throwable) {
            return AppResult.Error("Could not read selected photo.", cause = t, reason = ErrorReason.IO_FAILURE)
        } ?: return AppResult.Error("Selected photo is unavailable.", reason = ErrorReason.IO_FAILURE)

        if (bytes.isEmpty()) {
            return AppResult.Error("Selected photo is empty.", reason = ErrorReason.CORRUPTED_IMAGE)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) {
            return AppResult.Error("Unsupported image format.", reason = ErrorReason.UNSUPPORTED_MIME)
        }

        val sample = computeSampleSize(srcW, srcH, MAX_LONG_EDGE_PX)
        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: return AppResult.Error("Could not decode selected photo.", reason = ErrorReason.CORRUPTED_IMAGE)

        val finalBmp = scaleDownIfNeeded(decoded, MAX_LONG_EDGE_PX)
        if (finalBmp !== decoded) decoded.recycle()

        val hasAlpha = finalBmp.hasAlpha() && detectTransparency(finalBmp)
        val ext = if (hasAlpha) "png" else "jpg"
        val digest = sha256Hex(bytes).take(24)
        val assetId = "$digest.$ext"
        val outFile = File(rootDir(context), assetId)

        if (!outFile.exists()) {
            val tmpFile = File(rootDir(context), "$assetId.tmp")
            try {
                FileOutputStream(tmpFile).use { fos ->
                    if (hasAlpha) {
                        finalBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    } else {
                        finalBmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
                    }
                    fos.flush()
                }
                if (!tmpFile.renameTo(outFile)) {
                    tmpFile.copyTo(outFile, overwrite = true)
                    tmpFile.delete()
                }
            } catch (t: Throwable) {
                tmpFile.delete()
                finalBmp.recycle()
                return AppResult.Error("Failed saving second photo.", cause = t, reason = ErrorReason.IO_FAILURE)
            }
        }
        val w = finalBmp.width
        val h = finalBmp.height
        finalBmp.recycle()
        return AppResult.Success(ImportedOverlayAsset(assetId, w, h, hasAlpha))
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

    private fun computeSampleSize(w: Int, h: Int, maxEdge: Int): Int {
        var sample = 1
        var longEdge = max(w, h)
        while (longEdge / sample > maxEdge * 2) {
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

    private fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
