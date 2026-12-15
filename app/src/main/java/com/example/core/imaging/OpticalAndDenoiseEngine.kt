package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Edge-preserving Luminance & Chroma Noise Reduction parameters.
 */
data class NoiseReductionParams(
    val luminanceAmount: Float = 0f,
    val detailPreservation: Float = DEFAULT_DETAIL_PRESERVE,
    val chromaAmount: Float = 0f,
    val chromaEdgeProtect: Float = DEFAULT_CHROMA_EDGE_PROTECT
) {
    fun sanitized(): NoiseReductionParams = NoiseReductionParams(
        luminanceAmount = sanitizeUnitUnsigned(luminanceAmount),
        detailPreservation = sanitizeUnitUnsigned(detailPreservation, DEFAULT_DETAIL_PRESERVE),
        chromaAmount = sanitizeUnitUnsigned(chromaAmount),
        chromaEdgeProtect = sanitizeUnitUnsigned(chromaEdgeProtect, DEFAULT_CHROMA_EDGE_PROTECT)
    )

    fun isNeutral(): Boolean = luminanceAmount < EPS && chromaAmount < EPS

    fun requiredTileHaloPx(): Int = when {
        chromaAmount >= EPS -> 5
        luminanceAmount >= EPS -> 3
        else -> 0
    }

    companion object {
        const val DEFAULT_DETAIL_PRESERVE = 0.55f
        const val DEFAULT_CHROMA_EDGE_PROTECT = 0.60f
        private const val EPS = 0.0005f

        fun fromNode(node: EditNode): NoiseReductionParams = NoiseReductionParams(
            luminanceAmount = node.floatParam(EditGraph.PARAM_DENOISE_LUMA, 0f),
            detailPreservation = node.floatParam(EditGraph.PARAM_DENOISE_DETAIL, DEFAULT_DETAIL_PRESERVE),
            chromaAmount = node.floatParam(EditGraph.PARAM_DENOISE_CHROMA, 0f),
            chromaEdgeProtect = node.floatParam(EditGraph.PARAM_DENOISE_CHROMA_EDGE, DEFAULT_CHROMA_EDGE_PROTECT)
        ).sanitized()
    }
}

/**
 * Physical dark-channel atmospheric Dehaze parameters.
 */
data class DehazeParams(
    val strength: Float = 0f,
    val depthProtect: Float = DEFAULT_DEPTH_PROTECT,
    val highlightRollOff: Float = DEFAULT_HIGHLIGHT_ROLLOFF
) {
    fun sanitized(): DehazeParams = DehazeParams(
        strength = sanitizeUnitSigned(strength),
        depthProtect = sanitizeUnitUnsigned(depthProtect, DEFAULT_DEPTH_PROTECT),
        highlightRollOff = sanitizeUnitUnsigned(highlightRollOff, DEFAULT_HIGHLIGHT_ROLLOFF)
    )

    fun isNeutral(): Boolean = abs(strength) < EPS

    fun requiredTileHaloPx(): Int = if (abs(strength) >= EPS) 6 else 0

    companion object {
        const val DEFAULT_DEPTH_PROTECT = 0.50f
        const val DEFAULT_HIGHLIGHT_ROLLOFF = 0.65f
        private const val EPS = 0.0005f

        fun fromNode(node: EditNode): DehazeParams = DehazeParams(
            strength = node.floatParam(EditGraph.PARAM_DEHAZE_STRENGTH, 0f),
            depthProtect = node.floatParam(EditGraph.PARAM_DEHAZE_DEPTH_PROTECT, DEFAULT_DEPTH_PROTECT),
            highlightRollOff = node.floatParam(EditGraph.PARAM_DEHAZE_HIGHLIGHT_ROLLOFF, DEFAULT_HIGHLIGHT_ROLLOFF)
        ).sanitized()
    }
}

/**
 * Pro optical Vignette parameters (backward compatible with legacy amount + feather recipes).
 */
