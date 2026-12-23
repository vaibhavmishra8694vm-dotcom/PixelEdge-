package com.example.core.ai

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue
import kotlin.math.abs

/**
 * Non-destructive parameters for the [com.example.core.graph.EditNodeKind.AI_RESTORE] node.
 * Covers Deblur, Denoise, Balanced, Super-Resolution (2x/4x), and guarded Face/Detail restoration.
 * All floats are sanitized with `.isFinite()` clamping to prevent NaN/Inf propagation across
 * tiled DSP inference, 16-bit GL preview shaders, and full-resolution export.
 */
data class AiRestorationParams(
    val strength: Float = DEFAULT_STRENGTH,
    val deblurAmount: Float = DEFAULT_DEBLUR,
    val denoiseAmount: Float = DEFAULT_DENOISE,
    val detailPreserve: Float = DEFAULT_DETAIL_PRESERVE,
    val blend: Float = DEFAULT_BLEND,
    val scaleFactor: Int = DEFAULT_SCALE_FACTOR,
    val mode: AiRestoreMode = AiRestoreMode.BALANCED,
    val bypassed: Boolean = false,
    val assetKey: String = "",
    val modelSha256: String = "",
    val engineLabel: String = "",
    val usedMlModel: Boolean = false
) {
    fun sanitized(): AiRestorationParams {
        val safeMode = mode
        val safeScale = normalizeScaleFactor(if (safeMode.isUpscale) safeMode.scaleFactor else scaleFactor)
        val rawDetail = finiteClamp(detailPreserve, 0f, 1f, DEFAULT_DETAIL_PRESERVE)
        val guardedDetail = if (safeMode.isFaceRestore) {
            rawDetail.coerceAtLeast(MIN_FACE_DETAIL_PRESERVE)
        } else {
            rawDetail
        }
        val rawBlend = finiteClamp(blend, 0f, 1f, DEFAULT_BLEND)
        val guardedBlend = rawBlend.coerceAtMost(safeMode.maxBlendLimit)
        return copy(
            strength = finiteClamp(strength, 0f, 1f, DEFAULT_STRENGTH),
            deblurAmount = finiteClamp(deblurAmount, 0f, 1f, DEFAULT_DEBLUR),
            denoiseAmount = finiteClamp(denoiseAmount, 0f, 1f, DEFAULT_DENOISE),
            detailPreserve = guardedDetail,
            blend = guardedBlend,
            scaleFactor = safeScale
        )
    }

    fun isNeutral(): Boolean {
        val s = sanitized()
        if (s.bypassed || s.strength < 0.001f || s.blend < 0.001f) return true
        return when (s.mode) {
            AiRestoreMode.UPSCALE_2X, AiRestoreMode.UPSCALE_4X, AiRestoreMode.FACE_RESTORE -> false
            AiRestoreMode.BALANCED, AiRestoreMode.DEBLUR, AiRestoreMode.DENOISE ->
                s.deblurAmount < 0.001f && s.denoiseAmount < 0.001f
        }
    }

    /**
     * Effective output blend in `[0, mode.maxBlendLimit]` (capped at 0.85 for FACE_RESTORE
     * to prevent waxy/plastic over-smoothing).
     */
    fun effectiveBlend(): Float {
        val s = sanitized()
        if (s.bypassed) return 0f
        return (s.strength * s.blend).coerceIn(0f, s.mode.maxBlendLimit)
    }

    /**
     * Effective deblur gain weighted by [mode], master [strength], and [blend] in `[0, 1]`.
     */
    fun effectiveDeblurGain(): Float {
        val s = sanitized()
        if (s.bypassed) return 0f
        val modeMult = when (s.mode) {
            AiRestoreMode.BALANCED -> 1.0f
            AiRestoreMode.DEBLUR -> 1.35f
            AiRestoreMode.DENOISE -> 0.45f
            AiRestoreMode.UPSCALE_2X -> 0.90f
            AiRestoreMode.UPSCALE_4X -> 1.15f
            AiRestoreMode.FACE_RESTORE -> 0.65f
        }
        return (s.strength * s.blend * s.deblurAmount * modeMult).coerceIn(0f, 1f)
    }

    /**
     * Effective denoise gain weighted by [mode], master [strength], and [blend] in `[0, 1]`.
     */
    fun effectiveDenoiseGain(): Float {
        val s = sanitized()
        if (s.bypassed) return 0f
        val modeMult = when (s.mode) {
            AiRestoreMode.BALANCED -> 1.0f
            AiRestoreMode.DEBLUR -> 0.45f
            AiRestoreMode.DENOISE -> 1.35f
            AiRestoreMode.UPSCALE_2X -> 0.40f
            AiRestoreMode.UPSCALE_4X -> 0.55f
            AiRestoreMode.FACE_RESTORE -> 0.72f
        }
        val cap = if (s.mode.isFaceRestore) MAX_FACE_DENOISE_GAIN else 1.0f
        return (s.strength * s.blend * s.denoiseAmount * modeMult).coerceIn(0f, cap)
    }

    /**
     * Effective upscale factor (`1`, `2`, or `4`).
     */
    fun effectiveScaleFactor(): Int {
        val s = sanitized()
        if (s.bypassed) return 1
        return if (s.mode.isUpscale) s.mode.scaleFactor else 1
    }

    fun toNodeParameters(): Map<String, NodeParamValue> {
        val s = sanitized()
        return mapOf(
            EditGraph.PARAM_AI_RESTORE_STRENGTH to NodeParamValue.FloatValue(s.strength),
            EditGraph.PARAM_AI_RESTORE_DEBLUR to NodeParamValue.FloatValue(s.deblurAmount),
            EditGraph.PARAM_AI_RESTORE_DENOISE to NodeParamValue.FloatValue(s.denoiseAmount),
            EditGraph.PARAM_AI_RESTORE_DETAIL to NodeParamValue.FloatValue(s.detailPreserve),
            EditGraph.PARAM_AI_RESTORE_BLEND to NodeParamValue.FloatValue(s.blend),
            EditGraph.PARAM_AI_RESTORE_SCALE to NodeParamValue.IntValue(s.scaleFactor),
            EditGraph.PARAM_AI_RESTORE_MODE to NodeParamValue.StringValue(s.mode.id),
            EditGraph.PARAM_AI_RESTORE_BYPASS to NodeParamValue.BoolValue(s.bypassed),
            EditGraph.PARAM_AI_RESTORE_ASSET_KEY to NodeParamValue.StringValue(s.assetKey),
            EditGraph.PARAM_AI_RESTORE_MODEL_SHA to NodeParamValue.StringValue(s.modelSha256),
            EditGraph.PARAM_AI_RESTORE_ENGINE_LABEL to NodeParamValue.StringValue(s.engineLabel),
            EditGraph.PARAM_AI_RESTORE_USED_ML to NodeParamValue.BoolValue(s.usedMlModel)
        )
    }

    companion object {
        const val DEFAULT_STRENGTH = 0f
        const val DEFAULT_DEBLUR = 0.50f
        const val DEFAULT_DENOISE = 0.55f
        const val DEFAULT_DETAIL_PRESERVE = 0.65f
        const val DEFAULT_BLEND = 1.0f
        const val DEFAULT_SCALE_FACTOR = 1
        const val AUTO_STRENGTH = 0.60f

        // Anti-plastic safety guards for Face/Detail restoration
        const val MAX_FACE_RESTORE_BLEND = 0.85f
        const val MAX_FACE_DENOISE_GAIN = 0.68f
        const val MIN_FACE_DETAIL_PRESERVE = 0.40f

        fun normalizeScaleFactor(raw: Int): Int = when {
            raw >= 4 -> 4
            raw >= 2 -> 2
            else -> 1
        }

        fun fromNode(node: EditNode): AiRestorationParams {
            val mode = AiRestoreMode.fromStoredId(
                node.stringParam(EditGraph.PARAM_AI_RESTORE_MODE, AiRestoreMode.BALANCED.id)
            )
            val storedScale = node.intParam(EditGraph.PARAM_AI_RESTORE_SCALE, mode.scaleFactor)
            return AiRestorationParams(
                strength = node.floatParam(EditGraph.PARAM_AI_RESTORE_STRENGTH, DEFAULT_STRENGTH),
                deblurAmount = node.floatParam(EditGraph.PARAM_AI_RESTORE_DEBLUR, DEFAULT_DEBLUR),
                denoiseAmount = node.floatParam(EditGraph.PARAM_AI_RESTORE_DENOISE, DEFAULT_DENOISE),
                detailPreserve = node.floatParam(EditGraph.PARAM_AI_RESTORE_DETAIL, DEFAULT_DETAIL_PRESERVE),
                blend = node.floatParam(EditGraph.PARAM_AI_RESTORE_BLEND, DEFAULT_BLEND),
                scaleFactor = if (mode.isUpscale) mode.scaleFactor else normalizeScaleFactor(storedScale),
                mode = mode,
                bypassed = node.boolParam(EditGraph.PARAM_AI_RESTORE_BYPASS, false),
                assetKey = node.stringParam(EditGraph.PARAM_AI_RESTORE_ASSET_KEY, ""),
                modelSha256 = node.stringParam(EditGraph.PARAM_AI_RESTORE_MODEL_SHA, ""),
                engineLabel = node.stringParam(EditGraph.PARAM_AI_RESTORE_ENGINE_LABEL, ""),
                usedMlModel = node.boolParam(EditGraph.PARAM_AI_RESTORE_USED_ML, false)
            ).sanitized()
        }

        fun presetForMode(mode: AiRestoreMode, strength: Float = AUTO_STRENGTH): AiRestorationParams {
            val safeStrength = finiteClamp(strength, 0f, 1f, AUTO_STRENGTH)
            return when (mode) {
                AiRestoreMode.BALANCED -> AiRestorationParams(
                    strength = safeStrength,
                    deblurAmount = 0.52f,
                    denoiseAmount = 0.58f,
                    detailPreserve = 0.65f,
                    blend = 1.0f,
                    scaleFactor = 1,
                    mode = mode,
                    bypassed = false
                )
                AiRestoreMode.DEBLUR -> AiRestorationParams(
                    strength = safeStrength,
                    deblurAmount = 0.78f,
                    denoiseAmount = 0.30f,
                    detailPreserve = 0.72f,
                    blend = 1.0f,
                    scaleFactor = 1,
                    mode = mode,
                    bypassed = false
                )
                AiRestoreMode.DENOISE -> AiRestorationParams(
                    strength = safeStrength,
                    deblurAmount = 0.25f,
                    denoiseAmount = 0.82f,
                    detailPreserve = 0.60f,
                    blend = 1.0f,
                    scaleFactor = 1,
                    mode = mode,
                    bypassed = false
                )
                AiRestoreMode.UPSCALE_2X -> AiRestorationParams(
                    strength = safeStrength,
                    deblurAmount = 0.62f,
                    denoiseAmount = 0.32f,
                    detailPreserve = 0.78f,
                    blend = 1.0f,
                    scaleFactor = 2,
                    mode = mode,
                    bypassed = false
                )
                AiRestoreMode.UPSCALE_4X -> AiRestorationParams(
                    strength = safeStrength,
                    deblurAmount = 0.72f,
                    denoiseAmount = 0.40f,
                    detailPreserve = 0.82f,
                    blend = 1.0f,
                    scaleFactor = 4,
                    mode = mode,
                    bypassed = false
                )
                AiRestoreMode.FACE_RESTORE -> AiRestorationParams(
                    strength = safeStrength.coerceAtMost(0.85f),
                    deblurAmount = 0.55f,
                    denoiseAmount = 0.48f,
                    detailPreserve = 0.76f,
                    blend = 0.75f,
                    scaleFactor = 1,
                    mode = mode,
                    bypassed = false
                )
            }.sanitized()
        }

        private fun finiteClamp(value: Float, min: Float, max: Float, fallback: Float): Float {
            if (!value.isFinite()) return fallback
            val clamped = value.coerceIn(min, max)
            return if (abs(clamped) < 1e-6f) 0f else clamped
        }
    }
}
