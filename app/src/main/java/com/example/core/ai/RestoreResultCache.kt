package com.example.core.ai

import com.example.core.common.AppConstants
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Enforces the 24 MP uniform upscale cap so large photos offer the highest valid factor
 * instead of failing or allocating unbounded buffers.
 */
data class RestoreUpscalePlan(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val requestedScale: Int,
    val effectiveScaleFloat: Float,
    val effectiveScaleLabel: String,
    val outputWidth: Int,
    val outputHeight: Int,
    val wasCapped: Boolean
) {
    val outputPixels: Long get() = outputWidth.toLong() * outputHeight.toLong()
    val resolutionLabel: String get() = "${outputWidth}×${outputHeight}"
}

object RestoreUpscalePolicy {
    const val MAX_UPSCALE_OUTPUT_PIXELS: Long = 24_000_000L

    fun computePlan(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedScale: Int,
        maxOutputPixels: Long = MAX_UPSCALE_OUTPUT_PIXELS
    ): RestoreUpscalePlan {
        val srcW = sourceWidth.coerceAtLeast(1)
        val srcH = sourceHeight.coerceAtLeast(1)
        val req = requestedScale.coerceIn(1, 4)
        val safeMaxPx = maxOutputPixels.coerceAtLeast(srcW.toLong() * srcH.toLong())
        if (req <= 1) {
            return RestoreUpscalePlan(
                sourceWidth = srcW,
                sourceHeight = srcH,
                requestedScale = req,
                effectiveScaleFloat = 1f,
                effectiveScaleLabel = "1x",
                outputWidth = srcW,
                outputHeight = srcH,
                wasCapped = false
            )
        }
        val desiredPx = (srcW.toLong() * req.toLong()) * (srcH.toLong() * req.toLong())
        if (desiredPx <= safeMaxPx) {
            val outW = srcW * req
            val outH = srcH * req
            return RestoreUpscalePlan(
                sourceWidth = srcW,
                sourceHeight = srcH,
                requestedScale = req,
                effectiveScaleFloat = req.toFloat(),
                effectiveScaleLabel = "${req}x",
                outputWidth = outW,
                outputHeight = outH,
                wasCapped = false
            )
        }
        val maxFactor = sqrt(safeMaxPx.toDouble() / (srcW.toDouble() * srcH.toDouble()))
            .coerceIn(1.0, req.toDouble())
        var outW = max(srcW, floor(srcW * maxFactor).toInt())
        var outH = max(srcH, floor(srcH * maxFactor).toInt())
        // Guard rounding so outputPixels never exceeds safeMaxPx when src itself fits.
        while (outW.toLong() * outH.toLong() > safeMaxPx && (outW > srcW || outH > srcH)) {
            if (outW >= outH && outW > srcW) outW-- else if (outH > srcH) outH-- else break
        }
        val applied = (outW.toDouble() / srcW.toDouble()).toFloat().coerceAtLeast(1f)
        val label = if (applied >= req - 0.02f) {
            "${req}x"
        } else {
            String.format(Locale.US, "%.2fx", applied)
        }
        return RestoreUpscalePlan(
            sourceWidth = srcW,
            sourceHeight = srcH,
            requestedScale = req,
            effectiveScaleFloat = applied,
            effectiveScaleLabel = label,
            outputWidth = outW,
            outputHeight = outH,
            wasCapped = applied < req - 0.02f
        )
    }
}

/**
 * Deterministic SHA-256 cache key for derived AI/Classic Restore outputs.
 */
object RestoreCacheKey {
    fun compute(
        sourceFingerprint: String,
        modelSha256: String,
        mode: AiRestoreMode,
        scaleFactor: Int,
        maskHash: String
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val payload = listOf(
            "v1",
            sourceFingerprint.trim(),
            modelSha256.trim().lowercase(Locale.ROOT),
            mode.id,
            scaleFactor.coerceIn(1, 4).toString(),
            maskHash.trim()
        ).joinToString("|")
        val hash = digest.digest(payload.toByteArray(Charsets.UTF_8))
        return buildString(32) {
            for (i in 0 until 16) {
                append(String.format(Locale.US, "%02x", hash[i].toInt() and 0xFF))
            }
        }
    }

