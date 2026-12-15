package com.example.core.imaging

import android.graphics.Bitmap
import com.example.core.graph.EditGraph
import com.example.core.graph.MaskReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Three tonal zones for 3-way color grading wheels inside [com.example.core.graph.EditNodeKind.COLOR_GRADE_LUT].
 */
enum class ColorWheelZone(
    val displayName: String,
    val shortLabel: String,
    val hueParamKey: String,
    val satParamKey: String,
    val lumParamKey: String
) {
    SHADOWS(
        displayName = "Shadows",
        shortLabel = "SHAD",
        hueParamKey = EditGraph.PARAM_GRADE_SHADOW_HUE,
        satParamKey = EditGraph.PARAM_GRADE_SHADOW_SAT,
        lumParamKey = EditGraph.PARAM_GRADE_SHADOW_LUM
    ),
    MIDTONES(
        displayName = "Midtones",
        shortLabel = "MID",
        hueParamKey = EditGraph.PARAM_GRADE_MID_HUE,
        satParamKey = EditGraph.PARAM_GRADE_MID_SAT,
        lumParamKey = EditGraph.PARAM_GRADE_MID_LUM
    ),
    HIGHLIGHTS(
        displayName = "Highlights",
        shortLabel = "HIGH",
        hueParamKey = EditGraph.PARAM_GRADE_HIGH_HUE,
        satParamKey = EditGraph.PARAM_GRADE_HIGH_SAT,
        lumParamKey = EditGraph.PARAM_GRADE_HIGH_LUM
    )
}

/**
 * Eight perceptual hue bands for selective HSL color adjustments.
 */
enum class HslBand(
    val displayName: String,
    val shortLabel: String,
    val centerHueDeg: Float,
    val halfWidthDeg: Float,
    val swatchArgb: Long
) {
    RED("Red", "R", 0f, 32f, 0xFFEF4444),
    ORANGE("Orange", "O", 30f, 30f, 0xFFF97316),
    YELLOW("Yellow", "Y", 60f, 36f, 0xFFEAB308),
    GREEN("Green", "G", 120f, 52f, 0xFF22C55E),
    AQUA("Aqua", "A", 180f, 48f, 0xFF06B6D4),
    BLUE("Blue", "B", 240f, 44f, 0xFF3B82F6),
    PURPLE("Purple", "P", 280f, 38f, 0xFFA855F7),
    MAGENTA("Magenta", "M", 320f, 38f, 0xFFEC4899)
}

/**
 * Hue, Saturation, and Luminance offsets for one [HslBand], normalized to `[-1, 1]`.
 */
data class HslBandAdjustment(
    val hue: Float = 0f,
    val saturation: Float = 0f,
    val luminance: Float = 0f
) {
    fun sanitized(): HslBandAdjustment = HslBandAdjustment(
        hue = if (hue.isFinite()) hue.coerceIn(-1f, 1f) else 0f,
        saturation = if (saturation.isFinite()) saturation.coerceIn(-1f, 1f) else 0f,
        luminance = if (luminance.isFinite()) luminance.coerceIn(-1f, 1f) else 0f
    )

    fun isNeutral(): Boolean =
        abs(hue) < 0.0005f && abs(saturation) < 0.0005f && abs(luminance) < 0.0005f
}

/**
 * Built-in GPU-evaluated non-destructive node masks serialized via [MaskReference].
 */
enum class StudioMaskPreset(
    val maskId: String,
    val displayName: String,
    val description: String,
    val shaderMaskType: Int
) {
    NONE("", "Full Image", "Apply adjustment across entire frame", 0),
    RADIAL_CENTER("mask_radial_center", "Radial Center", "Smooth elliptical center spotlight", 1),
    LINEAR_TOP("mask_linear_top", "Top Gradient", "Graduated top-to-bottom falloff", 2),
    LUMA_HIGHLIGHTS("mask_luma_highlights", "Highlights", "Target bright tonal regions", 3),
    LUMA_SHADOWS("mask_luma_shadows", "Shadows", "Target deep shadow regions", 4);

    fun toMaskReference(inverted: Boolean = false, featherPx: Float = 0.5f): MaskReference? =
        if (this == NONE) null else MaskReference(maskId = maskId, inverted = inverted, featherPx = featherPx)

    companion object {
        fun fromMaskReference(maskRef: MaskReference?): StudioMaskPreset =
            entries.firstOrNull { it.maskId.isNotEmpty() && it.maskId == maskRef?.maskId } ?: NONE
    }
}

