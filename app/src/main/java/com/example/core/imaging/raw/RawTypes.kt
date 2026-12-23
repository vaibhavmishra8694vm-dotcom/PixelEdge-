package com.example.core.imaging.raw

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer

/**
 * Distinguishes whether the editor/export pipeline is working on real linear RAW sensor data
 * or fell back to an embedded/OS-decoded 8-bit preview bitmap.
 */
enum class RawDecodePath(val hudBadge: String, val isLinearRaw: Boolean) {
    STANDARD("Standard", false),
    RAW_LINEAR("RAW linear (Bayer)", true),
    RAW_LINEAR_CAMERA("RAW linear (demosaiced, from camera)", true),
    PREVIEW_FALLBACK("Preview fallback", false)
}

/**
 * Standard 2x2 Bayer Color Filter Array phase ordering at top-left active pixel `(0, 0)`.
 * [shaderPhaseId] matches `StudioRawDemosaicShaders`.
 */
enum class CfaPattern(
    val label: String,
    val shaderPhaseId: Int,
    private val colors: IntArray
) {
    // Color channel index: 0 = R, 1 = G, 2 = B
    RGGB("RGGB", 0, intArrayOf(0, 1, 1, 2)),
    GRBG("GRBG", 1, intArrayOf(1, 0, 2, 1)),
    GBRG("GBRG", 2, intArrayOf(1, 2, 0, 1)),
    BGGR("BGGR", 3, intArrayOf(2, 1, 1, 0));

    /** Returns `0` (R), `1` (G), or `2` (B) for active-area pixel coordinate `(x, y)`. */
    fun colorAt(x: Int, y: Int): Int {
        val ix = ((y and 1) shl 1) or (x and 1)
        return colors[ix]
    }

    /** Returns `true` if `(x, y)` sits on a green pixel belonging to a red row. */
    fun isGreenOnRedRow(x: Int, y: Int): Boolean {
        if (colorAt(x, y) != 1) return false
        return colorAt(x xor 1, y) == 0
    }

    companion object {
        fun fromBytes(bytes: ByteArray?): CfaPattern? {
            if (bytes == null || bytes.size < 4) return null
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            return when {
                b0 == 0 && b1 == 1 && b2 == 1 && b3 == 2 -> RGGB
                b0 == 1 && b1 == 0 && b2 == 2 && b3 == 1 -> GRBG
                b0 == 1 && b1 == 2 && b2 == 0 && b3 == 1 -> GBRG
                b0 == 2 && b1 == 1 && b2 == 1 && b3 == 0 -> BGGR
                else -> null
            }
        }
    }
}

/**
 * TIFF/DNG compression tags recognized by PixelEdge's pure-Kotlin parser.
 */
enum class DngCompression(val tagValue: Int, val displayName: String, val isSupported: Boolean) {
    UNCOMPRESSED(1, "Uncompressed", true),
    LOSSLESS_JPEG(7, "Lossless JPEG", true),
    LOSSY_JPEG(34892, "8-bit lossy DNG", true),
    JPEG_XL(52546, "JPEG XL", false),
    DEFLATE(8, "Deflate", true),
    OTHER(-1, "Unsupported", false);

    companion object {
        fun fromTag(value: Int): DngCompression = when (value) {
            1 -> UNCOMPRESSED
            7 -> LOSSLESS_JPEG
            34892 -> LOSSY_JPEG
            52546 -> JPEG_XL
            8, 32946 -> DEFLATE
            else -> OTHER
        }
    }
}

data class DngRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

/**
 * Strip or tile storage layout for the full-resolution RAW SubIFD.
 */
