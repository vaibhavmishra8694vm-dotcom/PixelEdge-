package com.example.core.gpu

import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.GraphDirtyDiff
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.LevelsParams
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.ToneCurveEngine
import kotlin.math.abs

/**
 * Baked 256-entry RGBA float LUT paired with its node fingerprint for O(1) GPU dirty checks.
 */
class CurveLutPayload(
    val fingerprint: Long,
    val rgba256: FloatArray
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is CurveLutPayload && other.fingerprint == fingerprint)

    override fun hashCode(): Int = fingerprint.hashCode()
}

/**
 * 3-way color grading wheel uniform payload: each 4-float array holds (rTint, gTint, bTint, lum).
 */
class ColorWheelGpuPayload(
    val shadowsRgba: FloatArray,
    val midtonesRgba: FloatArray,
    val highlightsRgba: FloatArray
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is ColorWheelGpuPayload &&
                shadowsRgba.contentEquals(other.shadowsRgba) &&
                midtonesRgba.contentEquals(other.midtonesRgba) &&
                highlightsRgba.contentEquals(other.highlightsRgba)
            )

    override fun hashCode(): Int {
        var r = shadowsRgba.contentHashCode()
        r = 31 * r + midtonesRgba.contentHashCode()
        r = 31 * r + highlightsRgba.contentHashCode()
        return r
    }
}

/**
 * Per-node GPU mask parameters derived from [com.example.core.graph.MaskReference].
 */
data class MaskGpuPayload(
    val maskType: Int = 0,
    val inverted: Float = 0f,
    val feather: Float = 0.5f
)

/**
 * GPU-ready compiled instruction for a single non-destructive [EditNode] executed
 * inside the 16-bit linear scene-referred FBO stack.
 */
data class CompiledGpuNode(
    val nodeId: EditNodeId,
    val shaderKindId: Int,
    val opacity: Float,
    val blendModeId: Int,
    val p0: Float,
    val p1: Float,
    val p2: Float,
    val p3: Float,
    val p4: Float = 0f,
    val p5: Float = 0f,
    val curveLut: CurveLutPayload? = null,
    val colorWheels: ColorWheelGpuPayload? = null,
    val mask: MaskGpuPayload = MaskGpuPayload(),
    val cumulativeFingerprint: Long
)

data class CompiledGpuGraphPlan(
    val activeNodes: List<CompiledGpuNode>,
    val dirtyDiff: GraphDirtyDiff,
    val isBeforeOriginalBypass: Boolean
)

/**
 * Bridges immutable [EditGraph] models and dirty-node tracking into ordered GPU shader passes.
 */
object EditGraphGpuBridge {

    const val SHADER_KIND_EXPOSURE_TONE = 1
    const val SHADER_KIND_WHITE_BALANCE = 2
    const val SHADER_KIND_COLOR_GRADE = 3
    const val SHADER_KIND_VIGNETTE = 4
    const val SHADER_KIND_DETAIL_CLARITY = 5
    const val SHADER_KIND_CURVE_LEVELS = 6
    const val SHADER_KIND_HSL_MIXER = 7

    fun compile(
        graph: EditGraph?,
        showBeforeOriginal: Boolean,
        dirtyTracker: EditGraphDirtyTracker<Unit>
    ): CompiledGpuGraphPlan {
        if (graph == null) {
            return CompiledGpuGraphPlan(
                activeNodes = emptyList(),
                dirtyDiff = GraphDirtyDiff(
                    isFullCacheHit = true,
                    dirtyFromIndex = -1,
                    cleanNodeIds = emptyList(),
                    dirtyNodeIds = emptyList(),
                    cumulativeFingerprints = emptyMap()
                ),
                isBeforeOriginalBypass = showBeforeOriginal
            )
        }

        val diff = dirtyTracker.evaluateDiff(graph)
        if (showBeforeOriginal) {
            return CompiledGpuGraphPlan(
                activeNodes = emptyList(),
                dirtyDiff = diff,
                isBeforeOriginalBypass = true
            )
        }

        val compiled = ArrayList<CompiledGpuNode>(graph.nodes.size)
        for (node in graph.nodes) {
            if (!node.isEnabled || node.clampedOpacity <= 0.001f) continue
            val gpuNode = compileNode(
                node = node,
                cumulativeFp = diff.cumulativeFingerprints[node.id] ?: 0L
            ) ?: continue
            compiled.add(gpuNode)
        }

        return CompiledGpuGraphPlan(
            activeNodes = compiled,
            dirtyDiff = diff,
            isBeforeOriginalBypass = false
        )
    }

