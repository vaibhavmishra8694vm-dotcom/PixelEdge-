package com.example.core.imaging.raw

import com.example.core.imaging.ColorSpaceManager
import com.example.core.imaging.DisplayColorTarget
import kotlin.math.abs
import kotlin.math.pow

/**
 * Pure-Kotlin RAW color science & demosaic reference engine.
 *
 * Implements:
 * - Black/white level linearization keeping highlights above `1.0` intact for `GL_RGBA16F`
 * - White balance multipliers from `AsShotNeutral`
 * - Illuminant mired-space interpolation (`ColorMatrix1/2` and `ForwardMatrix1/2`)
 * - Camera RGB -> Linear sRGB / Display P3 working-space 3x3 column-major matrices
 * - `BaselineExposure` EV gain
 * - CPU Malvar-He-Cutler (gradient-corrected) and bilinear demosaic reference implementations
 */
object RawColorMath {

    // XYZ (D65) -> Linear sRGB/Rec.709 (D65), row-major
    private val XYZ_D65_TO_LINEAR_SRGB_ROW_MAJOR = floatArrayOf(
        3.2404542f, -1.5371385f, -0.4985314f,
        -0.9692660f, 1.8760108f, 0.0415560f,
        0.0556434f, -0.2040259f, 1.0572252f
    )

    // Bradford chromatic adaptation D50 -> D65 (used with DNG ForwardMatrix which targets D50 XYZ)
    private val BRADFORD_D50_TO_D65_ROW_MAJOR = floatArrayOf(
        0.9555766f, -0.0230393f, 0.0631636f,
        -0.0282895f, 1.0099416f, 0.0210077f,
        0.0122982f, -0.0204830f, 1.3299098f
    )

    // Standard DNG CIE illuminant tag -> Correlated Color Temperature (Kelvin)
    fun illuminantToKelvin(code: Int): Float = when (code) {
        1, 9, 20 -> 5500f  // Daylight / Fine weather / D55
        2 -> 4200f         // Fluorescent
        3, 17 -> 2856f     // Tungsten / Standard A
        4, 21 -> 6504f     // Flash / D65
        10 -> 6000f        // Cloudy
        11, 22 -> 7500f    // Shade / D75
        12 -> 6430f        // Daylight Fluorescent
        13 -> 5000f        // Day White Fluorescent
        14 -> 4230f        // Cool White Fluorescent
        15 -> 3450f        // White Fluorescent
        18 -> 4874f        // Standard B
        19 -> 6774f        // Standard C
        23 -> 5003f        // D50
        24 -> 3200f        // ISO Studio Tungsten
        else -> 5500f
    }

    /**
     * Estimates CCT from `AsShotNeutral` using McCamy's cubic approximation in CIE xy space
     * after mapping camera neutral through the midpoint color matrix (2 iterations).
     */
    fun estimateColorTemperatureKelvin(meta: DngMetadata): Float {
        val neutral = meta.asShotNeutral
        if (neutral.size < 3) return 5500f
        val r = neutral[0].takeIf { it.isFinite() && it > 1e-5f } ?: 1f
        val g = neutral[1].takeIf { it.isFinite() && it > 1e-5f } ?: 1f
        val b = neutral[2].takeIf { it.isFinite() && it > 1e-5f } ?: 1f

        val cm1 = meta.colorMatrix1
        val cm2 = meta.colorMatrix2
        if (cm1 == null && cm2 == null) {
            // Simple heuristic from R/B neutral ratio when no camera matrices are embedded
            val ratio = (b / r).coerceIn(0.2f, 5f)
            return (5500f / ratio.pow(0.85f)).coerceIn(2000f, 12000f)
        }

        val t1 = illuminantToKelvin(meta.calibrationIlluminant1)
        val t2 = illuminantToKelvin(meta.calibrationIlluminant2)
        var cct = 5500f
        repeat(3) {
            val w = miredInterpolationWeight(cct, t1, t2)
            val cm = interpolateMatrices(cm1 ?: cm2!!, cm2 ?: cm1!!, w)
            val invCm = invert3x3(cm) ?: return@repeat
            val xyz = mulMat3Vec3(invCm, r, g, b)
            val sum = xyz[0] + xyz[1] + xyz[2]
            if (sum > 1e-5f) {
                val x = xyz[0] / sum
                val y = xyz[1] / sum
                val denom = (0.1858f - y).takeIf { abs(it) > 1e-5f } ?: return 5500f
                val n = (x - 0.3320f) / denom
                val est = 449f * n * n * n + 3525f * n * n + 6823.3f * n + 5520.33f
                if (est.isFinite()) cct = est.coerceIn(2000f, 20000f)
            }
        }
        return cct
    }