    fun hashMaskStack(maskStack: NodeMaskStack?): String {
        if (maskStack == null || !maskStack.hasActiveMask) return "full"
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("inv=${maskStack.inverted};op=${maskStack.opacity};".toByteArray(Charsets.UTF_8))
        for (c in maskStack.components) {
            if (!c.isEnabled) continue
            val detail = when (c) {
                is MaskComponent.RadialGradient -> "${c.centerX},${c.centerY},${c.radiusX},${c.radiusY},${c.rotationDeg},${c.feather}"
                is MaskComponent.LinearGradient -> "${c.startX},${c.startY},${c.endX},${c.endY},${c.feather}"
                is MaskComponent.BrushLayer -> "brush:${c.strokes.size}:${c.strokes.sumOf { it.points.size }}"
                is MaskComponent.Lasso -> "lasso:${c.points.size}"
                is MaskComponent.MagicWand -> "wand:${c.alphaB64.hashCode()}"
                is MaskComponent.SubjectSegmentation -> "seg:${c.target}:${c.alphaB64.hashCode()}"
                else -> c.toString().hashCode().toString()
            }
            val part = "${c.id}:${c.inverted}:${c.combineMode}:${c.opacity}:$detail;"
            digest.update(part.toByteArray(Charsets.UTF_8))
        }
        val hash = digest.digest()
        return buildString(16) {
            for (i in 0 until 8) {
                append(String.format(Locale.US, "%02x", hash[i].toInt() and 0xFF))
            }
        }
    }
}

data class RestoreAssetHeader(
    val key: String,
    val width: Int,
    val height: Int,
    val scaleFactor: Int,
    val usedMlModel: Boolean,
    val engineLabel: String,
    val fileSizeBytes: Long
)

/**
 * Temporary, memory-mapped/file-backed store for derived Restore results inside
 * `cacheDir/pixeledge_restore_cache/`. Nodes store only the key + metadata; missing files are
 * detected honestly so the UI prompts "Re-run Restore" and export re-runs automatically.
 */
