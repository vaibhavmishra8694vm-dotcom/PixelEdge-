package com.example.core.gpu

import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.GraphDirtyDiff
import com.example.core.ai.AiRestorationParams
import com.example.core.imaging.BloomGlowParams
import com.example.core.imaging.ChromaticAberrationParams
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CompiledGeometryPayload
import com.example.core.imaging.DehazeParams
import com.example.core.imaging.DetailStructureParams
import com.example.core.imaging.FilmGrainParams
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HalationParams
import com.example.core.imaging.HealStroke
import com.example.core.imaging.HealingEngine
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.LevelsParams
import com.example.core.imaging.LensBlurParams
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MotionBlurParams
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.NoiseReductionParams
import com.example.core.imaging.SelectiveControlPointEngine
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.ToneCurveEngine
import com.example.core.imaging.VignetteOpticsParams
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
 * Per-node GPU mask parameters derived from either a first-class [NodeMaskStack]
 * or legacy [com.example.core.graph.MaskReference].
 */
data class MaskGpuPayload(
    val maskType: Int = 0,
    val inverted: Float = 0f,
    val feather: Float = 0.5f,
    val maskStack: NodeMaskStack? = null,
    val maskStackFingerprint: Long = 0L
) {
    val hasMaskStack: Boolean
        get() = maskStack != null && maskStack.hasActiveMask
}

/**
 * Uniform-array payload for up to [HealingEngine.MAX_GPU_STROKES_PER_PASS] non-destructive
 * heal/clone strokes evaluated in a single 16-bit linear GPU pass.
 */
class HealStrokeGpuPayload(
    val count: Int,
    val geomVec4: FloatArray,
    val patchVec4: FloatArray,
    val metaVec4: FloatArray
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is HealStrokeGpuPayload &&
                count == other.count &&
                geomVec4.contentEquals(other.geomVec4) &&
                patchVec4.contentEquals(other.patchVec4) &&
                metaVec4.contentEquals(other.metaVec4)
            )

    override fun hashCode(): Int {
        var r = count
        r = 31 * r + geomVec4.contentHashCode()
        r = 31 * r + patchVec4.contentHashCode()
        r = 31 * r + metaVec4.contentHashCode()
        return r
    }
}

/**
 * Uniform-array payload for up to [SelectiveControlPointEngine.MAX_POINTS] U-Point pins
 * evaluated in a single 16-bit linear GPU pass.
 */