/**
 * Deterministic on-device White Balance estimate (`temperature`, `tint` in `[-1, 1]`).
 */
data class AutoWhiteBalanceSuggestion(
    val temperature: Float,
    val tint: Float
)

/**
 * Pure-Kotlin color math for 3-way color wheels, 8-band HSL LUT baking, and Auto White Balance.
 */
object ColorGradingEngine {

    const val HSL_LUT_SIZE = 256
    private const val HSL_FLOATS_PER_BAND = 3
    private const val TOTAL_HSL_FLOATS = 8 * HSL_FLOATS_PER_BAND

    fun defaultHslList(): List<Float> = List(TOTAL_HSL_FLOATS) { 0f }

    fun decodeHslBands(raw: List<Float>?): List<HslBandAdjustment> {
        val count = HslBand.entries.size
        if (raw == null || raw.size < count * HSL_FLOATS_PER_BAND) {
            return List(count) { HslBandAdjustment() }
        }
        return List(count) { idx ->
            val base = idx * HSL_FLOATS_PER_BAND
            HslBandAdjustment(
                hue = raw[base],
                saturation = raw[base + 1],
                luminance = raw[base + 2]
            ).sanitized()
        }
    }

    fun encodeHslBands(bands: List<HslBandAdjustment>): List<Float> {
        val out = ArrayList<Float>(TOTAL_HSL_FLOATS)
        for (i in HslBand.entries.indices) {
            val adj = bands.getOrNull(i)?.sanitized() ?: HslBandAdjustment()
            out.add(adj.hue)
            out.add(adj.saturation)
            out.add(adj.luminance)
        }
        return out
    }

    fun updateHslBand(
        raw: List<Float>?,
        band: HslBand,
        transform: (HslBandAdjustment) -> HslBandAdjustment
    ): List<Float> {
        val current = decodeHslBands(raw).toMutableList()
        current[band.ordinal] = transform(current[band.ordinal]).sanitized()
        return encodeHslBands(current)
    }

    fun isHslNeutral(bands: List<HslBandAdjustment>): Boolean =
        bands.all { it.isNeutral() }

    /**
     * Converts a Color Wheel `(hueDeg [0..360], saturation [0..1])` into a zero-luma-bias
     * chromatic tint vector `(r, g, b)` safe for 16-bit linear scene-referred color grading.
     */
    fun computeWheelTintRgb(hueDeg: Float, saturation: Float): FloatArray {
        val safeHue = if (hueDeg.isFinite()) ((hueDeg % 360f) + 360f) % 360f else 0f
        val safeSat = if (saturation.isFinite()) saturation.coerceIn(0f, 1f) else 0f
        if (safeSat <= 0.0005f) return floatArrayOf(0f, 0f, 0f)

        val rad = safeHue * (PI.toFloat() / 180f)
        val rRaw = cos(rad)
        val gRaw = cos(rad - (2f * PI.toFloat() / 3f))
        val bRaw = cos(rad + (2f * PI.toFloat() / 3f))

        // Remove luminance bias (Rec.709 weights) so chromatic wheel tint preserves exposure cleanly
        val lumaBias = 0.2126f * rRaw + 0.7152f * gRaw + 0.0722f * bRaw
        return floatArrayOf(
            (rRaw - lumaBias) * safeSat,
            (gRaw - lumaBias) * safeSat,
            (bRaw - lumaBias) * safeSat
        )
    }

