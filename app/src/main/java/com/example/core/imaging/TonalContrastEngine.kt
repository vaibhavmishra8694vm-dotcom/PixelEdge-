package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

/**
 * Parameters for the Snapseed-style Tonal Contrast node.
 * Separates fine/medium local luminance contrast across three tonal bands
 * (Low, Mid, High) with shadow and highlight clipping protection.
 */
data class TonalContrastParams(
    val highTones: Float = 0f,
    val midTones: Float = 0f,
    val lowTones: Float = 0f,
    val protectShadows: Float = 0.2f,
    val protectHighlights: Float = 0.2f
) {
    fun sanitized(): TonalContrastParams = TonalContrastParams(
        highTones = highTones.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        midTones = midTones.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        lowTones = lowTones.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        protectShadows = protectShadows.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.2f,
        protectHighlights = protectHighlights.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.2f
    )

    fun isNeutral(): Boolean {
        val s = sanitized()
        return abs(s.highTones) < 1e-4f && abs(s.midTones) < 1e-4f && abs(s.lowTones) < 1e-4f
    }

    fun toNodeParameters(): Map<String, NodeParamValue> {
        val s = sanitized()
        return mapOf(
            EditGraph.PARAM_TONAL_HIGH to NodeParamValue.FloatValue(s.highTones),
            EditGraph.PARAM_TONAL_MID to NodeParamValue.FloatValue(s.midTones),
            EditGraph.PARAM_TONAL_LOW to NodeParamValue.FloatValue(s.lowTones),
            EditGraph.PARAM_TONAL_PROTECT_SHADOWS to NodeParamValue.FloatValue(s.protectShadows),
            EditGraph.PARAM_TONAL_PROTECT_HIGHLIGHTS to NodeParamValue.FloatValue(s.protectHighlights)
        )
    }

    companion object {
        fun fromNode(node: EditNode): TonalContrastParams = TonalContrastParams(
            highTones = node.floatParam(EditGraph.PARAM_TONAL_HIGH, 0f),
            midTones = node.floatParam(EditGraph.PARAM_TONAL_MID, 0f),
            lowTones = node.floatParam(EditGraph.PARAM_TONAL_LOW, 0f),
            protectShadows = node.floatParam(EditGraph.PARAM_TONAL_PROTECT_SHADOWS, 0.2f),
            protectHighlights = node.floatParam(EditGraph.PARAM_TONAL_PROTECT_HIGHLIGHTS, 0.2f)
        ).sanitized()
    }
}

object TonalContrastEngine {

    /**
     * Pure-Kotlin reference pixel evaluator matching GLSL `applyTonalContrast`.
     * Uses perceptual luminance base/detail split so shadow/mid/highlight bands separate cleanly.
     */
    fun applyPixelReference(
        rgb: FloatArray,
        localMeanLinearLuma: Float,
        params: TonalContrastParams
    ): FloatArray {
        val s = params.sanitized()
        if (s.isNeutral()) return floatArrayOf(max(rgb[0], 0f), max(rgb[1], 0f), max(rgb[2], 0f))

        val r = max(rgb[0], 0f)
        val g = max(rgb[1], 0f)
        val b = max(rgb[2], 0f)
        val centerLinL = max(0.2126f * r + 0.7152f * g + 0.0722f * b, 1e-6f)
        val baseLinL = max(localMeanLinearLuma, 1e-6f)

        val centerP = centerLinL.pow(0.45f)
        val baseP = baseLinL.pow(0.45f)
        val detail = centerP - baseP
        val softDetail = detail / (1f + abs(detail) * 2.2f)

        val wLow = 1f - smoothstep(0.08f, 0.42f, centerP)
        val wHigh = smoothstep(0.54f, 0.92f, centerP)
        val wMid = (1f - wLow - wHigh).coerceIn(0f, 1f)

        val protSh = 1f - s.protectShadows * (1f - smoothstep(0.02f, 0.24f, centerP))
        val protHi = 1f - s.protectHighlights * smoothstep(0.76f, 1.02f, centerP)

        val delta = softDetail * (wLow * s.lowTones + wMid * s.midTones + wHigh * s.highTones) * 1.15f * protSh * protHi
        val targetP = max(centerP + delta, 1e-5f)
        val gain = (targetP / max(centerP, 1e-4f)).pow(2.2222f).coerceIn(0.25f, 3.0f)
        return floatArrayOf(max(r * gain, 0f), max(g * gain, 0f), max(b * gain, 0f))
    }

    /** Computes halo-safe separable local average luminance for JVM tile-boundary tests. */
    fun evalTileReference(
        fullImageLuma: FloatArray,
        fullWidth: Int,
        fullHeight: Int,
        tileLeft: Int,
        tileTop: Int,
        tileWidth: Int,
        tileHeight: Int,
        params: TonalContrastParams
    ): FloatArray {
        val out = FloatArray(tileWidth * tileHeight)
        val radius = 3
        for (ty in 0 until tileHeight) {
            val fy = (tileTop + ty).coerceIn(0, fullHeight - 1)
            for (tx in 0 until tileWidth) {
                val fx = (tileLeft + tx).coerceIn(0, fullWidth - 1)
                var sum = 0f
                var count = 0
                for (dy in -radius..radius) {
                    val sy = (fy + dy).coerceIn(0, fullHeight - 1)
                    for (dx in -radius..radius) {
                        val sx = (fx + dx).coerceIn(0, fullWidth - 1)
                        sum += fullImageLuma[sy * fullWidth + sx]
                        count++
                    }
                }
                val c = fullImageLuma[fy * fullWidth + fx]
                val avg = sum / count.coerceAtLeast(1)
                out[ty * tileWidth + tx] = applyPixelReference(floatArrayOf(c, c, c), avg, params)[0]
            }
        }
        return out
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(edge1 - edge0, 1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
