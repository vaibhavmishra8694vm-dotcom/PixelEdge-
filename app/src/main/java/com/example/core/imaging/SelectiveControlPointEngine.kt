package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Single Snapseed-style U-Point selective control point stored in normalized `[0..1]` UV space.
 * Combines aspect-corrected spatial radius falloff with edge-aware perceptual OKLab color/luma
 * affinity so local Brightness, Contrast, Saturation, Structure, and Warmth stay isolated to
 * tonal/chromatic regions matching the pin's sampled `(sampleR, sampleG, sampleB)` signature.
 */
data class SelectiveControlPoint(
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val radius: Float = DEFAULT_RADIUS,
    val affinityStrength: Float = DEFAULT_AFFINITY,
    val sampleR: Float = 0.18f,
    val sampleG: Float = 0.18f,
    val sampleB: Float = 0.18f,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val structure: Float = 0f,
    val warmth: Float = 0f,
    val isEnabled: Boolean = true
) {
    fun isNeutral(): Boolean =
        !isEnabled || (
            abs(brightness) < 0.0005f &&
                abs(contrast) < 0.0005f &&
                abs(saturation) < 0.0005f &&
                abs(structure) < 0.0005f &&
                abs(warmth) < 0.0005f
            )

    fun sanitized(): SelectiveControlPoint = SelectiveControlPoint(
        centerX = sanitizeUnit(centerX, 0.5f),
        centerY = sanitizeUnit(centerY, 0.5f),
        radius = if (radius.isFinite()) radius.coerceIn(MIN_RADIUS, MAX_RADIUS) else DEFAULT_RADIUS,
        affinityStrength = if (affinityStrength.isFinite()) {
            affinityStrength.coerceIn(MIN_AFFINITY, MAX_AFFINITY)
        } else {
            DEFAULT_AFFINITY
        },
        sampleR = if (sampleR.isFinite()) sampleR.coerceIn(0f, 4f) else 0.18f,
        sampleG = if (sampleG.isFinite()) sampleG.coerceIn(0f, 4f) else 0.18f,
        sampleB = if (sampleB.isFinite()) sampleB.coerceIn(0f, 4f) else 0.18f,
        brightness = if (brightness.isFinite()) brightness.coerceIn(-1.5f, 1.5f) else 0f,
        contrast = if (contrast.isFinite()) contrast.coerceIn(-1f, 1f) else 0f,
        saturation = if (saturation.isFinite()) saturation.coerceIn(-1f, 1f) else 0f,
        structure = if (structure.isFinite()) structure.coerceIn(-1f, 1f) else 0f,
        warmth = if (warmth.isFinite()) warmth.coerceIn(-1f, 1f) else 0f,
        isEnabled = isEnabled
    )

    companion object {
        const val MIN_RADIUS = 0.04f
        const val MAX_RADIUS = 0.75f
        const val DEFAULT_RADIUS = 0.24f
        const val MIN_AFFINITY = 0.05f
        const val MAX_AFFINITY = 1.0f
        const val DEFAULT_AFFINITY = 0.62f
    }
}

/**
 * Full typed parameter model for a non-destructive [com.example.core.graph.EditNodeKind.SELECTIVE_POINTS] node.
 */
data class SelectivePointsNodeParams(
    val points: List<SelectiveControlPoint> = emptyList()
) {
    fun isNeutral(): Boolean = points.none { !it.isNeutral() }

    companion object {
        fun fromNode(node: EditNode): SelectivePointsNodeParams = SelectivePointsNodeParams(
            points = SelectiveControlPointEngine.decodePoints(node.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS))
        )
    }
}

/**
 * Pure-Kotlin deterministic U-Point selective control-point engine matching `StudioSelectiveShaders`
 * 1:1 across GPU preview, 50MP tiled export, `.pxe` recipe persistence, and local JVM unit tests.
 */
object SelectiveControlPointEngine {

    const val FLOATS_PER_POINT = 13
    const val MAX_POINTS = 16

    fun encodePoints(points: List<SelectiveControlPoint>): List<Float> {
        val capped = points.take(MAX_POINTS)
        val out = ArrayList<Float>(capped.size * FLOATS_PER_POINT)
        for (raw in capped) {
            val p = raw.sanitized()
            out.add(p.centerX)
            out.add(p.centerY)
            out.add(p.radius)
            out.add(p.affinityStrength)
            out.add(p.sampleR)
            out.add(p.sampleG)
            out.add(p.sampleB)
            out.add(p.brightness)
            out.add(p.contrast)
            out.add(p.saturation)
            out.add(p.structure)
            out.add(p.warmth)
            out.add(if (p.isEnabled) 1f else 0f)
        }
        return out
    }

    fun decodePoints(raw: List<Float>?): List<SelectiveControlPoint> {
        if (raw.isNullOrEmpty()) return emptyList()
        val count = (raw.size / FLOATS_PER_POINT).coerceAtMost(MAX_POINTS)
        if (count <= 0) return emptyList()
        val out = ArrayList<SelectiveControlPoint>(count)
        for (i in 0 until count) {
            val b = i * FLOATS_PER_POINT
            out.add(
                SelectiveControlPoint(
                    centerX = raw[b],
                    centerY = raw[b + 1],
                    radius = raw[b + 2],
                    affinityStrength = raw[b + 3],
                    sampleR = raw[b + 4],
                    sampleG = raw[b + 5],
                    sampleB = raw[b + 6],
                    brightness = raw[b + 7],
                    contrast = raw[b + 8],
                    saturation = raw[b + 9],
                    structure = raw[b + 10],
                    warmth = raw[b + 11],
                    isEnabled = raw[b + 12].let { !it.isFinite() || it > 0.5f }
                ).sanitized()
            )
        }
        return out
    }