    /**
     * Bakes a smooth 256x1 RGBA LUT indexed by hue `[0..1)` with raised-cosine circular blending
     * across all 8 [HslBand]s. Encoded into `[0, 1]` (`delta * 0.5 + 0.5`) for FP16/RGBA8 precision.
     */
    fun bakeHslLut256(bands: List<HslBandAdjustment>): FloatArray {
        val sanitized = List(HslBand.entries.size) { i ->
            bands.getOrNull(i)?.sanitized() ?: HslBandAdjustment()
        }
        val lut = FloatArray(HSL_LUT_SIZE * 4)
        for (i in 0 until HSL_LUT_SIZE) {
            val hueDeg = (i.toFloat() / HSL_LUT_SIZE.toFloat()) * 360f
            var weightSum = 0f
            var hAccum = 0f
            var sAccum = 0f
            var lAccum = 0f

            for (band in HslBand.entries) {
                val dist = circularHueDistanceDeg(hueDeg, band.centerHueDeg)
                if (dist < band.halfWidthDeg) {
                    val w = 0.5f * (1f + cos(PI.toFloat() * (dist / band.halfWidthDeg)))
                    val adj = sanitized[band.ordinal]
                    hAccum += adj.hue * w
                    sAccum += adj.saturation * w
                    lAccum += adj.luminance * w
                    weightSum += w
                }
            }
            val norm = max(weightSum, 1f)
            val hDelta = (hAccum / norm).coerceIn(-1f, 1f)
            val sDelta = (sAccum / norm).coerceIn(-1f, 1f)
            val lDelta = (lAccum / norm).coerceIn(-1f, 1f)

            val base = i * 4
            lut[base] = hDelta * 0.5f + 0.5f
            lut[base + 1] = sDelta * 0.5f + 0.5f
            lut[base + 2] = lDelta * 0.5f + 0.5f
            lut[base + 3] = 1f
        }
        return lut
    }

    fun circularHueDistanceDeg(aDeg: Float, bDeg: Float): Float {
        val diff = abs(((aDeg - bDeg) % 360f + 540f) % 360f - 180f)
        return diff.coerceIn(0f, 180f)
    }

    /**
     * Deterministic Gray-World + highlight-safe on-device Auto White Balance estimator.
     */
    fun analyzeAutoWhiteBalance(bitmap: Bitmap): AutoWhiteBalanceSuggestion {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return AutoWhiteBalanceSuggestion(0f, 0f)
        }
        val w = bitmap.width
        val h = bitmap.height
        val stride = max(1, min(w, h) / 140)
        val row = IntArray(w)
        var rSum = 0.0
        var gSum = 0.0
        var bSum = 0.0
        var count = 0L

        var y = 0
        while (y < h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                val px = row[x]
                val r = ((px ushr 16) and 0xFF) / 255.0
                val g = ((px ushr 8) and 0xFF) / 255.0
                val b = (px and 0xFF) / 255.0
                val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
                // Ignore clipped blacks & specular highlights for clean illuminant estimation
                if (luma in 0.08..0.92) {
                    rSum += r
                    gSum += g
                    bSum += b
                    count++
                }
                x += stride
            }
            y += stride
        }
        if (count == 0L) return AutoWhiteBalanceSuggestion(0f, 0f)
        return analyzeAutoWhiteBalanceFromMeans(
            meanR = (rSum / count).toFloat(),
            meanG = (gSum / count).toFloat(),
            meanB = (bSum / count).toFloat()
        )
    }

    fun analyzeAutoWhiteBalanceFromMeans(
        meanR: Float,
        meanG: Float,
        meanB: Float
    ): AutoWhiteBalanceSuggestion {
        if (!meanR.isFinite() || !meanG.isFinite() || !meanB.isFinite()) {
            return AutoWhiteBalanceSuggestion(0f, 0f)
        }
        val r = meanR.coerceAtLeast(0.02f)
        val g = meanG.coerceAtLeast(0.02f)
        val b = meanB.coerceAtLeast(0.02f)
        val ln2 = ln(2.0).toFloat()

        // Positive temp warms (boosts R, reduces B); negative cools. Dampen to preserve mood.
        val rbLog = (ln(b / r) / ln2)
        val temperature = (rbLog * 0.75f).coerceIn(-0.75f, 0.75f)

        // Positive tint shifts magenta (reduces G relative to R/B); negative shifts green.
        val rbAvg = 0.5f * (r + b)
        val gmLog = (ln(g / rbAvg) / ln2)
        val tint = (gmLog * 0.70f).coerceIn(-0.65f, 0.65f)

        return AutoWhiteBalanceSuggestion(
            temperature = kotlin.math.round(temperature * 100f) / 100f,
            tint = kotlin.math.round(tint * 100f) / 100f
        )
    }

    // Keep unused sin import warning away? Let's verify sin isn't needed -> remove unused import if any.
    internal fun unitAngleSin(deg: Float): Float = sin(deg * (PI.toFloat() / 180f))
}