class RestoreDerivedAssetStore(
    private val cacheRootDir: File
) {
    val storeDir: File
        get() = File(cacheRootDir, AppConstants.RESTORE_CACHE_DIR).apply { mkdirs() }

    fun fileForKey(key: String): File {
        val safeKey = key.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(64)
        require(safeKey.isNotEmpty()) { "Invalid restore cache key" }
        return File(storeDir, "$FILE_PREFIX$safeKey$FILE_EXT")
    }

    fun exists(key: String): Boolean {
        if (key.isBlank()) return false
        val f = runCatching { fileForKey(key) }.getOrNull() ?: return false
        return f.exists() && f.isFile && f.length() >= HEADER_MIN_BYTES
    }

    fun readHeader(key: String): RestoreAssetHeader? {
        if (!exists(key)) return null
        val file = fileForKey(key)
        return runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                if (!magic.contentEquals(MAGIC)) return null
                val version = input.readInt()
                if (version != FORMAT_VERSION) return null
                val width = input.readInt()
                val height = input.readInt()
                val scale = input.readInt()
                val usedMl = input.readBoolean()
                val label = input.readUTF()
                if (width <= 0 || height <= 0) return null
                RestoreAssetHeader(
                    key = key,
                    width = width,
                    height = height,
                    scaleFactor = scale.coerceIn(1, 4),
                    usedMlModel = usedMl,
                    engineLabel = label,
                    fileSizeBytes = file.length()
                )
            }
        }.getOrNull()
    }

    /**
     * Atomically writes a derived float RGB image into the restore cache using a temp file + rename.
     * Guards available disk space (+32 MiB margin) before writing so low-storage devices never corrupt cache.
     */
    fun writeImage(
        key: String,
        image: FloatRgbImage,
        scaleFactor: Int,
        usedMlModel: Boolean,
        engineLabel: String
    ): Result<RestoreAssetHeader> = runCatching {
        val dir = storeDir
        val payloadBytes = image.width.toLong() * image.height.toLong() * 3L * 4L
        val requiredBytes = payloadBytes + 4096L + FREE_SPACE_MARGIN_BYTES
        val usable = dir.usableSpace
        if (usable in 1 until requiredBytes) {
            error("Not enough free cache space to save Restore result.")
        }

        val target = fileForKey(key)
        val tmp = File(dir, "${FILE_PREFIX}${key.take(32)}_${System.nanoTime()}.tmp")
        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 64 * 1024)).use { out ->
                out.write(MAGIC)
                out.writeInt(FORMAT_VERSION)
                out.writeInt(image.width)
                out.writeInt(image.height)
                out.writeInt(scaleFactor.coerceIn(1, 4))
                out.writeBoolean(usedMlModel)
                out.writeUTF(engineLabel.take(128))
                val rgb = image.rgb
                for (i in rgb.indices) {
                    val v = rgb[i]
                    out.writeFloat(if (v.isFinite()) v else 0f)
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }

        RestoreAssetHeader(
            key = key,
            width = image.width,
            height = image.height,
            scaleFactor = scaleFactor.coerceIn(1, 4),
            usedMlModel = usedMlModel,
            engineLabel = engineLabel,
            fileSizeBytes = target.length()
        )
    }

    /**
     * Reads back a cached derived image via memory-mapped ByteBuffer (read-only) to minimize heap spikes.
     */
    fun readImage(key: String): Pair<RestoreAssetHeader, FloatRgbImage>? {
        if (!exists(key)) return null
        val file = fileForKey(key)
        return runCatching {
            val header = readHeader(key) ?: return null
            val headerByteOffset = DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                input.readInt() // version
                input.readInt() // w
                input.readInt() // h
                input.readInt() // scale
                input.readBoolean() // usedMl
                val utfLen = input.readUnsignedShort()
                4 + 4 + 4 + 4 + 4 + 1 + 2 + utfLen
            }
            val expectedFloats = header.width.toLong() * header.height.toLong() * 3L
            val expectedPayloadBytes = expectedFloats * 4L
            if (file.length() < headerByteOffset + expectedPayloadBytes) return null

            val rgb = FloatArray(expectedFloats.toInt())
            RandomAccessFile(file, "r").use { raf ->
                val channel = raf.channel
                val mapped: MappedByteBuffer = channel.map(
                    FileChannel.MapMode.READ_ONLY,
                    headerByteOffset.toLong(),
                    expectedPayloadBytes
                )
                mapped.order(ByteOrder.BIG_ENDIAN)
                mapped.asFloatBuffer().get(rgb)
            }
            header to FloatRgbImage(header.width, header.height, rgb)
        }.getOrNull()
    }

    fun delete(key: String): Boolean {
        if (key.isBlank()) return false
        return runCatching { fileForKey(key).delete() }.getOrDefault(false)
    }

    /**
     * Deletes orphaned `.rgb` / `.tmp` files whose keys are not in [activeKeys] or older than [maxAgeMs].
     */
    fun pruneOrphans(
        activeKeys: Set<String> = emptySet(),
        maxAgeMs: Long = DEFAULT_ORPHAN_AGE_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val dir = File(cacheRootDir, AppConstants.RESTORE_CACHE_DIR)
        if (!dir.exists() || !dir.isDirectory) return 0
        val activeFileNames = activeKeys
            .filter { it.isNotBlank() }
            .mapNotNull { runCatching { fileForKey(it).name }.getOrNull() }
            .toSet()

        var removed = 0
        dir.listFiles()?.forEach { child ->
            if (!child.isFile) return@forEach
            val name = child.name
            val isTemp = name.endsWith(".tmp")
            val isRestoreAsset = name.startsWith(FILE_PREFIX) && name.endsWith(FILE_EXT)
            if (!isTemp && !isRestoreAsset) return@forEach
            if (name in activeFileNames) return@forEach
            val age = (nowMs - child.lastModified()).coerceAtLeast(0L)
            if (isTemp || activeKeys.isNotEmpty() || age >= maxAgeMs) {
                if (runCatching { child.delete() }.getOrDefault(false)) {
                    removed++
                }
            }
        }
        return removed
    }

    fun totalSizeBytes(): Long {
        val dir = File(cacheRootDir, AppConstants.RESTORE_CACHE_DIR)
        if (!dir.exists() || !dir.isDirectory) return 0L
        return dir.listFiles()?.filter { it.isFile }?.sumOf { it.length().coerceAtLeast(0L) } ?: 0L
    }

    companion object {
        const val FILE_PREFIX = "pixeledge_restore_"
        const val FILE_EXT = ".rgb"
        private val MAGIC = byteArrayOf('P'.code.toByte(), 'X'.code.toByte(), 'E'.code.toByte(), 'R'.code.toByte())
        private const val FORMAT_VERSION = 1
        private const val HEADER_MIN_BYTES = 24L
        private const val FREE_SPACE_MARGIN_BYTES = 32L * 1024L * 1024L
        const val DEFAULT_ORPHAN_AGE_MS = 24L * 60L * 60L * 1000L
    }
}

/**
 * Benchmarks the first tile and extrapolates run duration before starting a long multi-tile job.
 */
object RestoreBenchmarkEstimator {
    const val DEFAULT_PROMPT_THRESHOLD_MS = 8_000L

    fun estimateDurationMs(
        singleTileMs: Long,
        totalTilesToRun: Int,
        interTileCooldownMs: Long = 0L
    ): Long {
        if (totalTilesToRun <= 0) return 0L
        val safeTileMs = singleTileMs.coerceAtLeast(1L)
        val cooldownTotal = max(0, totalTilesToRun - 1) * interTileCooldownMs.coerceAtLeast(0L)
        return safeTileMs * totalTilesToRun.toLong() + cooldownTotal
    }

