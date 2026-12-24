package com.example.core.imaging.raw

import androidx.exifinterface.media.ExifInterface
import com.example.core.imaging.ColorSpaceManager
import com.example.core.imaging.DisplayColorTarget
import com.example.core.gpu.MemoryPressureTier
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.roundToInt

/**
 * Runtime availability guard for the optional dynamically linked LibRaw 0.22.3 + JNI libraries.
 * Uses `runCatching` so builds without `-PenableLibRaw=true` or JVM unit tests never crash.
 */
object RawNativeAvailability {

    const val LIBRAW_VERSION_PINNED = "0.22.3"
    const val LIBRAW_LICENSE_ID = "CDDL-1.0"

    @Volatile
    private var loadAttempted = false

    @Volatile
    private var available = false

    @Volatile
    private var failureReason: String? = null

    val isAvailable: Boolean
        get() {
            ensureLoaded()
            return available
        }

    val unavailableReason: String?
        get() {
            ensureLoaded()
            return failureReason
        }

    private fun ensureLoaded() {
        if (loadAttempted) return
        synchronized(this) {
            if (loadAttempted) return
            loadAttempted = true
            val result = runCatching {
                // Load separate CDDL-1.0 libraw.so first, then thin JNI bridge.
                System.loadLibrary("raw")
                System.loadLibrary("pixeledge_raw")
            }
            if (result.isSuccess) {
                available = true
                failureReason = null
            } else {
                available = false
                failureReason = result.exceptionOrNull()?.message
                    ?: "Native RAW library (LibRaw) not included in this build."
            }
        }
    }

    /** Test hook for JVM tests verifying availability fallback behavior. */
    internal fun resetForTest(overrideAvailable: Boolean? = null, reason: String? = null) {
        synchronized(this) {
            if (overrideAvailable == null) {
                loadAttempted = false
                available = false
                failureReason = null
            } else {
                loadAttempted = true
                available = overrideAvailable
                failureReason = reason
            }
        }
    }
}

/**
 * Mirrors LibRaw 0.22.3 `enum LibRaw_errors` from `libraw/libraw_const.h`.
 */
object LibRawErrorCode {
    const val SUCCESS = 0
    const val UNSPECIFIED_ERROR = -1
    const val FILE_UNSUPPORTED = -2
    const val REQUEST_FOR_NONEXISTENT_IMAGE = -3
    const val OUT_OF_ORDER_CALL = -4
    const val NO_THUMBNAIL = -5
    const val UNSUPPORTED_THUMBNAIL = -6
    const val INPUT_CLOSED = -7
    const val NOT_IMPLEMENTED = -8
    const val REQUEST_FOR_NONEXISTENT_THUMBNAIL = -9
    const val UNSUFFICIENT_MEMORY = -100007
    const val DATA_ERROR = -100008
    const val IO_ERROR = -100009
    const val CANCELLED_BY_CALLBACK = -100010
    const val BAD_CROP = -100011
    const val TOO_BIG = -100012
    const val MEMPOOL_OVERFLOW = -100013

    fun toFallbackMessage(errorCode: Int): String = when (errorCode) {
        SUCCESS -> "OK"
        FILE_UNSUPPORTED, NOT_IMPLEMENTED -> "Camera RAW variant is unsupported by LibRaw; using embedded preview fallback."
        UNSUFFICIENT_MEMORY, MEMPOOL_OVERFLOW, TOO_BIG -> "RAW image exceeds safe memory limits; using embedded preview fallback."
        CANCELLED_BY_CALLBACK -> "RAW decode cancelled."
        DATA_ERROR, BAD_CROP -> "RAW file appears corrupted or incomplete; using embedded preview fallback."
        IO_ERROR, INPUT_CLOSED -> "Could not read RAW file; using embedded preview fallback."
        else -> "LibRaw failed (code $errorCode); using embedded preview fallback."
    }

    fun isCancelled(errorCode: Int): Boolean = errorCode == CANCELLED_BY_CALLBACK
}

/**
 * Progress/cancellation bridge invoked from native `libraw_set_progress_handler`.
 * Kept by ProGuard/R8 rules in release builds.
 */
interface RawNativeProgressCallback {
    fun onProgress(percent: Int, stage: String)
    fun isCancelled(): Boolean
}