data class DngStorageLayout(
    val isTiled: Boolean,
    val blockWidth: Int,
    val blockHeight: Int,
    val blocksPerRow: Int,
    val blocksPerCol: Int,
    val offsets: LongArray,
    val byteCounts: LongArray
) {
    val blockCount: Int get() = offsets.size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DngStorageLayout) return false
        return isTiled == other.isTiled &&
            blockWidth == other.blockWidth &&
            blockHeight == other.blockHeight &&
            blocksPerRow == other.blocksPerRow &&
            blocksPerCol == other.blocksPerCol &&
            offsets.contentEquals(other.offsets) &&
            byteCounts.contentEquals(other.byteCounts)
    }

    override fun hashCode(): Int {
        var r = isTiled.hashCode()
        r = 31 * r + blockWidth
        r = 31 * r + blockHeight
        r = 31 * r + blocksPerRow
        r = 31 * r + blocksPerCol
        r = 31 * r + offsets.contentHashCode()
        r = 31 * r + byteCounts.contentHashCode()
        return r
    }
}

/**
 * Parsed metadata describing the full-resolution raw image inside a DNG container.
 * Never holds pixel arrays; safe to keep in memory and attach to editor state / telemetry.
 */
data class DngMetadata(
    val width: Int,
    val height: Int,
    val bitsPerSample: Int,
    val samplesPerPixel: Int,
    val compression: DngCompression,
    val compressionTagValue: Int,
    val photometricInterpretation: Int,
    val cfaPattern: CfaPattern,
    val blackLevelRepeatRows: Int,
    val blackLevelRepeatCols: Int,
    val blackLevel: FloatArray,
    val whiteLevel: FloatArray,
    val asShotNeutral: FloatArray,
    val colorMatrix1: FloatArray?,
    val colorMatrix2: FloatArray?,
    val forwardMatrix1: FloatArray?,
    val forwardMatrix2: FloatArray?,
    val calibrationIlluminant1: Int,
    val calibrationIlluminant2: Int,
    val baselineExposureEv: Float,
    val activeArea: DngRect,
    val defaultCropOriginX: Float,
    val defaultCropOriginY: Float,
    val defaultCropWidth: Float,
    val defaultCropHeight: Float,
    val orientation: Int,
    val dngVersion: String,
    val storage: DngStorageLayout,
    val littleEndian: Boolean = true,
    val lensProfile: DngLensProfile? = null,
    val planarConfiguration: Int = 1,
    val predictor: Int = 1,
    val sampleFormat: Int = 1,
    val asShotWhiteXy: FloatArray? = null,
    val profileToneCurve: FloatArray? = null,
    val ignoredExtraChannel: Boolean = false
) {
    val isLinearDng: Boolean
        get() = photometricInterpretation == PHOTOMETRIC_LINEAR_RAW

    val isCfaBayer: Boolean
        get() = photometricInterpretation == PHOTOMETRIC_CFA && samplesPerPixel == 1

    val isFloatingPoint: Boolean
        get() = sampleFormat == SAMPLE_FORMAT_FLOAT

    val isLossyDng: Boolean
        get() = compression == DngCompression.LOSSY_JPEG

    val hasProfileToneCurve: Boolean
        get() = profileToneCurve != null && profileToneCurve.size >= 4 && profileToneCurve.size % 2 == 0

    val isRandomAccessFriendly: Boolean
        get() = (storage.blocksPerRow * storage.blocksPerCol) > 1 && compression != DngCompression.DEFLATE ||
            (storage.isTiled && (storage.blocksPerRow * storage.blocksPerCol) > 1)

    val effectiveWidth: Int
        get() = defaultCropWidth.toInt().coerceIn(1, activeArea.width.coerceAtLeast(1))

    val effectiveHeight: Int
        get() = defaultCropHeight.toInt().coerceIn(1, activeArea.height.coerceAtLeast(1))

    val orientedCropWidth: Int
        get() = if (swapsAxes(orientation)) effectiveHeight else effectiveWidth

    val orientedCropHeight: Int
        get() = if (swapsAxes(orientation)) effectiveWidth else effectiveHeight

    fun blackLevelAt(absX: Int, absY: Int): Float {
        if (blackLevel.isEmpty()) return 0f
        val rows = blackLevelRepeatRows.coerceAtLeast(1)
        val cols = blackLevelRepeatCols.coerceAtLeast(1)
        val ry = ((absY - activeArea.top).coerceAtLeast(0)) % rows
        val rx = ((absX - activeArea.left).coerceAtLeast(0)) % cols
        val idx = (ry * cols + rx).coerceIn(0, blackLevel.lastIndex)
        return blackLevel[idx]
    }

    fun blackLevelForChannel(channel: Int): Float {
        if (blackLevel.isEmpty()) return 0f
        return blackLevel[channel.coerceIn(0, blackLevel.lastIndex)]
    }

    fun whiteLevelForChannel(channel: Int): Float {
        if (whiteLevel.isEmpty()) {
            return if (isFloatingPoint) 1f else ((1 shl bitsPerSample.coerceIn(8, 16)) - 1).toFloat()
        }
        val wl = whiteLevel[channel.coerceIn(0, whiteLevel.lastIndex)]
        return if (isFloatingPoint) wl.coerceAtLeast(1e-4f) else wl.coerceAtLeast(1f)
    }

    /**
     * Normalized white-balance gains derived from [asShotNeutral] (green normalized to 1.0).
     */
    fun whiteBalanceMultipliers(): FloatArray {
        if (asShotNeutral.size < 3) return floatArrayOf(1f, 1f, 1f)
        val rN = asShotNeutral[0].takeIf { it.isFinite() && it > 1e-5f } ?: 1f
        val gN = asShotNeutral[1].takeIf { it.isFinite() && it > 1e-5f } ?: 1f
        val bN = asShotNeutral[2].takeIf { it.isFinite() && it > 1e-5f } ?: 1f
        return floatArrayOf(gN / rN, 1f, gN / bN)
    }

    companion object {
        const val PHOTOMETRIC_LINEAR_RAW = 34892
        const val PHOTOMETRIC_CFA = 32803
        const val PLANAR_CHUNKY = 1
        const val PLANAR_SEPARATE = 2
        const val SAMPLE_FORMAT_UINT = 1
        const val SAMPLE_FORMAT_SINT = 2
        const val SAMPLE_FORMAT_FLOAT = 3
        const val PREDICTOR_NONE = 1
        const val PREDICTOR_HORIZONTAL = 2
        const val PREDICTOR_FLOATING_POINT = 3
        const val PREDICTOR_FLOAT_2X = 34894
        const val PREDICTOR_FLOAT_4X = 34895

        fun swapsAxes(orientation: Int): Boolean =
            orientation == 5 || orientation == 6 || orientation == 7 || orientation == 8
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DngMetadata) return false
        return width == other.width &&
            height == other.height &&
            bitsPerSample == other.bitsPerSample &&
            samplesPerPixel == other.samplesPerPixel &&
            compression == other.compression &&
            photometricInterpretation == other.photometricInterpretation &&
            cfaPattern == other.cfaPattern &&
            activeArea == other.activeArea &&
            orientation == other.orientation &&
            baselineExposureEv == other.baselineExposureEv &&
            storage == other.storage &&
            planarConfiguration == other.planarConfiguration &&
            predictor == other.predictor &&
            sampleFormat == other.sampleFormat &&
            ignoredExtraChannel == other.ignoredExtraChannel &&
            blackLevel.contentEquals(other.blackLevel) &&
            whiteLevel.contentEquals(other.whiteLevel) &&
            asShotNeutral.contentEquals(other.asShotNeutral) &&
            (asShotWhiteXy?.contentEquals(other.asShotWhiteXy) ?: (other.asShotWhiteXy == null)) &&
            (profileToneCurve?.contentEquals(other.profileToneCurve) ?: (other.profileToneCurve == null))
    }

    override fun hashCode(): Int {
        var r = width
        r = 31 * r + height
        r = 31 * r + bitsPerSample
        r = 31 * r + compression.hashCode()
        r = 31 * r + photometricInterpretation
        r = 31 * r + cfaPattern.hashCode()
        r = 31 * r + activeArea.hashCode()
        r = 31 * r + orientation
        r = 31 * r + planarConfiguration
        r = 31 * r + predictor
        r = 31 * r + sampleFormat
        r = 31 * r + storage.hashCode()
        return r
    }
}