data class VignetteOpticsParams(
    val amount: Float = 0f,
    val midpoint: Float = DEFAULT_MIDPOINT,
    val roundness: Float = DEFAULT_ROUNDNESS,
    val feather: Float = DEFAULT_FEATHER,
    val highlightProtection: Float = DEFAULT_HIGHLIGHT_PROTECT
) {
    fun sanitized(): VignetteOpticsParams = VignetteOpticsParams(
        amount = sanitizeUnitSigned(amount),
        midpoint = sanitizeUnitUnsigned(midpoint, DEFAULT_MIDPOINT),
        roundness = sanitizeUnitUnsigned(roundness, DEFAULT_ROUNDNESS),
        feather = if (feather.isFinite()) feather.coerceIn(MIN_FEATHER, 1f) else DEFAULT_FEATHER,
        highlightProtection = sanitizeUnitUnsigned(highlightProtection, DEFAULT_HIGHLIGHT_PROTECT)
    )

    fun isNeutral(): Boolean = abs(amount) < 0.001f

    fun requiredTileHaloPx(): Int = 0

    companion object {
        const val DEFAULT_MIDPOINT = 0.50f
        const val DEFAULT_ROUNDNESS = 0.50f
        const val DEFAULT_FEATHER = 0.65f
        const val MIN_FEATHER = 0.15f
        const val DEFAULT_HIGHLIGHT_PROTECT = 0.50f

        fun fromNode(node: EditNode): VignetteOpticsParams = VignetteOpticsParams(
            amount = node.floatParam(EditGraph.PARAM_VIGNETTE_AMOUNT, 0f),
            midpoint = node.floatParam(EditGraph.PARAM_VIGNETTE_MIDPOINT, DEFAULT_MIDPOINT),
            roundness = node.floatParam(EditGraph.PARAM_VIGNETTE_ROUNDNESS, DEFAULT_ROUNDNESS),
            feather = node.floatParam(EditGraph.PARAM_VIGNETTE_FEATHER, DEFAULT_FEATHER),
            highlightProtection = node.floatParam(EditGraph.PARAM_VIGNETTE_HIGHLIGHT_PROTECT, DEFAULT_HIGHLIGHT_PROTECT)
        ).sanitized()
    }
}

/**
 * Optical Bloom / Glamour Glow parameters.
 */
data class BloomGlowParams(
    val intensity: Float = 0f,
    val threshold: Float = DEFAULT_THRESHOLD,
    val radius: Float = DEFAULT_RADIUS,
    val warmth: Float = DEFAULT_WARMTH
) {
    fun sanitized(): BloomGlowParams = BloomGlowParams(
        intensity = sanitizeUnitUnsigned(intensity),
        threshold = if (threshold.isFinite()) threshold.coerceIn(MIN_THRESHOLD, 1f) else DEFAULT_THRESHOLD,
        radius = if (radius.isFinite()) radius.coerceIn(MIN_RADIUS, 1f) else DEFAULT_RADIUS,
        warmth = sanitizeUnitSigned(warmth)
    )

    fun isNeutral(): Boolean = intensity < EPS

    fun requiredTileHaloPx(): Int =
        if (intensity < EPS) 0 else (2.0f + radius * 5.5f).roundToInt().coerceIn(2, 8)

    companion object {
        const val MIN_THRESHOLD = 0.15f
        const val DEFAULT_THRESHOLD = 0.65f
        const val MIN_RADIUS = 0.10f
        const val DEFAULT_RADIUS = 0.45f
        const val DEFAULT_WARMTH = 0.15f
        private const val EPS = 0.0005f

        fun fromNode(node: EditNode): BloomGlowParams = BloomGlowParams(
            intensity = node.floatParam(EditGraph.PARAM_BLOOM_INTENSITY, 0f),
            threshold = node.floatParam(EditGraph.PARAM_BLOOM_THRESHOLD, DEFAULT_THRESHOLD),
            radius = node.floatParam(EditGraph.PARAM_BLOOM_RADIUS, DEFAULT_RADIUS),
            warmth = node.floatParam(EditGraph.PARAM_BLOOM_WARMTH, DEFAULT_WARMTH)
        ).sanitized()
    }
}