    private fun compileMask(node: EditNode): MaskGpuPayload {
        val ref = node.maskRef ?: return MaskGpuPayload()
        val preset = StudioMaskPreset.fromMaskReference(ref)
        if (preset == StudioMaskPreset.NONE) return MaskGpuPayload()
        return MaskGpuPayload(
            maskType = preset.shaderMaskType,
            inverted = if (ref.inverted) 1f else 0f,
            feather = ref.featherPx.coerceIn(0.05f, 1f)
        )
    }

    private fun compileNode(node: EditNode, cumulativeFp: Long): CompiledGpuNode? {
        val mask = compileMask(node)
        return when (node.kind) {
            EditNodeKind.EXPOSURE_TONE -> {
                val ev = node.floatParam(EditGraph.PARAM_EXPOSURE_EV, 0f).coerceIn(-4f, 4f)
                val contrast = node.floatParam(EditGraph.PARAM_CONTRAST, 0f).coerceIn(-1f, 1f)
                val highlights = node.floatParam(EditGraph.PARAM_HIGHLIGHTS, 0f).coerceIn(-1f, 1f)
                val shadows = node.floatParam(EditGraph.PARAM_SHADOWS, 0f).coerceIn(-1f, 1f)
                val whites = node.floatParam(EditGraph.PARAM_WHITES, 0f).coerceIn(-1f, 1f)
                val blacks = node.floatParam(EditGraph.PARAM_BLACKS, 0f).coerceIn(-1f, 1f)
                if (isAllZero(ev, contrast, highlights, shadows, whites, blacks) && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_EXPOSURE_TONE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = ev,
                    p1 = contrast,
                    p2 = highlights,
                    p3 = shadows,
                    p4 = whites,
                    p5 = blacks,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.CURVE -> {
                val master = ToneCurveEngine.decodePoints(node.floatListParam(EditGraph.PARAM_CURVE_MASTER))
                val red = ToneCurveEngine.decodePoints(node.floatListParam(EditGraph.PARAM_CURVE_RED))
                val green = ToneCurveEngine.decodePoints(node.floatListParam(EditGraph.PARAM_CURVE_GREEN))
                val blue = ToneCurveEngine.decodePoints(node.floatListParam(EditGraph.PARAM_CURVE_BLUE))
                val levels = LevelsParams(
                    inputBlack = node.floatParam(EditGraph.PARAM_LEVELS_IN_BLACK, 0f),
                    inputWhite = node.floatParam(EditGraph.PARAM_LEVELS_IN_WHITE, 1f),
                    midtoneGamma = node.floatParam(EditGraph.PARAM_LEVELS_GAMMA, 1f),
                    outputBlack = node.floatParam(EditGraph.PARAM_LEVELS_OUT_BLACK, 0f),
                    outputWhite = node.floatParam(EditGraph.PARAM_LEVELS_OUT_WHITE, 1f)
                ).sanitized()

                val isIdentity = levels.isIdentity() &&
                    ToneCurveEngine.isIdentityCurve(master) &&
                    ToneCurveEngine.isIdentityCurve(red) &&
                    ToneCurveEngine.isIdentityCurve(green) &&
                    ToneCurveEngine.isIdentityCurve(blue)
                if (isIdentity && node.blendMode.shaderId == 0) {
                    return null
                }

                val lut = ToneCurveEngine.bakeCombinedLut256(
                    masterPoints = master,
                    redPoints = red,
                    greenPoints = green,
                    bluePoints = blue,
                    levels = levels
                )
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_CURVE_LEVELS,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = 0f,
                    p1 = 0f,
                    p2 = 0f,
                    p3 = 0f,
                    curveLut = CurveLutPayload(
                        fingerprint = EditGraphDirtyTracker.computeNodeFingerprint(node),
                        rgba256 = lut
                    ),
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.WHITE_BALANCE -> {
                val temp = node.floatParam(EditGraph.PARAM_TEMPERATURE, 0f).coerceIn(-1f, 1f)
                val tint = node.floatParam(EditGraph.PARAM_TINT, 0f).coerceIn(-1f, 1f)
                if (isAllZero(temp, tint) && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_WHITE_BALANCE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = temp,
                    p1 = tint,
                    p2 = 0f,
                    p3 = 0f,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.COLOR_GRADE_LUT -> {
                val vibrance = node.floatParam(EditGraph.PARAM_VIBRANCE, 0f).coerceIn(-1f, 1f)
                val saturation = node.floatParam(EditGraph.PARAM_SATURATION, 0f).coerceIn(-1f, 1f)
                val balance = node.floatParam(EditGraph.PARAM_GRADE_BALANCE, 0f).coerceIn(-1f, 1f)

                val shSat = node.floatParam(ColorWheelZone.SHADOWS.satParamKey, 0f).coerceIn(0f, 1f)
                val shHue = node.floatParam(ColorWheelZone.SHADOWS.hueParamKey, 0f)
                val shLum = node.floatParam(ColorWheelZone.SHADOWS.lumParamKey, 0f).coerceIn(-1f, 1f)

                val midSat = node.floatParam(ColorWheelZone.MIDTONES.satParamKey, 0f).coerceIn(0f, 1f)
                val midHue = node.floatParam(ColorWheelZone.MIDTONES.hueParamKey, 0f)
                val midLum = node.floatParam(ColorWheelZone.MIDTONES.lumParamKey, 0f).coerceIn(-1f, 1f)

                val hiSat = node.floatParam(ColorWheelZone.HIGHLIGHTS.satParamKey, 0f).coerceIn(0f, 1f)
                val hiHue = node.floatParam(ColorWheelZone.HIGHLIGHTS.hueParamKey, 0f)
                val hiLum = node.floatParam(ColorWheelZone.HIGHLIGHTS.lumParamKey, 0f).coerceIn(-1f, 1f)

                if (isAllZero(vibrance, saturation, shSat, shLum, midSat, midLum, hiSat, hiLum) &&
                    node.blendMode.shaderId == 0
                ) {
                    return null
                }

                val shRgb = ColorGradingEngine.computeWheelTintRgb(shHue, shSat)
                val midRgb = ColorGradingEngine.computeWheelTintRgb(midHue, midSat)
                val hiRgb = ColorGradingEngine.computeWheelTintRgb(hiHue, hiSat)

                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_COLOR_GRADE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = vibrance,
                    p1 = saturation,
                    p2 = balance,
                    p3 = 0f,
                    colorWheels = ColorWheelGpuPayload(
                        shadowsRgba = floatArrayOf(shRgb[0], shRgb[1], shRgb[2], shLum),
                        midtonesRgba = floatArrayOf(midRgb[0], midRgb[1], midRgb[2], midLum),
                        highlightsRgba = floatArrayOf(hiRgb[0], hiRgb[1], hiRgb[2], hiLum)
                    ),
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.HSL_MIXER -> {
                val bands = ColorGradingEngine.decodeHslBands(node.floatListParam(EditGraph.PARAM_HSL_BANDS))
                if (ColorGradingEngine.isHslNeutral(bands) && node.blendMode.shaderId == 0) {
                    return null
                }
                val lut = ColorGradingEngine.bakeHslLut256(bands)
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_HSL_MIXER,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = 0f,
                    p1 = 0f,
                    p2 = 0f,
                    p3 = 0f,
                    curveLut = CurveLutPayload(
                        fingerprint = EditGraphDirtyTracker.computeNodeFingerprint(node),
                        rgba256 = lut
                    ),
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.VIGNETTE_OPTICS -> {
                val amount = node.floatParam(EditGraph.PARAM_VIGNETTE_AMOUNT, 0f).coerceIn(-1f, 1f)
                val feather = node.floatParam(EditGraph.PARAM_VIGNETTE_FEATHER, 0.65f).coerceIn(0.15f, 1f)
                if (abs(amount) < 0.001f && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_VIGNETTE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = amount,
                    p1 = feather,
                    p2 = 0f,
                    p3 = 0f,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.SHARPEN_DETAIL -> {
                val clarity = node.floatParam(EditGraph.PARAM_CLARITY, 0f).coerceIn(-1f, 1f)
                if (abs(clarity) < 0.001f && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_DETAIL_CLARITY,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = clarity,
                    p1 = 0f,
                    p2 = 0f,
                    p3 = 0f,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            else -> null
        }
    }

    private fun isAllZero(vararg values: Float): Boolean =
        values.all { abs(it) < 0.0005f }
}
