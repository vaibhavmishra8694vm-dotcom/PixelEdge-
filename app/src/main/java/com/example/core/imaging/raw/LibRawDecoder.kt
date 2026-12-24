package com.example.core.imaging.raw

import androidx.exifinterface.media.ExifInterface
import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.gpu.MemoryPressureTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Decoded output from [LibRawDecoder]: either a real 16-bit Bayer plane ready for PixelEdge's
 * existing [RawColorMath.demosaicToLinearRgba16F] pipeline, or a LibRaw-demosaiced 16-bit linear
 * RGB buffer (used for X-Trans, Foveon, and other non-Bayer RAW files).
 */
sealed interface LibRawDecodedOutput {
    val probe: RawNativeProbeData
    val cameraInfo: RawCameraInfo
    val orientation: Int

    data class Bayer(
        override val probe: RawNativeProbeData,
        override val cameraInfo: RawCameraInfo,
        override val orientation: Int,
        val metadata: DngMetadata,
        val region: RawBayerRegion
    ) : LibRawDecodedOutput

    data class LinearRgb16(
        override val probe: RawNativeProbeData,
        override val cameraInfo: RawCameraInfo,
        override val orientation: Int,
        val width: Int,
        val height: Int,
        val rgb16: ShortArray
    ) : LibRawDecodedOutput
}

/**
 * High-level Kotlin coordinator for LibRaw 0.22.3:
 * - Streams `content://` inputs to a temporary file in `cacheDir/pixeledge_raw_tmp/` (never holds
 *   a second full copy of the raw file in memory) and always deletes it in `finally`.
 * - Runs [LibRawMemoryGuard] before unpacking (including the 2x X-Trans interpolation multiplier).
 * - Reports progress and supports cooperative coroutine cancellation via native progress callback.
 * - Falls back cleanly on missing native library or corrupt/unsupported files without crashing.
 */