/**
 * JNI transfer object populated directly by `pixeledge_raw_jni.cpp`.
 * Constructor signature MUST stay in sync with `MakeProbeObject` in `pixeledge_raw_jni.cpp`.
 */
class RawNativeProbeData(
    val errorCode: Int,
    val rawWidth: Int,
    val rawHeight: Int,
    val width: Int,
    val height: Int,
    val topMargin: Int,
    val leftMargin: Int,
    val isBayerInt: Int,
    val isXTransInt: Int,
    val cfa4: IntArray,
    val black4: FloatArray,
    val camMul4: FloatArray,
    val camXyz9: FloatArray,
    val rgbCam9: FloatArray,
    val maxLevel: Int,
    val flip: Int,
    val colors: Int,
    val isFoveonInt: Int,
    val iso: Float,
    val shutter: Float,
    val aperture: Float,
    val focalLength: Float,
    val make: String,
    val model: String,
    val lens: String
) {
    val isBayer: Boolean get() = isBayerInt != 0
    val isXTrans: Boolean get() = isXTransInt != 0
    val isFoveon: Boolean get() = isFoveonInt != 0
    val isSuccess: Boolean get() = errorCode == LibRawErrorCode.SUCCESS
}

/**
 * JNI transfer object returning a cropped 16-bit Bayer plane plus metadata.
 */
class RawNativeBayerResult(
    val errorCode: Int,
    val width: Int,
    val height: Int,
    val samples: ShortArray?,
    val probe: RawNativeProbeData?
)

/**
 * JNI transfer object returning a linear 16-bit RGB demosaiced image (native endian `uint16_t`).
 */
class RawNativeLinearRgbResult(
    val errorCode: Int,
    val width: Int,
    val height: Int,
    val rgb16: ShortArray?,
    val probe: RawNativeProbeData?
)

/**
 * Camera metadata surfaced honestly in Gallery File Info and Editor HUD.
 */
data class RawCameraInfo(
    val make: String? = null,
    val model: String? = null,
    val lens: String? = null,
    val focalLengthMm: Float? = null,
    val iso: Int? = null,
    val shutterSeconds: Float? = null,
    val apertureFNumber: Float? = null,
    val realBitDepth: Int = 0,
    val engineLabel: String? = null,
    val isXTrans: Boolean = false
) {
    val fullCameraName: String?
        get() = listOfNotNull(
            make?.trim()?.takeIf { it.isNotEmpty() },
            model?.trim()?.takeIf { it.isNotEmpty() }
        ).distinct().joinToString(" ").ifEmpty { null }
}

/**
 * Testable bridge over the native LibRaw JNI layer.
 */
interface LibRawBridge {
    val isAvailable: Boolean
    val unavailableReason: String?
    fun version(): String?
    fun probeFile(filePath: String): RawNativeProbeData
    fun decodeBayer(filePath: String, callback: RawNativeProgressCallback?): RawNativeBayerResult
    fun decodeLinearRgb16(filePath: String, callback: RawNativeProgressCallback?): RawNativeLinearRgbResult
}

/**
 * Production JNI implementation backed by `libraw.so` (CDDL-1.0) and `libpixeledge_raw.so`.
 */
object JniLibRawBridge : LibRawBridge {
    override val isAvailable: Boolean get() = RawNativeAvailability.isAvailable
    override val unavailableReason: String? get() = RawNativeAvailability.unavailableReason

    override fun version(): String? = if (!isAvailable) null else runCatching { nativeGetVersion() }.getOrNull()

    override fun probeFile(filePath: String): RawNativeProbeData =
        if (!isAvailable) {
            emptyProbe(LibRawErrorCode.NOT_IMPLEMENTED)
        } else {
            runCatching { nativeProbeFile(filePath) }
                .getOrElse { emptyProbe(LibRawErrorCode.UNSPECIFIED_ERROR) }
        }

    override fun decodeBayer(filePath: String, callback: RawNativeProgressCallback?): RawNativeBayerResult =
        if (!isAvailable) {
            RawNativeBayerResult(LibRawErrorCode.NOT_IMPLEMENTED, 0, 0, null, null)
        } else {
            runCatching { nativeDecodeBayer(filePath, callback) }
                .getOrElse { RawNativeBayerResult(LibRawErrorCode.UNSPECIFIED_ERROR, 0, 0, null, null) }
        }