/**
 * Analog film Halation backscatter parameters.
 */
data class HalationParams(
    val intensity: Float = 0f,
    val threshold: Float = DEFAULT_THRESHOLD,
    val spread: Float = DEFAULT_SPREAD,
    val warmth: Float = DEFAULT_WARMTH
) {
    fun sanitized(): HalationParams = HalationParams(
        intensity = sanitizeUnitUnsigned(intensity),
        threshold = if (threshold.isFinite()) threshold.coerceIn(MIN_THRESHOLD, 1f) else DEFAULT_THRESHOLD,
        spread = if (spread.isFinite()) spread.coerceIn(MIN_SPREAD, 1f) else DEFAULT_SPREAD,
        warmth = sanitizeUnitUnsigned(warmth, DEFAULT_WARMTH)
    )

    fun isNeutral(): Boolean = intensity < EPS

    fun requiredTileHaloPx(): Int =
        if (intensity < EPS) 0 else (2.0f + spread * 5.5f).roundToInt().coerceIn(2, 8)

    companion object {
        const val MIN_THRESHOLD = 0.20f
        const val DEFAULT_THRESHOLD = 0.72f
        const val MIN_SPREAD = 0.10f
        const val DEFAULT_SPREAD = 0.50f
        const val DEFAULT_WARMTH = 0.65f
        private const val EPS = 0.0005f

        fun fromNode(node: EditNode): HalationParams = HalationParams(
            intensity = node.floatParam(EditGraph.PARAM_HALATION_INTENSITY, 0f),
            threshold = node.floatParam(EditGraph.PARAM_HALATION_THRESHOLD, DEFAULT_THRESHOLD),
            spread = node.floatParam(EditGraph.PARAM_HALATION_SPREAD, DEFAULT_SPREAD),
            warmth = node.floatParam(EditGraph.PARAM_HALATION_WARMTH, DEFAULT_WARMTH)
        ).sanitized()
    }
}

/**
 * Lateral Chromatic Aberration & purple/green high-contrast Defringe parameters.
 */
data class ChromaticAberrationParams(
    val redCyanShift: Float = 0f,
    val blueYellowShift: Float = 0f,
    val defringeAmount: Float = 0f
) {
    fun sanitized(): ChromaticAberrationParams = ChromaticAberrationParams(
        redCyanShift = sanitizeUnitSigned(redCyanShift),
        blueYellowShift = sanitizeUnitSigned(blueYellowShift),
        defringeAmount = sanitizeUnitUnsigned(defringeAmount)
    )

    fun isNeutral(): Boolean =
        abs(redCyanShift) < EPS && abs(blueYellowShift) < EPS && defringeAmount < EPS

    fun requiredTileHaloPx(): Int = when {
        abs(redCyanShift) >= EPS || abs(blueYellowShift) >= EPS -> 6
        defringeAmount >= EPS -> 2
        else -> 0
    }

    companion object {
        private const val EPS = 0.0005f

        fun fromNode(node: EditNode): ChromaticAberrationParams = ChromaticAberrationParams(
            redCyanShift = node.floatParam(EditGraph.PARAM_CA_RED_CYAN, 0f),
            blueYellowShift = node.floatParam(EditGraph.PARAM_CA_BLUE_YELLOW, 0f),
            defringeAmount = node.floatParam(EditGraph.PARAM_CA_DEFRINGE, 0f)
        ).sanitized()
    }
}

/**
 * Pure-Kotlin reference calculations mirroring the 16-bit GPU optical & denoise shaders
 * for deterministic JVM verification and tile-overlap halo budgeting.
 */
object OpticalAndDenoiseEngine {