class SelectivePointsGpuPayload(
    val count: Int,
    val geomVec4: FloatArray,
    val sampleVec4: FloatArray,
    val adjVec4: FloatArray
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is SelectivePointsGpuPayload &&
                count == other.count &&
                geomVec4.contentEquals(other.geomVec4) &&
                sampleVec4.contentEquals(other.sampleVec4) &&
                adjVec4.contentEquals(other.adjVec4)
            )

    override fun hashCode(): Int {
        var r = count
        r = 31 * r + geomVec4.contentHashCode()
        r = 31 * r + sampleVec4.contentHashCode()
        r = 31 * r + adjVec4.contentHashCode()
        return r
    }
}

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
    val p6: Float = 0f,
    val p7: Float = 0f,
    val curveLut: CurveLutPayload? = null,
    val colorWheels: ColorWheelGpuPayload? = null,
    val geometry: CompiledGeometryPayload? = null,
    val healPayload: HealStrokeGpuPayload? = null,
    val selectivePayload: SelectivePointsGpuPayload? = null,
    val mask: MaskGpuPayload = MaskGpuPayload(),
    val cumulativeFingerprint: Long,
    val layerId: String? = null,
    val layerMask: MaskGpuPayload? = null,
    val overlayAssetId: String? = null,
    val portraitParams: com.example.core.imaging.PortraitRetouchParams? = null,
    val brushParams: com.example.core.imaging.BrushAdjustParams? = null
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
    const val SHADER_KIND_FILM_GRAIN = 8
    const val SHADER_KIND_GEOMETRY_TRANSFORM = 9
    const val SHADER_KIND_NOISE_REDUCTION = 10
    const val SHADER_KIND_DEHAZE = 11
    const val SHADER_KIND_BLOOM_GLOW = 12
    const val SHADER_KIND_HALATION = 13
    const val SHADER_KIND_CHROMATIC_ABERRATION = 14
    const val SHADER_KIND_HEAL_RETOUCH = 15
    const val SHADER_KIND_SELECTIVE_POINTS = 16
    const val SHADER_KIND_AI_RESTORE = 17
    const val SHADER_KIND_LENS_BLUR = 18
    const val SHADER_KIND_MOTION_BLUR = 19
    const val SHADER_KIND_COLOUR = 20
    const val SHADER_KIND_DRAMA = 21
    const val SHADER_KIND_VINTAGE = 22
    const val SHADER_KIND_RETRO_LUX = 23
    const val SHADER_KIND_GRUNGE = 24
    const val SHADER_KIND_NOIR = 25
    const val SHADER_KIND_GLAMOUR_GLOW = 26
    const val SHADER_KIND_BLACK_WHITE = 27
    const val SHADER_KIND_TONAL_CONTRAST = 28
    const val SHADER_KIND_BRUSH_ADJUST = 29
    const val SHADER_KIND_HDR_SCAPE = 30
    const val SHADER_KIND_DOUBLE_EXPOSURE = 31
    const val SHADER_KIND_PORTRAIT_RETOUCH = 32

    fun compile(
        graph: EditGraph?,
        showBeforeOriginal: Boolean,
        dirtyTracker: EditGraphDirtyTracker<Unit>,
        sourceWidth: Int = 2048,
        sourceHeight: Int = 2048,
        applyCropWindow: Boolean = true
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

        val orderedNodes = graph.orderedNodesForExecution()
        val layersById = graph.layers.associateBy { it.id }
        val compiledLayerMasks = HashMap<String, MaskGpuPayload?>(graph.layers.size)
        val compiled = ArrayList<CompiledGpuNode>(orderedNodes.size)
        var runningW = sourceWidth.coerceAtLeast(1)
        var runningH = sourceHeight.coerceAtLeast(1)
        for (node in orderedNodes) {
            if (!node.isEnabled || node.clampedOpacity <= 0.001f) continue
            val effectiveLayerId = if (EditLayer.isGlobalOnly(node.kind)) null else node.layerId
            val layer = effectiveLayerId?.let { layersById[it] }
            if (layer != null && (!layer.isVisible || layer.clampedOpacity <= 0.001f)) {
                continue
            }
            val layerOpacity = layer?.clampedOpacity ?: 1f
            val effectiveOpacity = (node.clampedOpacity * layerOpacity).coerceIn(0f, 1f)
            if (effectiveOpacity <= 0.001f) continue
            val layerMaskPayload = if (layer != null) {
                compiledLayerMasks.getOrPut(layer.id) { compileLayerMask(layer) }
            } else {
                null
            }

            val cumulativeFp = diff.cumulativeFingerprints[node.id] ?: 0L
            if (node.kind == EditNodeKind.HEAL_RETOUCH) {
                compiled.addAll(compileHealPasses(node, cumulativeFp))
                continue
            }
            val gpuNode = compileNode(
                node = node,
                cumulativeFp = cumulativeFp,
                inputWidth = runningW,
                inputHeight = runningH,
                applyCropWindow = applyCropWindow
            ) ?: continue
            gpuNode.geometry?.let { geom ->
                runningW = geom.outputWidth
                runningH = geom.outputHeight
            }
            compiled.add(
                if (layer != null) {
                    gpuNode.copy(
                        opacity = effectiveOpacity,
                        layerId = layer.id,
                        layerMask = layerMaskPayload
                    )
                } else {
                    gpuNode
                }
            )
        }

        return CompiledGpuGraphPlan(
            activeNodes = compiled,
            dirtyDiff = diff,
            isBeforeOriginalBypass = false
        )
    }

    private fun compileLayerMask(layer: EditLayer): MaskGpuPayload? {
        val stack = layer.effectiveMaskStack() ?: return null
        return MaskGpuPayload(
            maskType = 0,
            inverted = if (stack.inverted) 1f else 0f,
            feather = 0.5f,
            maskStack = stack,
            maskStackFingerprint = MaskEngine.computeMaskStackFingerprint(stack)
        )
    }

    private fun compileHealPasses(
        node: EditNode,
        cumulativeFp: Long
    ): List<CompiledGpuNode> {
        val params = HealingNodeParams.fromNode(node)
        if (params.isNeutral() && node.blendMode.shaderId == 0) return emptyList()
        val mask = compileMask(node)
        val chunks = params.strokes.chunked(HealingEngine.MAX_GPU_STROKES_PER_PASS)
        return chunks.mapIndexed { chunkIndex, chunk ->
            val payload = packHealChunk(chunk)
            val passFp = if (chunkIndex == 0) cumulativeFp else (cumulativeFp xor (chunkIndex.toLong() * -7046029254386353131L))
            CompiledGpuNode(
                nodeId = node.id,
                shaderKindId = SHADER_KIND_HEAL_RETOUCH,
                opacity = node.clampedOpacity,
                blendModeId = node.blendMode.shaderId,
                p0 = chunk.size.toFloat(),
                p1 = 0f,
                p2 = 0f,
                p3 = 0f,
                healPayload = payload,
                mask = mask,
                cumulativeFingerprint = passFp
            )
        }
    }

    private fun packHealChunk(strokes: List<HealStroke>): HealStrokeGpuPayload {
        val count = strokes.size.coerceAtMost(HealingEngine.MAX_GPU_STROKES_PER_PASS)
        val geom = FloatArray(count * 4)
        val patch = FloatArray(count * 4)
        val meta = FloatArray(count * 4)
        for (i in 0 until count) {
            val s = strokes[i].sanitized()
            val o = i * 4
            geom[o] = s.targetX
            geom[o + 1] = s.targetY
            geom[o + 2] = s.endX
            geom[o + 3] = s.endY
            patch[o] = s.sourceOffsetX
            patch[o + 1] = s.sourceOffsetY
            patch[o + 2] = s.radius
            patch[o + 3] = s.feather
            meta[o] = s.opacity
            meta[o + 1] = s.mode.shaderId.toFloat()
            meta[o + 2] = 0f
            meta[o + 3] = 0f
        }
        return HealStrokeGpuPayload(count = count, geomVec4 = geom, patchVec4 = patch, metaVec4 = meta)
    }

    private fun compileMask(node: EditNode): MaskGpuPayload {
        val stack = node.maskStack?.sanitized()
        if (stack != null && stack.hasActiveMask) {
            return MaskGpuPayload(
                maskType = 0,
                inverted = if (stack.inverted) 1f else 0f,
                feather = 0.5f,
                maskStack = stack,
                maskStackFingerprint = MaskEngine.computeMaskStackFingerprint(stack)
            )
        }
        val ref = node.maskRef ?: return MaskGpuPayload()
        val preset = StudioMaskPreset.fromMaskReference(ref)
        if (preset == StudioMaskPreset.NONE) return MaskGpuPayload()
        return MaskGpuPayload(
            maskType = preset.shaderMaskType,
            inverted = if (ref.inverted) 1f else 0f,
            feather = finiteClamp(ref.featherPx, 0.05f, 1f, 0.5f)
        )
    }

    private fun compileNode(
        node: EditNode,
        cumulativeFp: Long,
        inputWidth: Int,
        inputHeight: Int,
        applyCropWindow: Boolean
    ): CompiledGpuNode? {
        val mask = compileMask(node)
        return when (node.kind) {
            EditNodeKind.EXPOSURE_TONE -> {
                val ev = finiteClamp(node.floatParam(EditGraph.PARAM_EXPOSURE_EV, 0f), -4f, 4f)
                val contrast = finiteClamp(node.floatParam(EditGraph.PARAM_CONTRAST, 0f), -1f, 1f)
                val highlights = finiteClamp(node.floatParam(EditGraph.PARAM_HIGHLIGHTS, 0f), -1f, 1f)
                val shadows = finiteClamp(node.floatParam(EditGraph.PARAM_SHADOWS, 0f), -1f, 1f)
                val whites = finiteClamp(node.floatParam(EditGraph.PARAM_WHITES, 0f), -1f, 1f)
                val blacks = finiteClamp(node.floatParam(EditGraph.PARAM_BLACKS, 0f), -1f, 1f)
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
                val temp = finiteClamp(node.floatParam(EditGraph.PARAM_TEMPERATURE, 0f), -1f, 1f)
                val tint = finiteClamp(node.floatParam(EditGraph.PARAM_TINT, 0f), -1f, 1f)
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
                val vibrance = finiteClamp(node.floatParam(EditGraph.PARAM_VIBRANCE, 0f), -1f, 1f)
                val saturation = finiteClamp(node.floatParam(EditGraph.PARAM_SATURATION, 0f), -1f, 1f)
                val balance = finiteClamp(node.floatParam(EditGraph.PARAM_GRADE_BALANCE, 0f), -1f, 1f)

                val shSat = finiteClamp(node.floatParam(ColorWheelZone.SHADOWS.satParamKey, 0f), 0f, 1f)
                val shHue = finiteOrZero(node.floatParam(ColorWheelZone.SHADOWS.hueParamKey, 0f))
                val shLum = finiteClamp(node.floatParam(ColorWheelZone.SHADOWS.lumParamKey, 0f), -1f, 1f)

                val midSat = finiteClamp(node.floatParam(ColorWheelZone.MIDTONES.satParamKey, 0f), 0f, 1f)
                val midHue = finiteOrZero(node.floatParam(ColorWheelZone.MIDTONES.hueParamKey, 0f))
                val midLum = finiteClamp(node.floatParam(ColorWheelZone.MIDTONES.lumParamKey, 0f), -1f, 1f)

                val hiSat = finiteClamp(node.floatParam(ColorWheelZone.HIGHLIGHTS.satParamKey, 0f), 0f, 1f)
                val hiHue = finiteOrZero(node.floatParam(ColorWheelZone.HIGHLIGHTS.hueParamKey, 0f))
                val hiLum = finiteClamp(node.floatParam(ColorWheelZone.HIGHLIGHTS.lumParamKey, 0f), -1f, 1f)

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
                val v = VignetteOpticsParams.fromNode(node)
                if (v.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_VIGNETTE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = v.amount,
                    p1 = v.midpoint,
                    p2 = v.roundness,
                    p3 = v.feather,
                    p4 = v.highlightProtection,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.SHARPEN_DETAIL -> {
                val d = DetailStructureParams.fromNode(node)
                if (d.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_DETAIL_CLARITY,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = d.clarity,
                    p1 = d.structure,
                    p2 = d.sharpenAmount,
                    p3 = d.sharpenRadius,
                    p4 = d.haloControl,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.FILM_GRAIN -> {
                val g = FilmGrainParams.fromNode(node)
                if (g.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_FILM_GRAIN,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = g.amount,
                    p1 = g.size,
                    p2 = g.roughness,
                    p3 = g.shadowWeight,
                    p4 = g.midtoneWeight,
                    p5 = g.highlightWeight,
                    p6 = g.seed.toFloat(),
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.CROP_TRANSFORM -> {
                val g = GeometryTransformParams.fromNode(node)
                if (g.isNeutral(ignoreCropWindow = !applyCropWindow)) {
                    return null
                }
                val payload = GeometryTransformEngine.compileForGpu(
                    params = g,
                    inputWidth = inputWidth,
                    inputHeight = inputHeight,
                    applyCropWindow = applyCropWindow
                )
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_GEOMETRY_TRANSFORM,
                    opacity = 1f,
                    blendModeId = 0,
                    p0 = payload.cropLeft,
                    p1 = payload.cropTop,
                    p2 = payload.cropWidth,
                    p3 = payload.cropHeight,
                    p4 = payload.lensK1,
                    p5 = payload.sourceAspect,
                    p6 = payload.autoInscribeScale,
                    geometry = payload,
                    mask = MaskGpuPayload(),
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.NOISE_REDUCTION -> {
                val n = NoiseReductionParams.fromNode(node)
                if (n.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_NOISE_REDUCTION,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = n.luminanceAmount,
                    p1 = n.detailPreservation,
                    p2 = n.chromaAmount,
                    p3 = n.chromaEdgeProtect,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.DEHAZE -> {
                val d = DehazeParams.fromNode(node)
                if (d.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_DEHAZE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = d.strength,
                    p1 = d.depthProtect,
                    p2 = d.highlightRollOff,
                    p3 = 0f,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.BLOOM_GLOW -> {
                val b = BloomGlowParams.fromNode(node)
                if (b.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_BLOOM_GLOW,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = b.intensity,
                    p1 = b.threshold,
                    p2 = b.radius,
                    p3 = b.warmth,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.HALATION -> {
                val h = HalationParams.fromNode(node)
                if (h.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_HALATION,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = h.intensity,
                    p1 = h.threshold,
                    p2 = h.spread,
                    p3 = h.warmth,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.CHROMATIC_ABERRATION -> {
                val ca = ChromaticAberrationParams.fromNode(node)
                if (ca.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_CHROMATIC_ABERRATION,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = ca.redCyanShift,
                    p1 = ca.blueYellowShift,
                    p2 = ca.defringeAmount,
                    p3 = 0f,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.SELECTIVE_POINTS -> {
                val sel = SelectivePointsNodeParams.fromNode(node)
                val activePts = sel.points.filter { !it.isNeutral() }.take(SelectiveControlPointEngine.MAX_POINTS)
                if (activePts.isEmpty() && node.blendMode.shaderId == 0) {
                    return null
                }
                val count = activePts.size
                val geom = FloatArray(count * 4)
                val smp = FloatArray(count * 4)
                val adj = FloatArray(count * 4)
                for (i in 0 until count) {
                    val pt = activePts[i].sanitized()
                    val o = i * 4
                    geom[o] = pt.centerX
                    geom[o + 1] = pt.centerY
                    geom[o + 2] = pt.radius
                    geom[o + 3] = pt.affinityStrength
                    smp[o] = pt.sampleR
                    smp[o + 1] = pt.sampleG
                    smp[o + 2] = pt.sampleB
                    smp[o + 3] = pt.warmth
                    adj[o] = pt.brightness
                    adj[o + 1] = pt.contrast
                    adj[o + 2] = pt.saturation
                    adj[o + 3] = pt.structure
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_SELECTIVE_POINTS,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = count.toFloat(),
                    p1 = 0f,
                    p2 = 0f,
                    p3 = 0f,
                    selectivePayload = SelectivePointsGpuPayload(
                        count = count,
                        geomVec4 = geom,
                        sampleVec4 = smp,
                        adjVec4 = adj
                    ),
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.AI_RESTORE -> {
                val ai = AiRestorationParams.fromNode(node)
                if (ai.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_AI_RESTORE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = finiteClamp(ai.effectiveDeblurGain(), 0f, 1f),
                    p1 = finiteClamp(ai.effectiveDenoiseGain(), 0f, 1f),
                    p2 = finiteClamp(ai.detailPreserve, 0f, 1f),
                    p3 = ai.mode.shaderModeId.toFloat(),
                    p4 = finiteClamp(ai.effectiveBlend(), 0f, 1f),
                    p5 = ai.effectiveScaleFactor().toFloat(),
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.LENS_BLUR -> {
                val lb = LensBlurParams.fromNode(node)
                if (lb.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                val packedBokeh = lb.bokehBrightness + if (lb.shape == com.example.core.imaging.BokehApertureShape.HEXAGON) 10f else 0f
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_LENS_BLUR,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = lb.amount,
                    p1 = lb.mode.shaderId.toFloat(),
                    p2 = lb.centerX,
                    p3 = lb.centerY,
                    p4 = lb.radius,
                    p5 = lb.transition,
                    p6 = lb.angleDeg,
                    p7 = packedBokeh,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.MOTION_BLUR -> {
                val mb = MotionBlurParams.fromNode(node)
                if (mb.isNeutral() && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_MOTION_BLUR,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = mb.strength,
                    p1 = mb.mode.shaderId.toFloat(),
                    p2 = mb.distancePct,
                    p3 = mb.angleDeg,
                    p4 = mb.centerX,
                    p5 = mb.centerY,
                    p6 = if (mb.keepSubject) 1f else 0f,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.COLOUR -> {
                val sat = finiteClamp(node.floatParam(EditGraph.PARAM_SATURATION, 0f), -1f, 1f)
                val vib = finiteClamp(node.floatParam(EditGraph.PARAM_VIBRANCE, 0f), -1f, 1f)
                val warmth = finiteClamp(node.floatParam(EditGraph.PARAM_COLOUR_WARMTH, 0f), -1f, 1f)
                if (isAllZero(sat, vib, warmth) && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_COLOUR,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = sat,
                    p1 = vib,
                    p2 = warmth,
                    p3 = 0f,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.DRAMA,
            EditNodeKind.VINTAGE,
            EditNodeKind.RETRO_LUX,
            EditNodeKind.GRUNGE,
            EditNodeKind.NOIR,
            EditNodeKind.GLAMOUR_GLOW,
            EditNodeKind.BLACK_WHITE -> compileStyleToolNode(node, mask, cumulativeFp)
            EditNodeKind.TONAL_CONTRAST -> {
                val tc = com.example.core.imaging.TonalContrastParams.fromNode(node)
                if (tc.isNeutral() && node.blendMode.shaderId == 0) return null
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_TONAL_CONTRAST,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = tc.highTones,
                    p1 = tc.midTones,
                    p2 = tc.lowTones,
                    p3 = tc.protectShadows,
                    p4 = tc.protectHighlights,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.BRUSH_ADJUST -> {
                val bp = com.example.core.imaging.BrushAdjustParams.fromNode(node)
                if (bp.isNeutral() && node.blendMode.shaderId == 0) return null
                val mapKey = "brush:${computeBrushStrokeMapFingerprint(bp.strokes)}"
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_BRUSH_ADJUST,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = bp.strengthStep / 10f,
                    p1 = bp.radius,
                    p2 = bp.softness,
                    p3 = bp.flow,
                    p4 = if (bp.inverted) 1f else 0f,
                    p5 = bp.activeMode.ordinal.toFloat(),
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp,
                    overlayAssetId = mapKey,
                    brushParams = bp
                )
            }
            EditNodeKind.HDR_SCAPE -> {
                val hp = com.example.core.imaging.HdrScapeParams.fromNode(node)
                if (hp.isNeutral() && node.blendMode.shaderId == 0) return null
                val st = com.example.core.imaging.HdrScapeCatalog.styleById(hp.styleId)
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_HDR_SCAPE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = hp.strength,
                    p1 = hp.brightness,
                    p2 = hp.saturation,
                    p3 = st.compress,
                    p4 = st.shadowLift,
                    p5 = st.highlightPull,
                    p6 = st.saturation,
                    p7 = st.brightness,
                    colorWheels = ColorWheelGpuPayload(
                        shadowsRgba = floatArrayOf(st.fineDetail, st.midDetail, st.edgeProtect, st.skinProtect),
                        midtonesRgba = floatArrayOf(0f, 0f, 0f, 0f),
                        highlightsRgba = floatArrayOf(0f, 0f, 0f, 0f)
                    ),
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.DOUBLE_EXPOSURE -> {
                val dp = com.example.core.imaging.DoubleExposureParams.fromNode(node)
                if (!dp.hasAsset) return null
                val rotRad = (dp.rotationDeg * Math.PI / 180.0).toFloat()
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_DOUBLE_EXPOSURE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = dp.centerX,
                    p1 = dp.centerY,
                    p2 = dp.scale,
                    p3 = rotRad,
                    p4 = if (dp.flipHorizontal) 1f else 0f,
                    p5 = if (dp.fitMode == com.example.core.imaging.DoubleExposureFitMode.FIT) 1f else 0f,
                    p6 = dp.overlayAspect,
                    p7 = 0f,
                    colorWheels = ColorWheelGpuPayload(
                        shadowsRgba = floatArrayOf(dp.brightness, dp.contrast, dp.saturation, 0f),
                        midtonesRgba = floatArrayOf(0f, 0f, 0f, 0f),
                        highlightsRgba = floatArrayOf(0f, 0f, 0f, 0f)
                    ),
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp,
                    overlayAssetId = dp.assetId
                )
            }
            EditNodeKind.PORTRAIT_RETOUCH -> {
                val pp = com.example.core.imaging.PortraitRetouchParams.fromNode(node)
                if (pp.isNeutral()) return null
                val fpKey = com.example.core.imaging.PortraitRetouchParams.maskKey(pp.maskGeometryFingerprint())
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_PORTRAIT_RETOUCH,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = pp.skinSmoothing,
                    p1 = pp.textureKeep,
                    p2 = pp.faceLight,
                    p3 = pp.skinTone,
                    p4 = pp.eyeClarity,
                    p5 = pp.eyeBrighten,
                    p6 = pp.teethWhitening,
                    p7 = 0f,
                    mask = mask,
                    cumulativeFingerprint = cumulativeFp,
                    overlayAssetId = fpKey,
                    portraitParams = pp
                )
            }
            else -> null
        }
    }

    private fun compileStyleToolNode(
        node: EditNode,
        mask: MaskGpuPayload,
        cumulativeFp: Long
    ): CompiledGpuNode? {
        if (com.example.core.imaging.StyleToolEngine.isNeutral(node) && node.blendMode.shaderId == 0) {
            return null
        }
        val styleId = com.example.core.imaging.StyleToolEngine.styleIdFromNode(node)
        val preset = com.example.core.imaging.StyleToolCatalog.presetById(node.kind, styleId)
        val strength = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_STRENGTH, 0f), 0f, 1f)
        val bri = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_BRIGHTNESS, 0f), -1f, 1f)
        val con = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_CONTRAST, 0f), -1f, 1f)
        val sat = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_SATURATION, 0f), -1f, 1f)
        val blur = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_BLUR, 0f), 0f, 1f)
        val vig = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_VIGNETTE, 0f), 0f, 1f)
        val scratches = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_SCRATCHES, 0f), 0f, 1f)
        val leaks = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_LIGHT_LEAKS, 0f), 0f, 1f)
        val texture = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_TEXTURE, 0f), 0f, 1f)
        val fade = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_FADE, 0f), 0f, 1f)
        val grain = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_GRAIN, 0f), 0f, 1f)
        val glow = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_GLOW, 0f), 0f, 1f)
        val warmth = finiteClamp(node.floatParam(EditGraph.PARAM_STYLE_WARMTH, 0f), -1f, 1f)
        val seed = (node.intParam(EditGraph.PARAM_STYLE_SEED, com.example.core.imaging.StyleToolEngine.DEFAULT_SEED)).toFloat()

        return when (node.kind) {
            EditNodeKind.DRAMA -> CompiledGpuNode(
                nodeId = node.id,
                shaderKindId = SHADER_KIND_DRAMA,
                opacity = node.clampedOpacity,
                blendModeId = node.blendMode.shaderId,
                p0 = strength, p1 = sat, p2 = preset.exposure, p3 = preset.contrast,
                p4 = preset.localContrast, p5 = preset.shadowLift, p6 = preset.highlightPull, p7 = preset.saturation,
                colorWheels = ColorWheelGpuPayload(
                    shadowsRgba = floatArrayOf(preset.tintR, preset.tintG, preset.tintB, 0f),
                    midtonesRgba = floatArrayOf(0f, 0f, 0f, 0f),
                    highlightsRgba = floatArrayOf(0f, 0f, 0f, 0f)
                ),
                mask = mask,
                cumulativeFingerprint = cumulativeFp
            )
            EditNodeKind.VINTAGE -> CompiledGpuNode(
                nodeId = node.id,
                shaderKindId = SHADER_KIND_VINTAGE,
                opacity = node.clampedOpacity,
                blendModeId = node.blendMode.shaderId,
                p0 = strength, p1 = bri, p2 = sat, p3 = blur,
                p4 = vig, p5 = preset.exposure, p6 = preset.contrast, p7 = preset.saturation,
                colorWheels = ColorWheelGpuPayload(
                    shadowsRgba = floatArrayOf(preset.tintR, preset.tintG, preset.tintB, preset.fade),
                    midtonesRgba = floatArrayOf(preset.shadowTintR, preset.shadowTintG, preset.shadowTintB, 0f),
                    highlightsRgba = floatArrayOf(0f, 0f, 0f, 0f)
                ),
                mask = mask,
                cumulativeFingerprint = cumulativeFp
            )
            EditNodeKind.RETRO_LUX -> CompiledGpuNode(
                nodeId = node.id,
                shaderKindId = SHADER_KIND_RETRO_LUX,
                opacity = node.clampedOpacity,
                blendModeId = node.blendMode.shaderId,
                p0 = strength, p1 = bri, p2 = con, p3 = sat,
                p4 = scratches, p5 = leaks, p6 = seed, p7 = preset.exposure,
                colorWheels = ColorWheelGpuPayload(
                    shadowsRgba = floatArrayOf(preset.contrast, preset.saturation, preset.fade, 0f),
                    midtonesRgba = floatArrayOf(preset.tintR, preset.tintG, preset.tintB, 0f),
                    highlightsRgba = floatArrayOf(preset.leakR, preset.leakG, preset.leakB, 0f)
                ),
                mask = mask,
                cumulativeFingerprint = cumulativeFp
            )
            EditNodeKind.GRUNGE -> CompiledGpuNode(
                nodeId = node.id,
                shaderKindId = SHADER_KIND_GRUNGE,
                opacity = node.clampedOpacity,
                blendModeId = node.blendMode.shaderId,
                p0 = strength, p1 = bri, p2 = con, p3 = sat,
                p4 = texture, p5 = seed, p6 = preset.textureScale, p7 = preset.exposure,
                colorWheels = ColorWheelGpuPayload(
                    shadowsRgba = floatArrayOf(preset.contrast, preset.saturation, preset.fade, 0f),
                    midtonesRgba = floatArrayOf(preset.tintR, preset.tintG, preset.tintB, 0f),
                    highlightsRgba = floatArrayOf(0f, 0f, 0f, 0f)
                ),
                mask = mask,
                cumulativeFingerprint = cumulativeFp
            )
            EditNodeKind.NOIR -> CompiledGpuNode(
                nodeId = node.id,
                shaderKindId = SHADER_KIND_NOIR,
                opacity = node.clampedOpacity,
                blendModeId = node.blendMode.shaderId,
                p0 = strength, p1 = bri, p2 = fade, p3 = grain,
                p4 = preset.exposure, p5 = preset.contrast, p6 = preset.fade, p7 = preset.grain,
                colorWheels = ColorWheelGpuPayload(
                    shadowsRgba = floatArrayOf(preset.tintR, preset.tintG, preset.tintB, seed),
                    midtonesRgba = floatArrayOf(0f, 0f, 0f, 0f),
                    highlightsRgba = floatArrayOf(0f, 0f, 0f, 0f)
                ),
                mask = mask,
                cumulativeFingerprint = cumulativeFp
            )
            EditNodeKind.GLAMOUR_GLOW -> CompiledGpuNode(
                nodeId = node.id,
                shaderKindId = SHADER_KIND_GLAMOUR_GLOW,
                opacity = node.clampedOpacity,
                blendModeId = node.blendMode.shaderId,
                p0 = glow, p1 = sat, p2 = warmth, p3 = preset.glow,
                p4 = preset.saturation, p5 = preset.warmth, p6 = preset.contrast, p7 = 0f,
                mask = mask,
                cumulativeFingerprint = cumulativeFp
            )
            EditNodeKind.BLACK_WHITE -> CompiledGpuNode(
                nodeId = node.id,
                shaderKindId = SHADER_KIND_BLACK_WHITE,
                opacity = node.clampedOpacity,
                blendModeId = node.blendMode.shaderId,
                p0 = bri, p1 = con, p2 = grain, p3 = seed,
                p4 = preset.mixR, p5 = preset.mixG, p6 = preset.mixB, p7 = preset.exposure,
                mask = mask,
                cumulativeFingerprint = cumulativeFp
            )
            else -> null
        }
    }

    private fun finiteClamp(value: Float, min: Float, max: Float, fallback: Float = 0f): Float =
        if (value.isFinite()) value.coerceIn(min, max) else fallback

    private fun finiteOrZero(value: Float): Float =
        if (value.isFinite()) value else 0f

    private fun isAllZero(vararg values: Float): Boolean =
        values.all { it.isFinite() && abs(it) < 0.0005f }

    const val BRUSH_ADJUST_MAP_ZERO_BYTE = 127
    const val BRUSH_ADJUST_MAP_MAX_EDGE = 256

    fun encodeBrushAdjustChannel(value: Float): Byte {
        val clamped = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
        return kotlin.math.round((clamped + 1f) * BRUSH_ADJUST_MAP_ZERO_BYTE.toFloat())
            .toInt()
            .coerceIn(0, 254)
            .toByte()
    }

    fun decodeBrushAdjustChannel(rawByte: Byte): Float =
        (((rawByte.toInt() and 0xFF) / BRUSH_ADJUST_MAP_ZERO_BYTE.toFloat()) - 1f)
            .coerceIn(-1f, 1f)

    fun computeBrushStrokeMapFingerprint(
        strokes: List<com.example.core.imaging.BrushAdjustStroke>
    ): Long {
        var h = -0x340d631b7bdddcdbL // FNV-1a 64-bit offset basis
        val prime = 0x100000001b3L
        fun mixInt(v: Int) {
            h = (h xor (v.toLong() and 0xffffffffL)) * prime
        }
        fun mixFloat(v: Float) {
            val bits = if (v == 0f) 0 else v.toBits()
            mixInt(bits)
        }
        mixInt(strokes.size)
        for (raw in strokes) {
            val s = raw.sanitized()
            mixInt(s.id.hashCode())
            mixInt(s.mode.ordinal)
            mixFloat(s.strength)
            mixFloat(s.radius)
            mixFloat(s.softness)
            mixFloat(s.flow)
            mixInt(s.points.size)
            for (pt in s.points) {
                mixFloat(pt.u)
                mixFloat(pt.v)
            }
        }
        return h
    }

    fun rasterizeBrushAdjustMap(
        params: com.example.core.imaging.BrushAdjustParams,
        width: Int,
        height: Int
    ): ByteArray {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val count = w * h
        val out = ByteArray(count * 4) { BRUSH_ADJUST_MAP_ZERO_BYTE.toByte() }
        if (params.strokes.isEmpty()) return out

        val aspect = (w.toFloat() / h.toFloat()).coerceAtLeast(0.1f)
        val db = FloatArray(count)
        val exp = FloatArray(count)
        val temp = FloatArray(count)
        val sat = FloatArray(count)

        for (raw in params.strokes) {
            val s = raw.sanitized()
            if (s.points.isEmpty()) continue
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for (pt in s.points) {
                if (pt.u < minU) minU = pt.u
                if (pt.u > maxU) maxU = pt.u
                if (pt.v < minV) minV = pt.v
                if (pt.v > maxV) maxV = pt.v
            }
            val r = s.radius.coerceAtLeast(0.005f)
            val rU = if (aspect >= 1f) r / aspect else r
            val rV = if (aspect >= 1f) r else r * aspect
            val x0 = kotlin.math.floor((minU - rU) * w).toInt().coerceIn(0, w - 1)
            val x1 = kotlin.math.ceil((maxU + rU) * w).toInt().coerceIn(0, w - 1)
            val y0 = kotlin.math.floor((minV - rV) * h).toInt().coerceIn(0, h - 1)
            val y1 = kotlin.math.ceil((maxV + rV) * h).toInt().coerceIn(0, h - 1)
            val flow = s.flow
            val strength = s.strength

            for (y in y0..y1) {
                val v = (y + 0.5f) / h.toFloat()
                val rowOffset = y * w
                for (x in x0..x1) {
                    val u = (x + 0.5f) / w.toFloat()
                    val cov = com.example.core.imaging.BrushAdjustEngine.strokeCoverage(u, v, aspect, s)
                    if (cov <= 1e-5f) continue
                    val weight = cov * flow
                    val idx = rowOffset + x
                    when (s.mode) {
                        com.example.core.imaging.BrushAdjustMode.DODGE_BURN ->
                            db[idx] = (db[idx] + strength * weight).coerceIn(-1f, 1f)
                        com.example.core.imaging.BrushAdjustMode.EXPOSURE ->
                            exp[idx] = (exp[idx] + strength * weight).coerceIn(-1f, 1f)
                        com.example.core.imaging.BrushAdjustMode.TEMPERATURE ->
                            temp[idx] = (temp[idx] + strength * weight).coerceIn(-1f, 1f)
                        com.example.core.imaging.BrushAdjustMode.SATURATION ->
                            sat[idx] = (sat[idx] + strength * weight).coerceIn(-1f, 1f)
                        com.example.core.imaging.BrushAdjustMode.ERASER -> {
                            val keep = (1f - weight).coerceIn(0f, 1f)
                            db[idx] *= keep
                            exp[idx] *= keep
                            temp[idx] *= keep
                            sat[idx] *= keep
                        }
                    }
                }
            }
        }

        for (i in 0 until count) {
            val base = i * 4
            out[base] = encodeBrushAdjustChannel(db[i])
            out[base + 1] = encodeBrushAdjustChannel(exp[i])
            out[base + 2] = encodeBrushAdjustChannel(temp[i])
            out[base + 3] = encodeBrushAdjustChannel(sat[i])
        }
        return out
    }
}