    /**
     * Returns interpolation weight `w in [0..1]` where `0` = matrix 1 and `1` = matrix 2,
     * interpolating linearly in inverse Kelvin (mireds) per DNG specification section 6.
     */
    fun miredInterpolationWeight(cctKelvin: Float, kelvin1: Float, kelvin2: Float): Float {
        val m = 1e6f / cctKelvin.coerceIn(1500f, 25000f)
        val m1 = 1e6f / kelvin1.coerceIn(1500f, 25000f)
        val m2 = 1e6f / kelvin2.coerceIn(1500f, 25000f)
        val denom = m2 - m1
        if (abs(denom) < 1e-4f) return 0.5f
        return ((m - m1) / denom).coerceIn(0f, 1f)
    }

    /**
     * Builds the final **column-major** 3x3 matrix converting white-balanced camera linear RGB
     * directly into PixelEdge's linear scene-referred working space (Linear sRGB or Display P3).
     *
     * Uses `ForwardMatrix1/2` when present (DNG preferred), otherwise `ColorMatrix1/2` inverted.
     */
    fun buildCameraToWorkingMatrixColMajor(
        meta: DngMetadata,
        target: DisplayColorTarget = DisplayColorTarget.SRGB_DISPLAY
    ): FloatArray {
        val cct = estimateColorTemperatureKelvin(meta)
        val t1 = illuminantToKelvin(meta.calibrationIlluminant1)
        val t2 = illuminantToKelvin(meta.calibrationIlluminant2)
        val w = miredInterpolationWeight(cct, t1, t2)

        val camToXyzD65RowMajor: FloatArray = when {
            meta.forwardMatrix1 != null || meta.forwardMatrix2 != null -> {
                val fm1 = meta.forwardMatrix1 ?: meta.forwardMatrix2!!
                val fm2 = meta.forwardMatrix2 ?: meta.forwardMatrix1!!
                val fm = interpolateMatrices(fm1, fm2, w)
                // ForwardMatrix maps WB-scaled CameraRGB -> XYZ D50; adapt D50 -> D65
                mulMat3(BRADFORD_D50_TO_D65_ROW_MAJOR, fm)
            }
            meta.colorMatrix1 != null || meta.colorMatrix2 != null -> {
                val cm1 = meta.colorMatrix1 ?: meta.colorMatrix2!!
                val cm2 = meta.colorMatrix2 ?: meta.colorMatrix1!!
                val cm = interpolateMatrices(cm1, cm2, w)
                invert3x3(cm) ?: identity3x3()
            }
            else -> {
                // Safe identity fallback when no DNG matrix tags exist
                return ColorSpaceManager.MATRIX_IDENTITY.copyOf()
            }
        }

        val camToLinearSrgbRowMajor = mulMat3(XYZ_D65_TO_LINEAR_SRGB_ROW_MAJOR, camToXyzD65RowMajor)
        // Normalize rows so neutral gray (1, 1, 1) maps cleanly to (1, 1, 1) without color cast
        val normalizedRowMajor = normalizeRowsToNeutral(camToLinearSrgbRowMajor)
        val srgbColMajor = rowMajorToColMajor(normalizedRowMajor)
        return if (target == DisplayColorTarget.DISPLAY_P3_WIDE) {
            mulMat3ColMajor(ColorSpaceManager.MATRIX_LINEAR_SRGB_TO_DISPLAY_P3, srgbColMajor)
        } else {
            srgbColMajor
        }
    }