class LibRawDecoder(
    private val bridge: LibRawBridge = JniLibRawBridge,
    private val cacheRootDir: File? = null
) {

    fun probeMetadataFromFile(filePath: String): AppResult<RawCameraInfo> {
        if (!bridge.isAvailable) {
            return AppResult.Error(
                message = bridge.unavailableReason ?: "LibRaw unavailable",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
        val probe = bridge.probeFile(filePath)
        if (!probe.isSuccess) {
            return AppResult.Error(
                message = LibRawErrorCode.toFallbackMessage(probe.errorCode),
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
        val version = bridge.version() ?: RawNativeAvailability.LIBRAW_VERSION_PINNED
        return AppResult.Success(
            LibRawMetadataMapper.toCameraInfo(probe, engineLabel = "LibRaw $version")
        )
    }

    suspend fun decodeFromFile(
        filePath: String,
        memoryTier: MemoryPressureTier = MemoryPressureTier.NONE,
        availableHeapBytes: Long = Runtime.getRuntime().maxMemory(),
        onProgress: ((RawDecodeProgress) -> Unit)? = null
    ): AppResult<LibRawDecodedOutput> {
        if (!bridge.isAvailable) {
            return AppResult.Error(
                message = bridge.unavailableReason ?: "LibRaw native library is not available in this build.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val cancelledFlag = AtomicBoolean(false)
        val ctx = currentCoroutineContext()
        val cb = object : RawNativeProgressCallback {
            override fun onProgress(percent: Int, stage: String) {
                onProgress?.invoke(
                    RawDecodeProgress(
                        fraction = (percent / 100f).coerceIn(0f, 0.99f),
                        stageLabel = stage
                    )
                )
            }

            override fun isCancelled(): Boolean =
                cancelledFlag.get() || !ctx.isActive
        }

        onProgress?.invoke(RawDecodeProgress(0.03f, "Inspecting RAW header…"))
        val probe = bridge.probeFile(filePath)
        if (!probe.isSuccess) {
            if (LibRawErrorCode.isCancelled(probe.errorCode)) throw CancellationException("RAW probe cancelled.")
            return AppResult.Error(
                message = LibRawErrorCode.toFallbackMessage(probe.errorCode),
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        val memDecision = LibRawMemoryGuard.evaluate(
            probe = probe,
            availableHeapBytes = availableHeapBytes,
            memoryTier = memoryTier
        )
        if (!memDecision.allowed) {
            return AppResult.Error(
                message = memDecision.reason ?: "RAW file exceeds safe memory limits.",
                reason = ErrorReason.IO_FAILURE
            )
        }

        val version = bridge.version() ?: RawNativeAvailability.LIBRAW_VERSION_PINNED
        val orientation = LibRawMetadataMapper.libRawFlipToExifOrientation(probe.flip)

        return try {
            if (probe.isBayer && !probe.isXTrans && !probe.isFoveon) {
                onProgress?.invoke(RawDecodeProgress(0.10f, "Unpacking 16-bit Bayer RAW…"))
                val res = bridge.decodeBayer(filePath, cb)
                if (LibRawErrorCode.isCancelled(res.errorCode)) throw CancellationException("RAW decode cancelled.")
                if (res.errorCode == LibRawErrorCode.SUCCESS && res.samples != null && res.width > 0 && res.height > 0) {
                    val activeProbe = res.probe ?: probe
                    val meta = LibRawMetadataMapper.toBayerDngMetadata(activeProbe, res.width, res.height)
                    val cameraInfo = LibRawMetadataMapper.toCameraInfo(activeProbe, engineLabel = "LibRaw $version (Bayer)")
                    return AppResult.Success(
                        LibRawDecodedOutput.Bayer(
                            probe = activeProbe,
                            cameraInfo = cameraInfo,
                            orientation = meta.orientation,
                            metadata = meta,
                            region = RawBayerRegion(
                                width = res.width,
                                height = res.height,
                                originX = 0,
                                originY = 0,
                                samples = res.samples
                            )
                        )
                    )
                }
                // Fall back to LibRaw's own demosaic path only if error wasn't I/O/corrupt/OOM/cancel.
                if (res.errorCode != LibRawErrorCode.FILE_UNSUPPORTED) {
                    return AppResult.Error(
                        message = LibRawErrorCode.toFallbackMessage(res.errorCode),
                        reason = ErrorReason.CORRUPTED_IMAGE
                    )
                }
            }

            onProgress?.invoke(RawDecodeProgress(0.12f, "Demosaicing RAW to 16-bit linear RGB…"))
            val linearRes = bridge.decodeLinearRgb16(filePath, cb)
            if (LibRawErrorCode.isCancelled(linearRes.errorCode)) throw CancellationException("RAW decode cancelled.")
            if (linearRes.errorCode != LibRawErrorCode.SUCCESS || linearRes.rgb16 == null ||
                linearRes.width <= 0 || linearRes.height <= 0
            ) {
                return AppResult.Error(
                    message = LibRawErrorCode.toFallbackMessage(linearRes.errorCode),
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
            }
            val activeProbe = linearRes.probe ?: probe
            val suffix = if (activeProbe.isXTrans) "X-Trans linear" else "linear RGB"
            val cameraInfo = LibRawMetadataMapper.toCameraInfo(activeProbe, engineLabel = "LibRaw $version ($suffix)")
            AppResult.Success(
                LibRawDecodedOutput.LinearRgb16(
                    probe = activeProbe,
                    cameraInfo = cameraInfo,
                    orientation = orientation,
                    width = linearRes.width,
                    height = linearRes.height,
                    rgb16 = linearRes.rgb16
                )
            )
        } catch (ce: CancellationException) {
            cancelledFlag.set(true)
            throw ce
        }
    }

    /**
     * Copies an [InputStream] to a unique temporary file under `cacheDir/pixeledge_raw_tmp/` using
     * a small 64 KB buffer (never holds the whole RAW in heap), executes [block], and deletes the
     * temp file unconditionally in `finally`.
     */
    suspend fun <T> withTempRawFile(
        extension: String,
        openStream: () -> InputStream?,
        block: suspend (File) -> AppResult<T>
    ): AppResult<T> {
        val root = cacheRootDir
            ?: return AppResult.Error("Temporary cache directory unavailable.", reason = ErrorReason.IO_FAILURE)
        val tmpDir = File(root, TEMP_DIR_NAME).apply { mkdirs() }
        val safeExt = extension.trim().trimStart('.').lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.ifEmpty { "raw" }
        val tmpFile = File(tmpDir, "$TEMP_FILE_PREFIX${UUID.randomUUID()}.$safeExt")
        return try {
            val stream = openStream()
                ?: return AppResult.Error("Could not open RAW input stream.", reason = ErrorReason.FILE_NOT_FOUND)
            stream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                    }
                    output.flush()
                }
            }
            block(tmpFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Could not stage RAW file: ${t.localizedMessage ?: "I/O error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        } finally {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
        }
    }

    companion object {
        const val TEMP_DIR_NAME = "pixeledge_raw_tmp"
        const val TEMP_FILE_PREFIX = "raw_stage_"

        /**
         * Downsamples a Bayer plane by an integer number of 2x2 CFA quads so preview demosaicing
         * stays within [maxDim] without shifting Bayer phase parity or allocating a full-res FP16 buffer.
         */
        fun subsampleBayerForPreview(region: RawBayerRegion, maxDim: Int): RawBayerRegion {
            if (maxDim <= 0 || region.width < 2 || region.height < 2) return region
            val maxSide = max(region.width, region.height)
            if (maxSide <= maxDim) return region
            val pairStep = kotlin.math.ceil(maxSide.toFloat() / maxDim.toFloat()).toInt().coerceAtLeast(2)
            val outPairsW = (region.width / (pairStep * 2)).coerceAtLeast(1)
            val outPairsH = (region.height / (pairStep * 2)).coerceAtLeast(1)
            val outW = outPairsW * 2
            val outH = outPairsH * 2
            val dst = ShortArray(outW * outH)
            for (py in 0 until outPairsH) {
                val srcY0 = (py * pairStep * 2).coerceIn(0, region.height - 2)
                val dRow0 = py * 2 * outW
                val dRow1 = dRow0 + outW
                val sRow0 = srcY0 * region.width
                val sRow1 = sRow0 + region.width
                for (px in 0 until outPairsW) {
                    val srcX0 = (px * pairStep * 2).coerceIn(0, region.width - 2)
                    val dx = px * 2
                    dst[dRow0 + dx] = region.samples[sRow0 + srcX0]
                    dst[dRow0 + dx + 1] = region.samples[sRow0 + srcX0 + 1]
                    dst[dRow1 + dx] = region.samples[sRow1 + srcX0]
                    dst[dRow1 + dx + 1] = region.samples[sRow1 + srcX0 + 1]
                }
            }
            return RawBayerRegion(
                width = outW,
                height = outH,
                originX = 0,
                originY = 0,
                samples = dst
            )
        }

        /**
         * Converts LibRaw's unrotated linear 16-bit RGB array (`uint16_t` packed in [ShortArray])
         * directly into a compact [LinearRgba16FBuffer] (optionally downscaled for preview),
         * applying EXIF [orientation] exactly once.
         */
        fun linearRgb16ToRgba16F(
            width: Int,
            height: Int,
            rgb16: ShortArray,
            orientation: Int,
            targetMaxDim: Int = 0
        ): LinearRgba16FBuffer {
            val maxSide = max(width, height)
            val step = if (targetMaxDim > 0 && maxSide > targetMaxDim) {
                (maxSide.toFloat() / targetMaxDim.toFloat()).toInt().coerceAtLeast(1)
            } else {
                1
            }
            val sampledW = ((width + step - 1) / step).coerceAtLeast(1)
            val sampledH = ((height + step - 1) / step).coerceAtLeast(1)
            val swaps = DngMetadata.swapsAxes(orientation)
            val outW = if (swaps) sampledH else sampledW
            val outH = if (swaps) sampledW else sampledH
            val out = LinearRgba16FBuffer.allocateDirect(outW, outH)
            val dst = out.halfFloatRgba
            val oneHalf = HalfFloatCodec.floatToHalf(1f)
            val inv65535 = 1f / 65535f

            for (sy in 0 until sampledH) {
                val srcY = (sy * step).coerceIn(0, height - 1)
                for (sx in 0 until sampledW) {
                    val srcX = (sx * step).coerceIn(0, width - 1)
                    val sIdx = (srcY * width + srcX) * 3
                    val r = ((rgb16[sIdx].toInt() and 0xFFFF) * inv65535)
                    val g = ((rgb16[sIdx + 1].toInt() and 0xFFFF) * inv65535)
                    val b = ((rgb16[sIdx + 2].toInt() and 0xFFFF) * inv65535)
                    val (dx, dy) = when (orientation) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> (sampledH - 1 - sy) to sx
                        ExifInterface.ORIENTATION_ROTATE_180 -> (sampledW - 1 - sx) to (sampledH - 1 - sy)
                        ExifInterface.ORIENTATION_ROTATE_270 -> sy to (sampledW - 1 - sx)
                        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> (sampledW - 1 - sx) to sy
                        ExifInterface.ORIENTATION_FLIP_VERTICAL -> sx to (sampledH - 1 - sy)
                        ExifInterface.ORIENTATION_TRANSPOSE -> sy to sx
                        ExifInterface.ORIENTATION_TRANSVERSE -> (sampledH - 1 - sy) to (sampledW - 1 - sx)
                        else -> sx to sy
                    }
                    val dIdx = (dy * outW + dx) * 4
                    dst.put(dIdx, HalfFloatCodec.floatToHalf(r))
                    dst.put(dIdx + 1, HalfFloatCodec.floatToHalf(g))
                    dst.put(dIdx + 2, HalfFloatCodec.floatToHalf(b))
                    dst.put(dIdx + 3, oneHalf)
                }
            }
            dst.position(0)
            return out
        }

        fun cleanupOrphanedTempFiles(cacheRootDir: File): Int {
            val dir = File(cacheRootDir, TEMP_DIR_NAME)
            if (!dir.isDirectory) return 0
            var removed = 0
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.startsWith(TEMP_FILE_PREFIX) && f.delete()) {
                    removed++
                }
            }
            return removed
        }
    }
}