    override fun decodeLinearRgb16(filePath: String, callback: RawNativeProgressCallback?): RawNativeLinearRgbResult =
        if (!isAvailable) {
            RawNativeLinearRgbResult(LibRawErrorCode.NOT_IMPLEMENTED, 0, 0, null, null)
        } else {
            runCatching { nativeDecodeLinearRgb16(filePath, callback) }
                .getOrElse { RawNativeLinearRgbResult(LibRawErrorCode.UNSPECIFIED_ERROR, 0, 0, null, null) }
        }

    private fun emptyProbe(errorCode: Int) = RawNativeProbeData(
        errorCode = errorCode,
        rawWidth = 0, rawHeight = 0, width = 0, height = 0, topMargin = 0, leftMargin = 0,
        isBayerInt = 0, isXTransInt = 0,
        cfa4 = IntArray(4) { -1 },
        black4 = FloatArray(4),
        camMul4 = FloatArray(4),
        camXyz9 = FloatArray(9),
        rgbCam9 = FloatArray(9),
        maxLevel = 0, flip = 0, colors = 0, isFoveonInt = 0,
        iso = 0f, shutter = 0f, aperture = 0f, focalLength = 0f,
        make = "", model = "", lens = ""
    )

    private external fun nativeGetVersion(): String
    private external fun nativeProbeFile(filePath: String): RawNativeProbeData
    private external fun nativeDecodeBayer(filePath: String, callback: RawNativeProgressCallback?): RawNativeBayerResult
    private external fun nativeDecodeLinearRgb16(filePath: String, callback: RawNativeProgressCallback?): RawNativeLinearRgbResult
}

/**
 * Pure-Kotlin mapper converting verified LibRaw 0.22.3 structs into PixelEdge's existing
 * `DngMetadata` / `RawCameraInfo` conventions.
 */
object LibRawMetadataMapper {