/**
 * Compact 16-bit half-float (`GL_RGBA16F` / `GL_HALF_FLOAT`) linear image buffer that bypasses
 * 8-bit `Bitmap.Config.ARGB_8888` entirely while preserving scene values above `1.0`.
 */
data class LinearRgba16FBuffer(
    val width: Int,
    val height: Int,
    val halfFloatRgba: ShortBuffer
) {
    val byteSize: Long get() = width.toLong() * height.toLong() * 8L

    companion object {
        fun allocateDirect(width: Int, height: Int): LinearRgba16FBuffer {
            val count = width * height * 4
            val buf = ByteBuffer.allocateDirect(count * 2)
                .order(ByteOrder.nativeOrder())
                .asShortBuffer()
            return LinearRgba16FBuffer(width = width, height = height, halfFloatRgba = buf)
        }
    }
}

/**
 * Single-channel 16-bit unsigned Bayer plane (or tile) used as input for GPU demosaic
 * (`GL_R16UI` / `GL_R16F`) or CPU reference demosaic.
 */
data class RawBayerRegion(
    val width: Int,
    val height: Int,
    val originX: Int,
    val originY: Int,
    val samples: ShortArray
) {
    fun sampleAt(x: Int, y: Int): Int {
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        return samples[cy * width + cx].toInt() and 0xFFFF
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RawBayerRegion) return false
        return width == other.width && height == other.height &&
            originX == other.originX && originY == other.originY &&
            samples.contentEquals(other.samples)
    }

    override fun hashCode(): Int {
        var r = width
        r = 31 * r + height
        r = 31 * r + originX
        r = 31 * r + originY
        r = 31 * r + samples.contentHashCode()
        return r
    }
}

