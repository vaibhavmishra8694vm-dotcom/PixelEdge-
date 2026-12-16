package com.example.core.imaging

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Non-destructive edge-aware mask refinement settings attached to a [NodeMaskStack].
 *
 * Operates deterministically inside both the 16-bit linear GPU compositor and pure-Kotlin
 * reference math across preview zoom levels, tiled 50MP exports, and `.pxe` recipes.
 */
data class MaskRefinementParams(
    val edgeSnap: Float = DEFAULT_EDGE_SNAP,
    val featherRadius: Float = DEFAULT_FEATHER,
    val shiftEdge: Float = DEFAULT_SHIFT_EDGE,
    val density: Float = DEFAULT_DENSITY
) {
    fun sanitized(): MaskRefinementParams = MaskRefinementParams(
        edgeSnap = if (edgeSnap.isFinite()) edgeSnap.coerceIn(0f, 1f) else DEFAULT_EDGE_SNAP,
        featherRadius = if (featherRadius.isFinite()) featherRadius.coerceIn(0f, 1f) else DEFAULT_FEATHER,
        shiftEdge = if (shiftEdge.isFinite()) shiftEdge.coerceIn(-1f, 1f) else DEFAULT_SHIFT_EDGE,
        density = if (density.isFinite()) density.coerceIn(0f, 1f) else DEFAULT_DENSITY
    )

    fun isNeutral(): Boolean {
        val c = sanitized()
        return c.edgeSnap <= EPSILON &&
            c.featherRadius <= EPSILON &&
            abs(c.shiftEdge) <= EPSILON &&
            abs(c.density - 1f) <= EPSILON
    }

    fun needsSceneRefinePass(): Boolean {
        val c = sanitized()
        return c.edgeSnap > EPSILON ||
            c.featherRadius > EPSILON ||
            abs(c.shiftEdge) > EPSILON
    }

    fun summaryBadge(): String {
        val c = sanitized()
        if (isNeutral()) return "Default"
        val parts = ArrayList<String>(4)
        if (c.edgeSnap > EPSILON) parts.add("Snap ${(c.edgeSnap * 100f).roundToInt()}%")
        if (c.featherRadius > EPSILON) parts.add("Feather ${(c.featherRadius * 100f).roundToInt()}%")
        if (abs(c.shiftEdge) > EPSILON) {
            val pct = (c.shiftEdge * 100f).roundToInt()
            parts.add("Shift ${if (pct > 0) "+$pct" else "$pct"}%")
        }
        if (abs(c.density - 1f) > EPSILON) parts.add("Density ${(c.density * 100f).roundToInt()}%")
        return parts.joinToString(" • ")
    }

    companion object {
        private const val EPSILON = 0.001f

        const val DEFAULT_EDGE_SNAP = 0f
        const val DEFAULT_FEATHER = 0f
        const val DEFAULT_SHIFT_EDGE = 0f
        const val DEFAULT_DENSITY = 1f

        const val PARAM_EDGE_SNAP = 0
        const val PARAM_FEATHER = 1
        const val PARAM_SHIFT_EDGE = 2
        const val PARAM_DENSITY = 3
        const val PARAM_COUNT = 4
    }
}

/**
 * Pure-Kotlin reference implementation of PixelEdge's edge-aware mask refinement kernel,
 * matching `StudioMaskShaders.refineMaskPass` 1:1.
 */
object MaskRefinementEngine {