    /**
     * Computes atmospheric dark-channel transmission `t ∈ [minT..1]` matching the GPU Dehaze shader.
     */
    fun computeDarkChannelTransmission(
        localMinChannel: Float,
        strength: Float,
        depthProtect: Float
    ): Float {
        val safeMin = if (localMinChannel.isFinite()) localMinChannel.coerceIn(0f, 1.2f) else 0f
        val s = sanitizeUnitSigned(strength)
        if (s <= 0f) return 1f
        val omega = (s * 0.88f).coerceIn(0f, 0.92f)
        val minT = 0.22f + sanitizeUnitUnsigned(depthProtect, 0.5f) * 0.30f
        return (1f - omega * safeMin).coerceIn(minT, 1f)
    }

    /**
     * Computes optical vignette mask weight `w ∈ [0..1]` (`0` at center, `1` at far corners),
     * matching the upgraded GPU Vignette shader with midpoint, roundness, and feather.
     */
    fun computeVignetteMask(
        u: Float,
        v: Float,
        imageAspect: Float,
        params: VignetteOpticsParams
    ): Float {
        val p = params.sanitized()
        val asp = if (imageAspect.isFinite() && imageAspect > 0.1f) imageAspect else 1f
        val cx = (u.coerceIn(0f, 1f) - 0.5f) * 2f
        val cy = (v.coerceIn(0f, 1f) - 0.5f) * 2f

        val circleBlend = (p.roundness * 2f).coerceIn(0f, 1f)
        val ax = if (asp >= 1f) (1f + (asp - 1f) * circleBlend) else 1f
        val ay = if (asp < 1f) (1f + ((1f / asp) - 1f) * circleBlend) else 1f
        val dx = abs(cx * ax)
        val dy = abs(cy * ay)
        val normScale = max(ax, ay).coerceAtLeast(1f)

        val squircleFactor = ((p.roundness - 0.5f) * 2f).coerceIn(0f, 1f)
        val expP = 2f + squircleFactor * 1.6f
        val dist = ((dx / normScale).pow(expP) + (dy / normScale).pow(expP)).pow(1f / expP)

        val inner = (p.midpoint * 0.95f - p.feather * 0.38f).coerceIn(0.02f, 1.05f)
        val outer = (p.midpoint * 0.95f + 0.26f + p.feather * 0.80f).coerceIn(inner + 0.08f, 1.85f)
        return smoothstep(inner, outer, dist)
    }

    /**
     * Linear scene-referred halation backscatter RGB tint for warmth ∈ [0..1].
     */
    fun computeHalationTintRgb(warmth: Float): FloatArray {
        val w = sanitizeUnitUnsigned(warmth, HalationParams.DEFAULT_WARMTH)
        val r = 1.0f
        val g = 0.08f + w * 0.34f
        val b = 0.03f + w * 0.05f
        return floatArrayOf(r, g, b)
    }

    /**
     * Maximum spatial tap radius across all optical/denoise kernels for verifying tile overlap safety.
     */
    fun maxRequiredTileHaloPx(
        denoise: NoiseReductionParams = NoiseReductionParams(),
        dehaze: DehazeParams = DehazeParams(),
        bloom: BloomGlowParams = BloomGlowParams(),
        halation: HalationParams = HalationParams(),
        ca: ChromaticAberrationParams = ChromaticAberrationParams()
    ): Int = listOf(
        denoise.sanitized().requiredTileHaloPx(),
        dehaze.sanitized().requiredTileHaloPx(),
        bloom.sanitized().requiredTileHaloPx(),
        halation.sanitized().requiredTileHaloPx(),
        ca.sanitized().requiredTileHaloPx()
    ).maxOrNull() ?: 0

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0).coerceAtLeast(1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

private fun sanitizeUnitSigned(value: Float): Float =
    if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f

private fun sanitizeUnitUnsigned(value: Float, fallback: Float = 0f): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else fallback