    fun shouldPromptForBenchmark(
        estimatedDurationMs: Long,
        totalTilesToRun: Int,
        thresholdMs: Long = DEFAULT_PROMPT_THRESHOLD_MS
    ): Boolean = totalTilesToRun > 1 && estimatedDurationMs >= thresholdMs

    fun formatEtaPrompt(estimatedDurationMs: Long): String {
        val totalSeconds = ceil(estimatedDurationMs.coerceAtLeast(1000L) / 1000.0).toLong()
        return if (totalSeconds >= 60L) {
            val mins = ceil(totalSeconds / 60.0).toLong().coerceAtLeast(1L)
            "About $mins min. Continue?"
        } else {
            "About $totalSeconds sec. Continue?"
        }
    }
}

/**
 * Normalized bounding-box filter so active masks/layers cause Restore to process only
 * tiles that actually intersect the visible/masked region.
 */
data class NormalizedMaskBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun intersectsTile(tile: AiRestoreTile, imageWidth: Int, imageHeight: Int): Boolean {
        if (imageWidth <= 0 || imageHeight <= 0) return true
        val tl = tile.coreLeft.toFloat() / imageWidth.toFloat()
        val tt = tile.coreTop.toFloat() / imageHeight.toFloat()
        val tr = tile.coreRight.toFloat() / imageWidth.toFloat()
        val tb = tile.coreBottom.toFloat() / imageHeight.toFloat()
        return tr > left && tl < right && tb > top && tt < bottom
    }
}

object RestoreMaskTileFilter {
    /**
     * Computes conservative normalized bounds covering all enabled non-inverted shape/brush/lasso
     * mask components. Returns `null` when the full image must be processed (no mask, inverted
     * mask, linear/range/segmentation mask).
     */
    fun computeActiveBounds(maskStack: NodeMaskStack?): NormalizedMaskBounds? {
        if (maskStack == null || !maskStack.hasActiveMask || maskStack.inverted) return null
        val active = maskStack.components.filter { it.isEnabled && it.opacity > 0.001f }
        if (active.isEmpty()) return null
        if (active.any { it.inverted }) return null

        var minL = 1f
        var minT = 1f
        var maxR = 0f
        var maxB = 0f
        var sawShape = false

        for (comp in active) {
            when (comp) {
                is MaskComponent.RadialGradient -> {
                    val pad = (comp.feather * 0.25f).coerceIn(0f, 0.25f)
                    val maxRad = max(comp.radiusX, comp.radiusY) + pad
                    minL = min(minL, (comp.centerX - maxRad).coerceIn(0f, 1f))
                    minT = min(minT, (comp.centerY - maxRad).coerceIn(0f, 1f))
                    maxR = max(maxR, (comp.centerX + maxRad).coerceIn(0f, 1f))
                    maxB = max(maxB, (comp.centerY + maxRad).coerceIn(0f, 1f))
                    sawShape = true
                }
                is MaskComponent.BrushLayer -> {
                    if (comp.strokes.isEmpty()) continue
                    for (stroke in comp.strokes) {
                        val r = stroke.size + (stroke.feather * 0.08f).coerceIn(0f, 0.15f)
                        for (pt in stroke.points) {
                            minL = min(minL, (pt.x - r).coerceIn(0f, 1f))
                            minT = min(minT, (pt.y - r).coerceIn(0f, 1f))
                            maxR = max(maxR, (pt.x + r).coerceIn(0f, 1f))
                            maxB = max(maxB, (pt.y + r).coerceIn(0f, 1f))
                            sawShape = true
                        }
                    }
                }
                is MaskComponent.Lasso -> {
                    if (comp.points.isEmpty()) continue
                    for (pt in comp.points) {
                        minL = min(minL, (pt.x - 0.04f).coerceIn(0f, 1f))
                        minT = min(minT, (pt.y - 0.04f).coerceIn(0f, 1f))
                        maxR = max(maxR, (pt.x + 0.04f).coerceIn(0f, 1f))
                        maxB = max(maxB, (pt.y + 0.04f).coerceIn(0f, 1f))
                        sawShape = true
                    }
                }
                else -> return null
            }
        }
        if (!sawShape || maxR <= minL || maxB <= minT) return null
        return NormalizedMaskBounds(minL, minT, maxR, maxB)
    }

    fun predicateForBounds(
        bounds: NormalizedMaskBounds?,
        imageWidth: Int,
        imageHeight: Int
    ): ((AiRestoreTile) -> Boolean)? {
        if (bounds == null) return null
        return { tile -> bounds.intersectsTile(tile, imageWidth, imageHeight) }
    }
}