    fun paramLabel(index: Int): String = when (index.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)) {
        MaskRefinementParams.PARAM_EDGE_SNAP -> "Edge Snap"
        MaskRefinementParams.PARAM_FEATHER -> "Feather"
        MaskRefinementParams.PARAM_SHIFT_EDGE -> "Shift Edge"
        else -> "Density"
    }

    fun paramRange(index: Int): ClosedFloatingPointRange<Float> = when (index.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)) {
        MaskRefinementParams.PARAM_SHIFT_EDGE -> -1f..1f
        else -> 0f..1f
    }

    fun paramDefault(index: Int): Float = when (index.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)) {
        MaskRefinementParams.PARAM_DENSITY -> 1f
        else -> 0f
    }

    fun paramValue(params: MaskRefinementParams, index: Int): Float {
        val c = params.sanitized()
        return when (index.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)) {
            MaskRefinementParams.PARAM_EDGE_SNAP -> c.edgeSnap
            MaskRefinementParams.PARAM_FEATHER -> c.featherRadius
            MaskRefinementParams.PARAM_SHIFT_EDGE -> c.shiftEdge
            else -> c.density
        }
    }

    fun withParamValue(params: MaskRefinementParams, index: Int, value: Float): MaskRefinementParams {
        val c = params.sanitized()
        val safe = if (value.isFinite()) value else paramDefault(index)
        return when (index.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)) {
            MaskRefinementParams.PARAM_EDGE_SNAP -> c.copy(edgeSnap = safe.coerceIn(0f, 1f))
            MaskRefinementParams.PARAM_FEATHER -> c.copy(featherRadius = safe.coerceIn(0f, 1f))
            MaskRefinementParams.PARAM_SHIFT_EDGE -> c.copy(shiftEdge = safe.coerceIn(-1f, 1f))
            else -> c.copy(density = safe.coerceIn(0f, 1f))
        }.sanitized()
    }

    fun formatParamValue(params: MaskRefinementParams, index: Int): String {
        val v = paramValue(params, index)
        val pct = (v * 100f).roundToInt()
        return when (index.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)) {
            MaskRefinementParams.PARAM_SHIFT_EDGE -> if (pct > 0) "+$pct%" else "$pct%"
            else -> "$pct%"
        }
    }

    /**
     * Evaluates Photoshop/Lightroom-style mask density (`density = 1f` -> full isolation identity,
     * `density < 1f` -> lifts unmasked shadow floor smoothly toward `1.0`).
     */
    fun evaluateDensity(maskWeight: Float, density: Float): Float {
        val m = if (maskWeight.isFinite()) maskWeight.coerceIn(0f, 1f) else 0f
        val d = if (density.isFinite()) density.coerceIn(0f, 1f) else 1f
        return ((1f - d) + d * m).coerceIn(0f, 1f)
    }

    /**
     * Evaluates guided edge-snap, edge-preserving feathering, and edge-aware contract/expand shift
     * for a center pixel given neighborhood mask values & perceptual luma samples.
     */
    fun evaluateRefinementAt(
        centerMask: Float,
        centerPerceptualLuma: Float,
        neighborMasks: FloatArray,
        neighborPerceptualLumas: FloatArray,
        params: MaskRefinementParams
    ): Float {
        val p = params.sanitized()
        val mC = if (centerMask.isFinite()) centerMask.coerceIn(0f, 1f) else 0f
        if (!p.needsSceneRefinePass() || neighborMasks.isEmpty() || neighborPerceptualLumas.isEmpty()) {
            return mC
        }

        val lC = if (centerPerceptualLuma.isFinite()) centerPerceptualLuma else 0.5f
        val sigmaL = 0.45f + (0.032f - 0.45f) * p.edgeSnap
        val inv2Sigma2 = 1f / max(2f * sigmaL * sigmaL, 1e-4f)

        var sumW = 1f
        var sumM = mC
        var dilated = mC
        var eroded = mC

        val count = minOf(neighborMasks.size, neighborPerceptualLumas.size)
        for (i in 0 until count) {
            val mN = if (neighborMasks[i].isFinite()) neighborMasks[i].coerceIn(0f, 1f) else mC
            val lN = if (neighborPerceptualLumas[i].isFinite()) neighborPerceptualLumas[i] else lC
            val dL = lN - lC
            val wGuide = exp(-(dL * dL) * inv2Sigma2).coerceIn(0f, 1f)

            sumW += wGuide
            sumM += mN * wGuide

            val guidedVal = mC + (mN - mC) * wGuide
            if (guidedVal > dilated) dilated = guidedVal
            if (guidedVal < eroded) eroded = guidedVal
        }

        val guidedMean = (sumM / max(sumW, 1e-4f)).coerceIn(0f, 1f)
        val shifted = if (p.shiftEdge >= 0f) {
            mC + (dilated - mC) * p.shiftEdge
        } else {
            mC + (eroded - mC) * (-p.shiftEdge)
        }

        val featherMix = max(p.featherRadius * 0.90f, p.edgeSnap * 0.45f).coerceIn(0f, 0.95f)
        val blended = shifted + (guidedMean - shifted) * featherMix

        val snapStrength = (p.edgeSnap * (1f - p.featherRadius * 0.65f)).coerceIn(0f, 1f)
        val snapPower = 1f + snapStrength * 2.2f
        val result = contrastSnap(blended, snapPower)
        return if (result.isFinite()) result.coerceIn(0f, 1f) else mC
    }

    /**
     * Joint chromatic + luminance guided mask refinement matching `StudioMaskShaders.refineMaskPass`.
     * Prevents edge bleed across isoluminant color boundaries (e.g., portrait hair/skin against cool sky)
     * while sanitizing NaN/Inf and extreme HDR linear RGB inputs.
     */
    fun evaluateRefinementColorAt(
        centerMask: Float,
        centerLinearRgb: FloatArray,
        neighborMasks: FloatArray,
        neighborLinearRgbFlat: FloatArray,
        params: MaskRefinementParams
    ): Float {
        val p = params.sanitized()
        val mC = if (centerMask.isFinite()) centerMask.coerceIn(0f, 1f) else 0f
        if (!p.needsSceneRefinePass() ||
            centerLinearRgb.size < 3 ||
            neighborMasks.isEmpty() ||
            neighborLinearRgbFlat.size < 3
        ) {
            return mC
        }

        val fcR = sanitizeLinearToPerceptual(centerLinearRgb[0])
        val fcG = sanitizeLinearToPerceptual(centerLinearRgb[1])
        val fcB = sanitizeLinearToPerceptual(centerLinearRgb[2])
        val lC = 0.299f * fcR + 0.587f * fcG + 0.114f * fcB
        val caR = fcR - lC
        val caG = fcG - lC
        val caB = fcB - lC

        val sigmaF = 0.46f + (0.034f - 0.46f) * p.edgeSnap
        val inv2Sigma2 = 1f / max(2f * sigmaF * sigmaF, 1e-4f)

        var sumW = 1f
        var sumM = mC
        var dilated = mC
        var eroded = mC

        val count = minOf(neighborMasks.size, neighborLinearRgbFlat.size / 3)
        for (i in 0 until count) {
            val base = i * 3
            val fnR = sanitizeLinearToPerceptual(neighborLinearRgbFlat[base])
            val fnG = sanitizeLinearToPerceptual(neighborLinearRgbFlat[base + 1])
            val fnB = sanitizeLinearToPerceptual(neighborLinearRgbFlat[base + 2])
            val lN = 0.299f * fnR + 0.587f * fnG + 0.114f * fnB
            val dl = lN - lC
            val dcaR = (fnR - lN) - caR
            val dcaG = (fnG - lN) - caG
            val dcaB = (fnB - lN) - caB
            val distSq = dl * dl + 1.45f * (dcaR * dcaR + dcaG * dcaG + dcaB * dcaB)
            val wGuide = exp(-distSq * inv2Sigma2).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }

            val mN = if (neighborMasks[i].isFinite()) neighborMasks[i].coerceIn(0f, 1f) else mC
            sumW += wGuide
            sumM += mN * wGuide

            val guidedVal = mC + (mN - mC) * wGuide
            if (guidedVal > dilated) dilated = guidedVal
            if (guidedVal < eroded) eroded = guidedVal
        }

        val guidedMean = (sumM / max(sumW, 1e-4f)).coerceIn(0f, 1f)
        val shifted = if (p.shiftEdge >= 0f) {
            mC + (dilated - mC) * p.shiftEdge
        } else {
            mC + (eroded - mC) * (-p.shiftEdge)
        }

        val featherMix = max(p.featherRadius * 0.90f, p.edgeSnap * 0.45f).coerceIn(0f, 0.95f)
        val blended = shifted + (guidedMean - shifted) * featherMix

        val snapStrength = (p.edgeSnap * (1f - p.featherRadius * 0.65f)).coerceIn(0f, 1f)
        val snapPower = 1f + snapStrength * 2.2f
        val result = contrastSnap(blended, snapPower)
        return if (result.isFinite()) result.coerceIn(0f, 1f) else mC
    }

    private fun sanitizeLinearToPerceptual(channel: Float): Float {
        if (!channel.isFinite()) return 0f
        return channel.coerceIn(0f, 8f).pow(0.45f)
    }

    private fun contrastSnap(v: Float, power: Float): Float {
        val safe = if (v.isFinite()) v else 0f
        val c = safe.coerceIn(0f, 1f)
        if (power <= 1.001f) return c
        return if (c < 0.5f) {
            0.5f * (2f * c).pow(power)
        } else {
            1f - 0.5f * (2f * (1f - c)).pow(power)
        }
    }
}