    /**
     * Inverse of LibRaw `src/metadata/tiff.cpp:631`:
     * `tiff_ifd[ifd].t_flip = "50132467"[exifOrientation & 7] - '0';`
     */
    fun libRawFlipToExifOrientation(flip: Int): Int = when (flip) {
        0 -> ExifInterface.ORIENTATION_NORMAL            // 1
        1 -> ExifInterface.ORIENTATION_FLIP_HORIZONTAL   // 2
        2 -> ExifInterface.ORIENTATION_FLIP_VERTICAL     // 4
        3 -> ExifInterface.ORIENTATION_ROTATE_180        // 3
        4 -> ExifInterface.ORIENTATION_TRANSPOSE         // 5
        5 -> ExifInterface.ORIENTATION_ROTATE_270        // 8
        6 -> ExifInterface.ORIENTATION_ROTATE_90         // 6
        7 -> ExifInterface.ORIENTATION_TRANSVERSE        // 7
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    /** Maps LibRaw active-area `(0,0)..(1,1)` color indices (0=R, 1=G, 2=B) to [CfaPattern]. */
    fun cfaPatternFromLibRaw(cfa4: IntArray): CfaPattern {
        if (cfa4.size < 4) return CfaPattern.RGGB
        val b = ByteArray(4) { i ->
            val v = cfa4[i]
            (if (v == 3) 1 else v).coerceIn(0, 2).toByte()
        }
        return CfaPattern.fromBytes(b) ?: CfaPattern.RGGB
    }

    /** Computes real sensor bit depth from LibRaw `color.maximum` (e.g. 4095 -> 12, 16383 -> 14, 65535 -> 16). */
    fun realBitDepthFromMaxLevel(maxLevel: Int): Int {
        if (maxLevel <= 0) return 0
        if (maxLevel <= 255) return 8
        return ceil(log2((maxLevel + 1).toDouble())).toInt().coerceIn(8, 16)
    }

    /**
     * Converts LibRaw WB multipliers (`cam_mul`, fallback `pre_mul`) into DNG `AsShotNeutral`
     * inverse ratio `[mG / mR, 1, mG / mB]`, matching `DngMetadata.whiteBalanceMultipliers()`.
     */
    fun asShotNeutralFromCamMul(camMul4: FloatArray, colors: Int = 3): FloatArray {
        if (camMul4.size < 3) return floatArrayOf(1f, 1f, 1f)
        val r = camMul4[0].takeIf { it.isFinite() && it > 1e-5f } ?: return floatArrayOf(1f, 1f, 1f)
        val gRaw = camMul4[1].takeIf { it.isFinite() && it > 1e-5f } ?: return floatArrayOf(1f, 1f, 1f)
        val g = if (colors == 4 && camMul4.size >= 4 && camMul4[3].isFinite() && camMul4[3] > 1e-5f) {
            (gRaw + camMul4[3]) * 0.5f
        } else {
            gRaw
        }
        val b = camMul4[2].takeIf { it.isFinite() && it > 1e-5f } ?: return floatArrayOf(1f, 1f, 1f)
        return floatArrayOf(g / r, 1f, g / b)
    }

    /**
     * Uses LibRaw `cam_xyz[3][3]` (XYZ D65 -> Camera RGB) directly as DNG `ColorMatrix1`
     * with `calibrationIlluminant1 = 21` (D65). Falls back to inverting `rgb_cam` if `cam_xyz` is empty.
     */
    fun extractColorMatrixD65(probe: RawNativeProbeData): FloatArray? {
        if (probe.camXyz9.size >= 9 && probe.camXyz9.any { it.isFinite() && kotlin.math.abs(it) > 1e-6f }) {
            return probe.camXyz9.copyOf(9)
        }
        if (probe.rgbCam9.size >= 9 && probe.rgbCam9.any { it.isFinite() && kotlin.math.abs(it) > 1e-6f }) {
            // rgb_cam maps Camera RGB -> Linear sRGB; camToXyz = srgbToXyz * rgb_cam; ColorMatrix = invert(camToXyz).
            val srgbToXyz = floatArrayOf(
                0.4124564f, 0.3575761f, 0.1804375f,
                0.2126729f, 0.7151522f, 0.0721750f,
                0.0193339f, 0.1191920f, 0.9503041f
            )
            val camToXyz = RawColorMath.mulMat3(srgbToXyz, probe.rgbCam9.copyOf(9))
            return RawColorMath.invert3x3(camToXyz)
        }
        return null
    }

    fun toCameraInfo(probe: RawNativeProbeData, engineLabel: String? = null): RawCameraInfo = RawCameraInfo(
        make = probe.make.trim().takeIf { it.isNotEmpty() },
        model = probe.model.trim().takeIf { it.isNotEmpty() },
        lens = probe.lens.trim().takeIf { it.isNotEmpty() },
        focalLengthMm = probe.focalLength.takeIf { it.isFinite() && it > 0f },
        iso = probe.iso.takeIf { it.isFinite() && it > 0f }?.roundToInt(),
        shutterSeconds = probe.shutter.takeIf { it.isFinite() && it > 0f },
        apertureFNumber = probe.aperture.takeIf { it.isFinite() && it > 0f },
        realBitDepth = realBitDepthFromMaxLevel(probe.maxLevel),
        engineLabel = engineLabel,
        isXTrans = probe.isXTrans
    )

    fun toBayerDngMetadata(
        probe: RawNativeProbeData,
        decodedWidth: Int,
        decodedHeight: Int
    ): DngMetadata {
        val bits = realBitDepthFromMaxLevel(probe.maxLevel).takeIf { it > 0 } ?: 14
        val white = probe.maxLevel.toFloat().takeIf { it > 1f }
            ?: ((1 shl bits.coerceIn(8, 16)) - 1).toFloat()
        val bl = if (probe.black4.size >= 4) probe.black4.copyOf(4) else FloatArray(4)
        val cfa = cfaPatternFromLibRaw(probe.cfa4)
        val orientation = libRawFlipToExifOrientation(probe.flip)
        val colorMatrix = extractColorMatrixD65(probe)
        val neutral = asShotNeutralFromCamMul(probe.camMul4, probe.colors)
        val dummyStorage = DngStorageLayout(
            isTiled = false,
            blockWidth = decodedWidth,
            blockHeight = decodedHeight,
            blocksPerRow = 1,
            blocksPerCol = 1,
            offsets = LongArray(0),
            byteCounts = LongArray(0)
        )
        return DngMetadata(
            width = decodedWidth,
            height = decodedHeight,
            bitsPerSample = bits,
            samplesPerPixel = 1,
            compression = DngCompression.UNCOMPRESSED,
            compressionTagValue = 1,
            photometricInterpretation = DngMetadata.PHOTOMETRIC_CFA,
            cfaPattern = cfa,
            blackLevelRepeatRows = 2,
            blackLevelRepeatCols = 2,
            blackLevel = bl,
            whiteLevel = floatArrayOf(white, white, white),
            asShotNeutral = neutral,
            colorMatrix1 = colorMatrix,
            colorMatrix2 = null,
            forwardMatrix1 = null,
            forwardMatrix2 = null,
            calibrationIlluminant1 = 21, // D65
            calibrationIlluminant2 = 21,
            baselineExposureEv = 0f,
            activeArea = DngRect(0, 0, decodedWidth, decodedHeight),
            defaultCropOriginX = 0f,
            defaultCropOriginY = 0f,
            defaultCropWidth = decodedWidth.toFloat(),
            defaultCropHeight = decodedHeight.toFloat(),
            orientation = orientation,
            dngVersion = "LibRaw ${RawNativeAvailability.LIBRAW_VERSION_PINNED}",
            storage = dummyStorage
        )
    }
}

/**
 * Memory guard run BEFORE `libraw_unpack()` so large RAW / X-Trans files never OOM the process.
 * Accounts for the **2x interpolation memory multiplier** required by X-Trans / non-Bayer demosaic.
 */
object LibRawMemoryGuard {