    /**
     * Evaluates the combined spatial cosine falloff * OKLab edge-aware chromatic/luma affinity
     * weight in `[0..1]` for [pin] at UV `(u, v)` and linear pixel `(linearR, linearG, linearB)`.
     */
    fun evaluatePinWeight(
        pin: SelectiveControlPoint,
        u: Float,
        v: Float,
        linearR: Float,
        linearG: Float,
        linearB: Float,
        imageAspect: Float
    ): Float {
        val p = pin.sanitized()
        if (!p.isEnabled) return 0f
        val (sx, sy) = MaskEngine.metricScaleForAspect(imageAspect)
        val dx = (u.coerceIn(0f, 1f) - p.centerX) * sx
        val dy = (v.coerceIn(0f, 1f) - p.centerY) * sy
        val dist = hypot(dx, dy)
        if (dist >= p.radius) return 0f

        val t = ((dist / max(p.radius, 0.005f) - 0.10f) / 0.90f).coerceIn(0f, 1f)
        val spatialW = MaskEngine.cosineFalloff(t)

        val (pL, pA, pB) = MaskEngine.linearRgbToOkLab(linearR, linearG, linearB)
        val (sL, sA, sB) = MaskEngine.linearRgbToOkLab(p.sampleR, p.sampleG, p.sampleB)
        val dL = pL - sL
        val dA = pA - sA
        val dB = pB - sB
        val okDistSq = 0.45f * dL * dL + dA * dA + dB * dB
        val sigma = (0.42f - p.affinityStrength * 0.34f).coerceIn(0.06f, 0.45f)
        val chromaW = exp(-okDistSq / (2f * sigma * sigma)).coerceIn(0f, 1f)

        return (spatialW * chromaW).coerceIn(0f, 1f)
    }

    /**
     * Pure-Kotlin reference pixel evaluator matching `StudioSelectiveShaders.applySelectivePoints`
     * for single-pixel / local JVM verification (with optional micro-detail neighborhood delta).
     */
    fun evaluatePixel(
        points: List<SelectiveControlPoint>,
        u: Float,
        v: Float,
        linearR: Float,
        linearG: Float,
        linearB: Float,
        imageAspect: Float,
        localStructureDelta: Float = 0f
    ): Triple<Float, Float, Float> {
        var r = max(linearR, 0f)
        var g = max(linearG, 0f)
        var b = max(linearB, 0f)
        if (points.isEmpty()) return Triple(r, g, b)

        for (raw in points.take(MAX_POINTS)) {
            val p = raw.sanitized()
            if (p.isNeutral()) continue
            val w = evaluatePinWeight(p, u, v, r, g, b, imageAspect)
            if (w <= 0.0005f) continue

            // 1) Brightness (EV)
            val expGain = 2f.pow(p.brightness * 1.15f)
            var ar = r * expGain
            var ag = g * expGain
            var ab = b * expGain

            // 2) Contrast around 0.18 mid-gray pivot
            if (abs(p.contrast) > 0.0005f) {
                val cPow = 2f.pow(p.contrast * 0.85f)
                ar = 0.18f * (max(ar, 1e-5f) / 0.18f).pow(cPow)
                ag = 0.18f * (max(ag, 1e-5f) / 0.18f).pow(cPow)
                ab = 0.18f * (max(ab, 1e-5f) / 0.18f).pow(cPow)
            }

            // 3) Warmth shift
            if (abs(p.warmth) > 0.0005f) {
                ar *= 2f.pow(p.warmth * 0.22f)
                ab *= 2f.pow(-p.warmth * 0.22f)
            }

            // 4) Saturation around linear luma
            val lum = 0.2126f * ar + 0.7152f * ag + 0.0722f * ab
            val satFactor = max(0f, 1f + p.saturation)
            ar = max(lum + (ar - lum) * satFactor, 0f)
            ag = max(lum + (ag - lum) * satFactor, 0f)
            ab = max(lum + (ab - lum) * satFactor, 0f)

            // 5) Micro-structure gain
            if (abs(p.structure) > 0.0005f && abs(localStructureDelta) > 1e-5f) {
                val basePercL = max(0.2126f * ar + 0.7152f * ag + 0.0722f * ab, 0f).pow(0.45f)
                val softDelta = localStructureDelta / (1f + abs(localStructureDelta) * 2.4f)
                val targetPercL = max(basePercL + softDelta * p.structure * 0.85f, 0f)
                val gain = (targetPercL / max(basePercL, 1e-4f)).pow(2.2222f).coerceIn(0.35f, 2.5f)
                ar *= gain
                ag *= gain
                ab *= gain
            }

            r += (ar - r) * w
            g += (ag - g) * w
            b += (ab - b) * w
        }
        return Triple(max(r, 0f), max(g, 0f), max(b, 0f))
    }

}

private fun sanitizeUnit(value: Float, fallback: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else fallback