    /**
     * Linearizes a single raw sensor sample: `(sample - black) / (white - black)`.
     * Clamps only negative noise floor to `0f` — values above `1.0f` are preserved for FP16 highlights!
     */
    fun linearizeSample(
        rawValue: Float,
        blackLevel: Float,
        whiteLevel: Float,
        channelGain: Float = 1f
    ): Float {
        val denom = (whiteLevel - blackLevel).coerceAtLeast(1f)
        val norm = ((rawValue - blackLevel) / denom).coerceAtLeast(0f)
        return (norm * channelGain).coerceAtLeast(0f)
    }

    /**
     * Exposure scale multiplier for DNG `BaselineExposure` EV tag.
     */
    fun baselineExposureGain(ev: Float): Float =
        2.0.pow(ev.coerceIn(-6f, 6f).toDouble()).toFloat()

    /**
     * Precomputes normalized linear parameters ready for GPU upload or CPU demosaic.
     */
    data class RawDevelopParams(
        val cfaPattern: CfaPattern,
        val blackLevels: FloatArray, // length 4 (2x2 repeat cell)
        val whiteLevels: FloatArray, // length 3 (R, G, B)
        val wbGains: FloatArray,     // length 3 (R, G, B)
        val baselineExposureGain: Float,
        val cameraToWorkingColMajor: FloatArray,
        val estimatedCctKelvin: Float
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is RawDevelopParams) return false
            return cfaPattern == other.cfaPattern &&
                baselineExposureGain == other.baselineExposureGain &&
                estimatedCctKelvin == other.estimatedCctKelvin &&
                blackLevels.contentEquals(other.blackLevels) &&
                whiteLevels.contentEquals(other.whiteLevels) &&
                wbGains.contentEquals(other.wbGains) &&
                cameraToWorkingColMajor.contentEquals(other.cameraToWorkingColMajor)
        }

        override fun hashCode(): Int {
            var r = cfaPattern.hashCode()
            r = 31 * r + baselineExposureGain.hashCode()
            r = 31 * r + cameraToWorkingColMajor.contentHashCode()
            return r
        }
    }

    fun buildDevelopParams(
        meta: DngMetadata,
        target: DisplayColorTarget = DisplayColorTarget.SRGB_DISPLAY
    ): RawDevelopParams {
        val bl = FloatArray(4) { idx ->
            val rx = idx and 1
            val ry = (idx ushr 1) and 1
            meta.blackLevelAt(meta.activeArea.left + rx, meta.activeArea.top + ry)
        }
        val wl = FloatArray(3) { ch -> meta.whiteLevelForChannel(ch) }
        val wb = meta.whiteBalanceMultipliers()
        val evGain = baselineExposureGain(meta.baselineExposureEv)
        val cct = estimateColorTemperatureKelvin(meta)
        val mat = buildCameraToWorkingMatrixColMajor(meta, target)
        return RawDevelopParams(
            cfaPattern = meta.cfaPattern,
            blackLevels = bl,
            whiteLevels = wl,
            wbGains = wb,
            baselineExposureGain = evGain,
            cameraToWorkingColMajor = mat,
            estimatedCctKelvin = cct
        )
    }

    /**
     * CPU reference **Malvar-He-Cutler (gradient-corrected)** demosaic + WB + camera matrix + EV gain.
     * Writes linear unclamped RGB (`>= 0f`, highlights `> 1f` preserved) into a float array `[r,g,b,...]`
     * of size `region.width * region.height * 3`.
     */
    fun demosaicMalvarHeCutlerCpu(
        region: RawBayerRegion,
        params: RawDevelopParams,
        applyColorMatrix: Boolean = true
    ): FloatArray {
        val w = region.width
        val h = region.height
        val plane = linearizePlane(region, params)
        val out = FloatArray(w * h * 3)
        val cfa = params.cfaPattern
        val ox = region.originX
        val oy = region.originY

        fun at(x: Int, y: Int): Float {
            val cx = x.coerceIn(0, w - 1)
            val cy = y.coerceIn(0, h - 1)
            return plane[cy * w + cx]
        }

        val m = params.cameraToWorkingColMajor
        val wb = params.wbGains
        val ev = params.baselineExposureGain

        for (y in 0 until h) {
            for (x in 0 until w) {
                val color = cfa.colorAt(ox + x, oy + y)
                val c = at(x, y)
                val n1 = at(x, y - 1); val s1 = at(x, y + 1)
                val w1 = at(x - 1, y); val e1 = at(x + 1, y)
                val n2 = at(x, y - 2); val s2 = at(x, y + 2)
                val w2 = at(x - 2, y); val e2 = at(x + 2, y)
                val nw = at(x - 1, y - 1); val ne = at(x + 1, y - 1)
                val sw = at(x - 1, y + 1); val se = at(x + 1, y + 1)

                var r: Float
                var g: Float
                var b: Float
                when (color) {
                    0 -> { // Red pixel
                        r = c
                        g = (4f * c + 2f * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) / 8f
                        b = (6f * c + 2f * (nw + ne + sw + se) - 1.5f * (n2 + s2 + w2 + e2)) / 8f
                    }
                    2 -> { // Blue pixel
                        b = c
                        g = (4f * c + 2f * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) / 8f
                        r = (6f * c + 2f * (nw + ne + sw + se) - 1.5f * (n2 + s2 + w2 + e2)) / 8f
                    }
                    else -> { // Green pixel
                        g = c
                        val onRedRow = cfa.isGreenOnRedRow(ox + x, oy + y)
                        val hGrad = (5f * c + 4f * (w1 + e1) - (w2 + e2 + nw + ne + sw + se) + 0.5f * (n2 + s2)) / 8f
                        val vGrad = (5f * c + 4f * (n1 + s1) - (n2 + s2 + nw + ne + sw + se) + 0.5f * (w2 + e2)) / 8f
                        if (onRedRow) {
                            r = hGrad
                            b = vGrad
                        } else {
                            r = vGrad
                            b = hGrad
                        }
                    }
                }

                // Preserve highlights > 1.0, clamp only negative ringing from gradient kernel
                r = (r.coerceAtLeast(0f)) * wb[0]
                g = (g.coerceAtLeast(0f)) * wb[1]
                b = (b.coerceAtLeast(0f)) * wb[2]

                val outIdx = (y * w + x) * 3
                if (applyColorMatrix) {
                    // Column-major mat3 multiplication
                    out[outIdx] = ((m[0] * r + m[3] * g + m[6] * b) * ev).coerceAtLeast(0f)
                    out[outIdx + 1] = ((m[1] * r + m[4] * g + m[7] * b) * ev).coerceAtLeast(0f)
                    out[outIdx + 2] = ((m[2] * r + m[5] * g + m[8] * b) * ev).coerceAtLeast(0f)
                } else {
                    out[outIdx] = (r * ev).coerceAtLeast(0f)
                    out[outIdx + 1] = (g * ev).coerceAtLeast(0f)
                    out[outIdx + 2] = (b * ev).coerceAtLeast(0f)
                }
            }
        }
        return out
    }

    /**
     * CPU reference **bilinear** demosaic (simpler, used for unit comparisons or ultra-low-memory proxies).
     */
    fun demosaicBilinearCpu(
        region: RawBayerRegion,
        params: RawDevelopParams,
        applyColorMatrix: Boolean = true
    ): FloatArray {
        val w = region.width
        val h = region.height
        val plane = linearizePlane(region, params)
        val out = FloatArray(w * h * 3)
        val cfa = params.cfaPattern
        val ox = region.originX
        val oy = region.originY

        fun at(x: Int, y: Int): Float = plane[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]

        val m = params.cameraToWorkingColMajor
        val wb = params.wbGains
        val ev = params.baselineExposureGain

        for (y in 0 until h) {
            for (x in 0 until w) {
                val color = cfa.colorAt(ox + x, oy + y)
                val c = at(x, y)
                var r: Float
                var g: Float
                var b: Float
                when (color) {
                    0 -> {
                        r = c
                        g = 0.25f * (at(x - 1, y) + at(x + 1, y) + at(x, y - 1) + at(x, y + 1))
                        b = 0.25f * (at(x - 1, y - 1) + at(x + 1, y - 1) + at(x - 1, y + 1) + at(x + 1, y + 1))
                    }
                    2 -> {
                        b = c
                        g = 0.25f * (at(x - 1, y) + at(x + 1, y) + at(x, y - 1) + at(x, y + 1))
                        r = 0.25f * (at(x - 1, y - 1) + at(x + 1, y - 1) + at(x - 1, y + 1) + at(x + 1, y + 1))
                    }
                    else -> {
                        g = c
                        val onRedRow = cfa.isGreenOnRedRow(ox + x, oy + y)
                        val hAvg = 0.5f * (at(x - 1, y) + at(x + 1, y))
                        val vAvg = 0.5f * (at(x, y - 1) + at(x, y + 1))
                        if (onRedRow) {
                            r = hAvg; b = vAvg
                        } else {
                            r = vAvg; b = hAvg
                        }
                    }
                }
                r = r.coerceAtLeast(0f) * wb[0]
                g = g.coerceAtLeast(0f) * wb[1]
                b = b.coerceAtLeast(0f) * wb[2]

                val outIdx = (y * w + x) * 3
                if (applyColorMatrix) {
                    out[outIdx] = ((m[0] * r + m[3] * g + m[6] * b) * ev).coerceAtLeast(0f)
                    out[outIdx + 1] = ((m[1] * r + m[4] * g + m[7] * b) * ev).coerceAtLeast(0f)
                    out[outIdx + 2] = ((m[2] * r + m[5] * g + m[8] * b) * ev).coerceAtLeast(0f)
                } else {
                    out[outIdx] = (r * ev).coerceAtLeast(0f)
                    out[outIdx + 1] = (g * ev).coerceAtLeast(0f)
                    out[outIdx + 2] = (b * ev).coerceAtLeast(0f)
                }
            }
        }
        return out
    }

    /**
     * Converts a demosaiced Bayer region directly into a compact [LinearRgba16FBuffer]
     * (`GL_RGBA16F` / `GL_HALF_FLOAT`) without passing through 8-bit `ARGB_8888`.
     * Applies EXIF orientation when requested so GPU uploads stay upright.
     */
    fun demosaicToLinearRgba16F(
        region: RawBayerRegion,
        params: RawDevelopParams,
        orientation: Int = 1,
        useMalvarHeCutler: Boolean = true
    ): LinearRgba16FBuffer {
        val rgb = if (useMalvarHeCutler) {
            demosaicMalvarHeCutlerCpu(region, params, applyColorMatrix = true)
        } else {
            demosaicBilinearCpu(region, params, applyColorMatrix = true)
        }
        val sw = region.width
        val sh = region.height
        val swap = DngMetadata.swapsAxes(orientation)
        val outW = if (swap) sh else sw
        val outH = if (swap) sw else sh
        val buffer = LinearRgba16FBuffer.allocateDirect(outW, outH)
        val oneHalf = HalfFloatCodec.floatToHalf(1f)
        val dst = buffer.halfFloatRgba

        for (sy in 0 until sh) {
            for (sx in 0 until sw) {
                val (dx, dy) = mapOrientedPixel(sx, sy, sw, sh, orientation)
                val sIdx = (sy * sw + sx) * 3
                val dIdx = (dy * outW + dx) * 4
                dst.put(dIdx, HalfFloatCodec.floatToHalf(rgb[sIdx]))
                dst.put(dIdx + 1, HalfFloatCodec.floatToHalf(rgb[sIdx + 1]))
                dst.put(dIdx + 2, HalfFloatCodec.floatToHalf(rgb[sIdx + 2]))
                dst.put(dIdx + 3, oneHalf)
            }
        }
        dst.position(0)
        return buffer
    }

    /**
     * Quick linear-to-sRGB-8bit preview helper strictly for UI thumbnails / fallback masks
     * (never used as the primary linear RAW GPU input).
     */
    fun linearToSrgbByte(linearValue: Float): Int {
        val v = linearValue.coerceIn(0f, 1f)
        val srgb = if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f
        return (srgb * 255f + 0.5f).toInt().coerceIn(0, 255)
    }

    /**
     * Inverse sRGB EOTF used when decoding 8-bit lossy DNG JPEG tiles back into linear space.
     */
    fun srgbByteToLinear(byteValue: Int): Float {
        val s = (byteValue.coerceIn(0, 255)) / 255f
        return if (s <= 0.04045f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f)
    }

    /**
     * Converts DNG `AsShotWhiteXY` (CIE xy chromaticity) into camera `AsShotNeutral` RGB values
     * using the midpoint camera color matrix when available.
     */
    fun asShotWhiteXyToNeutral(
        xy: FloatArray,
        cm1: FloatArray?,
        cm2: FloatArray?
    ): FloatArray {
        if (xy.size < 2 || !xy[0].isFinite() || !xy[1].isFinite() || xy[1] <= 1e-4f) {
            return floatArrayOf(1f, 1f, 1f)
        }
        val x = xy[0].coerceIn(0.05f, 0.85f)
        val y = xy[1].coerceIn(0.05f, 0.85f)
        val xyzX = x / y
        val xyzY = 1f
        val xyzZ = (1f - x - y) / y
        val matrix = when {
            cm1 != null && cm2 != null -> interpolateMatrices(cm1, cm2, 0.5f)
            cm1 != null -> cm1
            cm2 != null -> cm2
            else -> return floatArrayOf(1f, 1f, 1f)
        }
        val cam = mulMat3Vec3(matrix, xyzX, xyzY, xyzZ)
        val g = cam[1].takeIf { it.isFinite() && it > 1e-5f } ?: return floatArrayOf(1f, 1f, 1f)
        val r = (cam[0] / g).takeIf { it.isFinite() && it > 1e-4f } ?: 1f
        val b = (cam[2] / g).takeIf { it.isFinite() && it > 1e-4f } ?: 1f
        return floatArrayOf(r.coerceIn(0.05f, 20f), 1f, b.coerceIn(0.05f, 20f))
    }

    /**
     * Evaluates DNG `ProfileToneCurve` (pairs `[x0, y0, x1, y1, ...]`) using piecewise linear
     * interpolation. Preserves linear highlight headroom above `1.0` cleanly without hard clipping.
     */
    fun evaluateProfileToneCurve(curve: FloatArray, input: Float): Float {
        if (curve.size < 4 || curve.size % 2 != 0 || !input.isFinite()) return input.coerceAtLeast(0f)
        val x = input.coerceAtLeast(0f)
        val count = curve.size / 2
        if (x <= curve[0]) {
            val x0 = curve[0]; val y0 = curve[1]
            val x1 = curve[2]; val y1 = curve[3]
            val dx = x1 - x0
            return if (dx > 1e-6f) (y0 + (x - x0) * (y1 - y0) / dx).coerceAtLeast(0f) else y0.coerceAtLeast(0f)
        }
        for (i in 0 until count - 1) {
            val x0 = curve[i * 2]
            val y0 = curve[i * 2 + 1]
            val x1 = curve[(i + 1) * 2]
            val y1 = curve[(i + 1) * 2 + 1]
            if (x <= x1) {
                val dx = x1 - x0
                if (dx <= 1e-6f) return y1.coerceAtLeast(0f)
                val t = (x - x0) / dx
                return (y0 + (y1 - y0) * t).coerceAtLeast(0f)
            }
        }
        val lastX = curve[(count - 1) * 2]
        val lastY = curve[(count - 1) * 2 + 1]
        // Keep values > last knot smoothly increasing so FP16 HDR highlights remain intact
        return (lastY + (x - lastX)).coerceAtLeast(0f)
    }

    /**
     * Precomputed linear parameters for demosaiced **LinearRaw** DNG development (no demosaic).
     */
    data class LinearRawDevelopParams(
        val blackLevels: FloatArray, // length 3 (R, G, B)
        val whiteLevels: FloatArray, // length 3 (R, G, B)
        val wbGains: FloatArray,     // length 3 (R, G, B)
        val baselineExposureGain: Float,
        val cameraToWorkingColMajor: FloatArray,
        val isLossyDngSrgb: Boolean,
        val gainMaps: List<DngGainMapInfo>,
        val profileToneCurve: FloatArray?,
        val applyCameraToneCurve: Boolean
    )

    fun buildLinearDevelopParams(
        meta: DngMetadata,
        target: DisplayColorTarget = DisplayColorTarget.SRGB_DISPLAY,
        applyCameraToneCurve: Boolean = false
    ): LinearRawDevelopParams {
        val bl = FloatArray(3) { ch -> meta.blackLevelForChannel(ch) }
        val wl = FloatArray(3) { ch -> meta.whiteLevelForChannel(ch) }
        val wb = if (meta.isLossyDng) floatArrayOf(1f, 1f, 1f) else meta.whiteBalanceMultipliers()
        val evGain = if (meta.isLossyDng) 1f else baselineExposureGain(meta.baselineExposureEv)
        val mat = if (meta.isLossyDng) {
            if (target == DisplayColorTarget.DISPLAY_P3_WIDE) {
                ColorSpaceManager.MATRIX_LINEAR_SRGB_TO_DISPLAY_P3.copyOf()
            } else {
                ColorSpaceManager.MATRIX_IDENTITY.copyOf()
            }
        } else {
            buildCameraToWorkingMatrixColMajor(meta, target)
        }
        val applicableMaps = meta.lensProfile?.gainMaps?.filter { it.isApplicable }.orEmpty()
        return LinearRawDevelopParams(
            blackLevels = bl,
            whiteLevels = wl,
            wbGains = wb,
            baselineExposureGain = evGain,
            cameraToWorkingColMajor = mat,
            isLossyDngSrgb = meta.isLossyDng,
            gainMaps = applicableMaps,
            profileToneCurve = meta.profileToneCurve,
            applyCameraToneCurve = applyCameraToneCurve && meta.hasProfileToneCurve
        )
    }

    /**
     * Develops a single raw RGB sample triplet at image coordinate `(absX, absY)` into linear
     * working-space RGB (sRGB or Display P3), preserving highlights `> 1.0`.
     */
    fun developLinearRgbPixel(
        rawR: Float,
        rawG: Float,
        rawB: Float,
        absX: Int,
        absY: Int,
        params: LinearRawDevelopParams,
        outRgb: FloatArray
    ) {
        var r: Float
        var g: Float
        var b: Float
        if (params.isLossyDngSrgb) {
            r = rawR.coerceAtLeast(0f)
            g = rawG.coerceAtLeast(0f)
            b = rawB.coerceAtLeast(0f)
        } else {
            val dR = (params.whiteLevels[0] - params.blackLevels[0]).coerceAtLeast(1e-4f)
            val dG = (params.whiteLevels[1] - params.blackLevels[1]).coerceAtLeast(1e-4f)
            val dB = (params.whiteLevels[2] - params.blackLevels[2]).coerceAtLeast(1e-4f)
            r = ((rawR - params.blackLevels[0]) / dR).coerceAtLeast(0f)
            g = ((rawG - params.blackLevels[1]) / dG).coerceAtLeast(0f)
            b = ((rawB - params.blackLevels[2]) / dB).coerceAtLeast(0f)

            if (params.gainMaps.isNotEmpty()) {
                for (gm in params.gainMaps) {
                    r *= gm.evaluateGain(absX, absY, 0)
                    g *= gm.evaluateGain(absX, absY, 1)
                    b *= gm.evaluateGain(absX, absY, 2)
                }
            }

            r *= params.wbGains[0]
            g *= params.wbGains[1]
            b *= params.wbGains[2]
        }

        val m = params.cameraToWorkingColMajor
        val ev = params.baselineExposureGain
        var wr = ((m[0] * r + m[3] * g + m[6] * b) * ev).coerceAtLeast(0f)
        var wg = ((m[1] * r + m[4] * g + m[7] * b) * ev).coerceAtLeast(0f)
        var wb = ((m[2] * r + m[5] * g + m[8] * b) * ev).coerceAtLeast(0f)

        val curve = params.profileToneCurve
        if (params.applyCameraToneCurve && curve != null) {
            wr = evaluateProfileToneCurve(curve, wr)
            wg = evaluateProfileToneCurve(curve, wg)
            wb = evaluateProfileToneCurve(curve, wb)
        }

        outRgb[0] = wr
        outRgb[1] = wg
        outRgb[2] = wb
    }

    private fun linearizePlane(region: RawBayerRegion, params: RawDevelopParams): FloatArray {
        val w = region.width
        val h = region.height
        val plane = FloatArray(w * h)
        val cfa = params.cfaPattern
        val ox = region.originX
        val oy = region.originY
        for (y in 0 until h) {
            val rowOff = y * w
            val blRow = ((oy + y) and 1) shl 1
            for (x in 0 until w) {
                val raw = (region.samples[rowOff + x].toInt() and 0xFFFF).toFloat()
                val bl = params.blackLevels[blRow or ((ox + x) and 1)]
                val ch = cfa.colorAt(ox + x, oy + y)
                val wl = params.whiteLevels[ch]
                // Preserve highlight values > 1.0f (only clamp below black floor to 0)
                val denom = (wl - bl).coerceAtLeast(1f)
                plane[rowOff + x] = ((raw - bl) / denom).coerceAtLeast(0f)
            }
        }
        return plane
    }

    internal fun mapOrientedPixel(sx: Int, sy: Int, w: Int, h: Int, orientation: Int): Pair<Int, Int> =
        when (orientation) {
            2 -> (w - 1 - sx) to sy
            3 -> (w - 1 - sx) to (h - 1 - sy)
            4 -> sx to (h - 1 - sy)
            5 -> sy to sx
            6 -> (h - 1 - sy) to sx
            7 -> (h - 1 - sy) to (w - 1 - sx)
            8 -> sy to (w - 1 - sx)
            else -> sx to sy
        }

    private fun interpolateMatrices(a: FloatArray, b: FloatArray, w: Float): FloatArray {
        val t = w.coerceIn(0f, 1f)
        val inv = 1f - t
        return FloatArray(9) { i -> a[i] * inv + b[i] * t }
    }

    internal fun mulMat3(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                out[r * 3 + c] =
                    a[r * 3] * b[c] +
                    a[r * 3 + 1] * b[3 + c] +
                    a[r * 3 + 2] * b[6 + c]
            }
        }
        return out
    }

    private fun mulMat3ColMajor(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (c in 0 until 3) {
            for (r in 0 until 3) {
                out[c * 3 + r] =
                    a[r] * b[c * 3] +
                    a[3 + r] * b[c * 3 + 1] +
                    a[6 + r] * b[c * 3 + 2]
            }
        }
        return out
    }

    private fun mulMat3Vec3(m: FloatArray, x: Float, y: Float, z: Float): FloatArray = floatArrayOf(
        m[0] * x + m[1] * y + m[2] * z,
        m[3] * x + m[4] * y + m[5] * z,
        m[6] * x + m[7] * y + m[8] * z
    )

    internal fun invert3x3(m: FloatArray): FloatArray? {
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
            m[1] * (m[3] * m[8] - m[5] * m[6]) +
            m[2] * (m[3] * m[7] - m[4] * m[6])
        if (!det.isFinite() || abs(det) < 1e-6f) return null
        val inv = 1f / det
        return floatArrayOf(
            (m[4] * m[8] - m[5] * m[7]) * inv,
            (m[2] * m[7] - m[1] * m[8]) * inv,
            (m[1] * m[5] - m[2] * m[4]) * inv,
            (m[5] * m[6] - m[3] * m[8]) * inv,
            (m[0] * m[8] - m[2] * m[6]) * inv,
            (m[2] * m[3] - m[0] * m[5]) * inv,
            (m[3] * m[7] - m[4] * m[6]) * inv,
            (m[1] * m[6] - m[0] * m[7]) * inv,
            (m[0] * m[4] - m[1] * m[3]) * inv
        )
    }

    private fun normalizeRowsToNeutral(m: FloatArray): FloatArray {
        val out = m.copyOf()
        for (r in 0 until 3) {
            val rowSum = out[r * 3] + out[r * 3 + 1] + out[r * 3 + 2]
            if (rowSum.isFinite() && abs(rowSum) > 1e-4f) {
                out[r * 3] /= rowSum
                out[r * 3 + 1] /= rowSum
                out[r * 3 + 2] /= rowSum
            }
        }
        return out
    }

    private fun rowMajorToColMajor(rm: FloatArray): FloatArray = floatArrayOf(
        rm[0], rm[3], rm[6],
        rm[1], rm[4], rm[7],
        rm[2], rm[5], rm[8]
    )

    private fun identity3x3(): FloatArray = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    )
}