    const val DEFAULT_MAX_PEAK_BYTES: Long = 384L * 1024L * 1024L // 384 MiB hard cap for mobile safety
    const val LOW_MEMORY_MAX_PEAK_BYTES: Long = 160L * 1024L * 1024L

    data class MemoryDecision(
        val allowed: Boolean,
        val estimatedPeakBytes: Long,
        val budgetBytes: Long,
        val reason: String? = null
    )

    fun estimatePeakBytes(
        rawWidth: Int,
        rawHeight: Int,
        outputWidth: Int,
        outputHeight: Int,
        isBayer: Boolean,
        isXTrans: Boolean
    ): Long {
        if (rawWidth <= 0 || rawHeight <= 0) return Long.MAX_VALUE
        val rawPixels = rawWidth.toLong() * rawHeight.toLong()
        val outPixels = outputWidth.coerceAtLeast(rawWidth).toLong() * outputHeight.coerceAtLeast(rawHeight).toLong()
        if (isBayer && !isXTrans) {
            // 16-bit Bayer buffer (2 B/px) + copied ShortArray (2 B/px) + modest LibRaw decoder overhead
            return rawPixels * 4L + 16L * 1024L * 1024L
        }
        // Non-Bayer / X-Trans: LibRaw image[4] (8 B/px) + 16-bit RGB output (6 B/px),
        // doubled (2x) when X-Trans / complex interpolation scratch buffers are active.
        val base = rawPixels * 2L + outPixels * 14L
        val multiplier = if (isXTrans) 2L else 1L
        return base * multiplier + 24L * 1024L * 1024L
    }

    fun evaluate(
        probe: RawNativeProbeData,
        availableHeapBytes: Long = Runtime.getRuntime().maxMemory(),
        memoryTier: MemoryPressureTier = MemoryPressureTier.NONE
    ): MemoryDecision {
        val peak = estimatePeakBytes(
            rawWidth = probe.rawWidth,
            rawHeight = probe.rawHeight,
            outputWidth = probe.width,
            outputHeight = probe.height,
            isBayer = probe.isBayer,
            isXTrans = probe.isXTrans
        )
        val tierCap = when {
            memoryTier >= MemoryPressureTier.LOW_MEMORY -> LOW_MEMORY_MAX_PEAK_BYTES
            memoryTier == MemoryPressureTier.MODERATE -> 256L * 1024L * 1024L
            else -> DEFAULT_MAX_PEAK_BYTES
        }
        val heapBudget = (availableHeapBytes.coerceAtLeast(0L) * 3L) / 4L
        val budget = minOf(tierCap, heapBudget.coerceAtLeast(LOW_MEMORY_MAX_PEAK_BYTES))
        return if (peak <= budget) {
            MemoryDecision(allowed = true, estimatedPeakBytes = peak, budgetBytes = budget)
        } else {
            val peakMb = peak / (1024L * 1024L)
            val budgetMb = budget / (1024L * 1024L)
            val label = if (probe.isXTrans) "X-Trans RAW (includes 2x interpolation buffer)" else "RAW"
            MemoryDecision(
                allowed = false,
                estimatedPeakBytes = peak,
                budgetBytes = budget,
                reason = "$label needs ~$peakMb MB, exceeding safe limit ($budgetMb MB); using preview fallback."
            )
        }
    }
}