/**
 * Background progress update emitted while parsing, decompressing, and demosaicing a DNG.
 */
data class RawDecodeProgress(
    val fraction: Float,
    val stageLabel: String
)

/**
 * IEEE 754 binary16 (half-float) conversion utilities used for zero-allocation `GL_RGBA16F` uploads
 * and readbacks in pure Kotlin (works identically on Android API 26+ and JVM unit tests).
 */
object HalfFloatCodec {

    fun floatToHalf(value: Float): Short {
        if (!value.isFinite()) {
            return if (value.isNaN()) 0x7E00.toShort()
            else if (value > 0f) 0x7C00.toShort()
            else 0xFC00.toShort()
        }
        val bits = java.lang.Float.floatToRawIntBits(value)
        val sign = (bits ushr 16) and 0x8000
        var valBits = bits and 0x7FFFFFFF

        if (valBits >= 0x47800000) { // >= 65504 -> Inf (or max finite)
            return (sign or 0x7C00).toShort()
        }
        if (valBits < 0x33000000) { // < 2^-25 -> zero
            return sign.toShort()
        }
        if (valBits < 0x38800000) { // subnormal half-float
            val shift = 113 - (valBits ushr 23)
            val mant = (valBits and 0x007FFFFF) or 0x00800000
            val rounded = (mant + (1 shl (shift - 1))) ushr shift
            return (sign or rounded).toShort()
        }
        // Normal half-float with round-to-nearest
        valBits += 0x00001000
        if ((valBits and 0x00800000) != 0 && (valBits and 0x007FFFFF) == 0) {
            // carry handled naturally by exponent increment in float bits
        }
        val exp = ((valBits ushr 23) - 127 + 15)
        if (exp >= 31) return (sign or 0x7C00).toShort()
        val mant = (valBits ushr 13) and 0x03FF
        return (sign or (exp shl 10) or mant).toShort()
    }

    fun halfToFloat(half: Short): Float {
        val h = half.toInt() and 0xFFFF
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x03FF

        val outBits = when (exp) {
            0 -> {
                if (mant == 0) {
                    sign
                } else {
                    var m = mant
                    var e = 127 - 14
                    while ((m and 0x0400) == 0) {
                        m = m shl 1
                        e--
                    }
                    m = m and 0x03FF
                    sign or (e shl 23) or (m shl 13)
                }
            }
            31 -> sign or 0x7F800000 or (mant shl 13)
            else -> sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
        }
        return java.lang.Float.intBitsToFloat(outBits)
    }
}
