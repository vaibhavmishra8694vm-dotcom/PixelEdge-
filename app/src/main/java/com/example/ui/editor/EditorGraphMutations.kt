package com.example.ui.editor

import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.imaging.AutoToneAnalyzer
import com.example.core.imaging.AutoToneSuggestion
import com.example.core.imaging.AutoWhiteBalanceSuggestion
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HealBrushSettings
import com.example.core.imaging.HealStroke
import com.example.core.imaging.HealingEngine
import com.example.core.imaging.HslBand
import com.example.core.imaging.LevelsParams
import com.example.core.imaging.LuminanceHistogram
import com.example.core.imaging.SelectiveControlPoint
import com.example.core.imaging.SelectiveControlPointEngine
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.ToneCurveEngine
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure, immutable graph mutation helpers for pro tone, curves, levels, color grading, HSL,
 * GPU masks, Tool Hub selection, and deterministic per-node Auto balance.
 */
internal object EditorGraphMutations {

    fun applyParamValue(
        graph: EditGraph,
        node: EditNode,
        spec: AdjustableParamSpec,
        curveChannel: CurveChannel,
        value: Float,
        selectivePointIndex: Int = -1
    ): EditGraph {
        val clamped = value.coerceIn(spec.min, spec.max)
        if (spec.curvePointIndex != null) {
            val pts = ToneCurveEngine.decodePoints(node.floatListParam(curveChannel.paramKey))
            val existingX = pts.getOrNull(spec.curvePointIndex)?.x ?: spec.defaultValue
            val updated = ToneCurveEngine.movePoint(pts, spec.curvePointIndex, existingX, clamped)
            return graph.updateParameter(
                node.id,
                curveChannel.paramKey,
                NodeParamValue.FloatListValue(ToneCurveEngine.encodePoints(updated))
            )
        }
        if (spec.hslBand != null && spec.hslComponent != null) {
            val updatedList = ColorGradingEngine.updateHslBand(
                raw = node.floatListParam(EditGraph.PARAM_HSL_BANDS),
                band = spec.hslBand
            ) { adj ->
                when (spec.hslComponent) {
                    0 -> adj.copy(hue = clamped)
                    1 -> adj.copy(saturation = clamped)
                    else -> adj.copy(luminance = clamped)
                }
            }
            return graph.updateParameter(
                node.id,
                EditGraph.PARAM_HSL_BANDS,
                NodeParamValue.FloatListValue(updatedList)
            )
        }
        if (spec.selectiveField != null) {
            val current = SelectiveControlPointEngine.decodePoints(node.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS))
                .toMutableList()
            if (current.isEmpty()) {
                current.add(SelectiveControlPoint(centerX = 0.5f, centerY = 0.5f))
            }
            val targetIdx = if (selectivePointIndex in current.indices) selectivePointIndex else current.lastIndex
            val oldPin = current[targetIdx]
            current[targetIdx] = when (spec.selectiveField) {
                0 -> oldPin.copy(brightness = clamped, isEnabled = true)
                1 -> oldPin.copy(contrast = clamped, isEnabled = true)
                2 -> oldPin.copy(saturation = clamped, isEnabled = true)
                3 -> oldPin.copy(structure = clamped, isEnabled = true)
                4 -> oldPin.copy(warmth = clamped, isEnabled = true)
                5 -> oldPin.copy(radius = clamped, isEnabled = true)
                else -> oldPin.copy(affinityStrength = clamped, isEnabled = true)
            }.sanitized()
            return graph.updateParameter(
                node.id,
                EditGraph.PARAM_SELECTIVE_POINTS,
                NodeParamValue.FloatListValue(SelectiveControlPointEngine.encodePoints(current))
            )
        }
        if (spec.isOpacity) {
            return graph.setNodeOpacity(node.id, clamped)
        }
        if (spec.isIntParam) {
            return graph.updateParameter(node.id, spec.key, NodeParamValue.IntValue(clamped.roundToInt()))
        }
        // Maintain safe non-crossing separation between Levels input black & input white
        if (spec.key == EditGraph.PARAM_LEVELS_IN_BLACK) {
            val inWhite = node.floatParam(EditGraph.PARAM_LEVELS_IN_WHITE, 1f)
            val safeBlack = clamped.coerceAtMost((inWhite - LevelsParams.MIN_LEVEL_SPAN).coerceAtLeast(0f))
            return graph.updateParameter(node.id, spec.key, NodeParamValue.FloatValue(safeBlack))
        }
        if (spec.key == EditGraph.PARAM_LEVELS_IN_WHITE) {
            val inBlack = node.floatParam(EditGraph.PARAM_LEVELS_IN_BLACK, 0f)
            val safeWhite = clamped.coerceAtLeast((inBlack + LevelsParams.MIN_LEVEL_SPAN).coerceAtMost(1f))
            return graph.updateParameter(node.id, spec.key, NodeParamValue.FloatValue(safeWhite))
        }
        return graph.updateParameter(node.id, spec.key, NodeParamValue.FloatValue(clamped))
    }

    fun selectOrInsertToolNode(
        graph: EditGraph,
        kind: EditNodeKind,
        layerId: String? = null
    ): Pair<EditGraph, EditNodeId> {
        val effectiveLayerId = if (com.example.core.graph.EditLayer.isGlobalOnly(kind)) null else layerId
        val existing = graph.findNodeOnLayer(kind, effectiveLayerId)
        if (existing != null) {
            val ensured = if (existing.isEnabled) graph else graph.toggleNodeEnabled(existing.id)
            return ensured to existing.id
        }
        val baseId = "node_${kind.name.lowercase(Locale.US)}"
        val idCandidate = if (effectiveLayerId == null) baseId else "${baseId}_${effectiveLayerId}"
        val existingIds = graph.nodes.map { it.id.value }.toSet()
        var uniqueId = idCandidate
        var suffix = 2
        while (uniqueId in existingIds) {
            uniqueId = "${idCandidate}_$suffix"
            suffix++
        }
        val newId = EditNodeId(uniqueId)
        val newNode = EditGraph.defaultNodeForKind(kind, newId).copy(layerId = effectiveLayerId)
        val insertIndex = when (kind) {
            EditNodeKind.CROP_TRANSFORM -> 0
            EditNodeKind.HEAL_RETOUCH,
            EditNodeKind.AI_RESTORE,
            EditNodeKind.NOISE_REDUCTION,
            EditNodeKind.CHROMATIC_ABERRATION -> {
                val cropIdx = graph.nodes.indexOfFirst { it.kind == EditNodeKind.CROP_TRANSFORM }
                if (cropIdx >= 0) cropIdx + 1 else 0
            }
            else -> graph.nodes.size
        }
        return graph.addNode(newNode, insertAtIndex = insertIndex) to newId
    }

    fun updateGeometryParams(
        graph: EditGraph,
        nodeId: EditNodeId,
        transform: (GeometryTransformParams) -> GeometryTransformParams
    ): EditGraph = graph.updateNode(nodeId) { node ->
        val current = GeometryTransformParams.fromNode(node)
        val updated = transform(current).sanitized()
        val nextParams = node.parameters.toMutableMap().apply {
            putAll(updated.toNodeParameters())
        }
        node.copy(isEnabled = true, parameters = nextParams)
    }

    fun addHealStroke(
        graph: EditGraph,
        nodeId: EditNodeId,
        stroke: HealStroke
    ): Pair<EditGraph, Int> {
        var newIndex = -1
        val next = graph.updateNode(nodeId) { node ->
            val current = HealingEngine.decodeStrokes(node.floatListParam(EditGraph.PARAM_HEAL_STROKES))
            val updated = (current + stroke.sanitized()).takeLast(HealingEngine.MAX_STROKES)
            newIndex = updated.lastIndex
            val nextParams = node.parameters.toMutableMap().apply {
                put(
                    EditGraph.PARAM_HEAL_STROKES,
                    NodeParamValue.FloatListValue(HealingEngine.encodeStrokes(updated))
                )
            }
            node.copy(isEnabled = true, parameters = nextParams)
        }
        return next to newIndex
    }

    fun updateHealStroke(
        graph: EditGraph,
        nodeId: EditNodeId,
        strokeIndex: Int,
        transform: (HealStroke) -> HealStroke
    ): EditGraph = graph.updateNode(nodeId) { node ->
        val current = HealingEngine.decodeStrokes(node.floatListParam(EditGraph.PARAM_HEAL_STROKES))
        if (strokeIndex !in current.indices) return@updateNode node
        val mutable = current.toMutableList()
        mutable[strokeIndex] = transform(mutable[strokeIndex]).sanitized()
        val nextParams = node.parameters.toMutableMap().apply {
            put(
                EditGraph.PARAM_HEAL_STROKES,
                NodeParamValue.FloatListValue(HealingEngine.encodeStrokes(mutable))
            )
        }
        node.copy(isEnabled = true, parameters = nextParams)
    }

    fun removeHealStroke(
        graph: EditGraph,
        nodeId: EditNodeId,
        strokeIndex: Int? = null
    ): Pair<EditGraph, Int> {
        var nextSelected = -1
        val next = graph.updateNode(nodeId) { node ->
            val current = HealingEngine.decodeStrokes(node.floatListParam(EditGraph.PARAM_HEAL_STROKES))
            if (current.isEmpty()) return@updateNode node
            val targetIdx = (strokeIndex?.takeIf { it in current.indices }) ?: current.lastIndex
            val mutable = current.toMutableList()
            mutable.removeAt(targetIdx)
            nextSelected = if (mutable.isEmpty()) -1 else (targetIdx - 1).coerceIn(0, mutable.lastIndex)
            val nextParams = node.parameters.toMutableMap().apply {
                put(
                    EditGraph.PARAM_HEAL_STROKES,
                    NodeParamValue.FloatListValue(HealingEngine.encodeStrokes(mutable))
                )
            }
            node.copy(parameters = nextParams)
        }
        return next to nextSelected
    }

    fun updateHealBrushSettings(
        graph: EditGraph,
        nodeId: EditNodeId,
        transform: (HealBrushSettings) -> HealBrushSettings
    ): EditGraph = graph.updateNode(nodeId) { node ->
        val updated = transform(HealBrushSettings.fromNode(node)).sanitized()
        val nextParams = node.parameters.toMutableMap().apply {
            put(EditGraph.PARAM_HEAL_BRUSH_RADIUS, NodeParamValue.FloatValue(updated.radius))
            put(EditGraph.PARAM_HEAL_BRUSH_FEATHER, NodeParamValue.FloatValue(updated.feather))
            put(EditGraph.PARAM_HEAL_BRUSH_OPACITY, NodeParamValue.FloatValue(updated.opacity))
            put(EditGraph.PARAM_HEAL_MODE, NodeParamValue.StringValue(updated.mode.name))
        }
        node.copy(isEnabled = true, parameters = nextParams)
    }

    fun addSelectivePoint(
        graph: EditGraph,
        nodeId: EditNodeId,
        point: SelectiveControlPoint
    ): Pair<EditGraph, Int> {
        var newIdx = -1
        val next = graph.updateNode(nodeId) { node ->
            val current = SelectiveControlPointEngine.decodePoints(node.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS))
            if (current.size >= SelectiveControlPointEngine.MAX_POINTS) {
                newIdx = current.lastIndex
                return@updateNode node
            }
            val updated = current + point.sanitized()
            newIdx = updated.lastIndex
            val p = node.parameters.toMutableMap().apply {
                put(
                    EditGraph.PARAM_SELECTIVE_POINTS,
                    NodeParamValue.FloatListValue(SelectiveControlPointEngine.encodePoints(updated))
                )
            }
            node.copy(isEnabled = true, parameters = p)
        }
        return next to newIdx
    }

    fun updateSelectivePoint(
        graph: EditGraph,
        nodeId: EditNodeId,
        pointIndex: Int,
        transform: (SelectiveControlPoint) -> SelectiveControlPoint
    ): EditGraph = graph.updateNode(nodeId) { node ->
        val current = SelectiveControlPointEngine.decodePoints(node.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS))
        if (pointIndex !in current.indices) return@updateNode node
        val mutable = current.toMutableList()
        mutable[pointIndex] = transform(mutable[pointIndex]).sanitized()
        val p = node.parameters.toMutableMap().apply {
            put(
                EditGraph.PARAM_SELECTIVE_POINTS,
                NodeParamValue.FloatListValue(SelectiveControlPointEngine.encodePoints(mutable))
            )
        }
        node.copy(isEnabled = true, parameters = p)
    }

    fun duplicateSelectivePoint(
        graph: EditGraph,
        nodeId: EditNodeId,
        pointIndex: Int
    ): Pair<EditGraph, Int> {
        var dupIdx = pointIndex
        val next = graph.updateNode(nodeId) { node ->
            val current = SelectiveControlPointEngine.decodePoints(node.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS))
            if (pointIndex !in current.indices || current.size >= SelectiveControlPointEngine.MAX_POINTS) {
                return@updateNode node
            }
            val src = current[pointIndex]
            val copy = src.copy(
                centerX = (src.centerX + 0.05f).coerceIn(0.04f, 0.96f),
                centerY = (src.centerY + 0.05f).coerceIn(0.04f, 0.96f)
            ).sanitized()
            val mutable = current.toMutableList()
            mutable.add(pointIndex + 1, copy)
            dupIdx = pointIndex + 1
            val p = node.parameters.toMutableMap().apply {
                put(
                    EditGraph.PARAM_SELECTIVE_POINTS,
                    NodeParamValue.FloatListValue(SelectiveControlPointEngine.encodePoints(mutable))
                )
            }
            node.copy(isEnabled = true, parameters = p)
        }
        return next to dupIdx
    }

    fun removeSelectivePoint(
        graph: EditGraph,
        nodeId: EditNodeId,
        pointIndex: Int? = null
    ): Pair<EditGraph, Int> {
        var nextSelected = -1
        val next = graph.updateNode(nodeId) { node ->
            val current = SelectiveControlPointEngine.decodePoints(node.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS))
            if (current.isEmpty()) return@updateNode node
            val targetIdx = pointIndex?.takeIf { it in current.indices } ?: current.lastIndex
            val mutable = current.toMutableList()
            mutable.removeAt(targetIdx)
            nextSelected = if (mutable.isEmpty()) -1 else (targetIdx - 1).coerceIn(0, mutable.lastIndex)
            val p = node.parameters.toMutableMap().apply {
                put(
                    EditGraph.PARAM_SELECTIVE_POINTS,
                    NodeParamValue.FloatListValue(SelectiveControlPointEngine.encodePoints(mutable))
                )
            }
            node.copy(parameters = p)
        }
        return next to nextSelected
    }

    fun toggleSelectivePointEnabled(
        graph: EditGraph,
        nodeId: EditNodeId,
        pointIndex: Int
    ): EditGraph = updateSelectivePoint(graph, nodeId, pointIndex) { pt ->
        pt.copy(isEnabled = !pt.isEnabled)
    }

    fun setNodeMask(
        graph: EditGraph,
        nodeId: EditNodeId,
        preset: StudioMaskPreset,
        inverted: Boolean,
        feather: Float
    ): EditGraph {
        val safeFeather = feather.coerceIn(0.15f, 1f)
        val maskRef = preset.toMaskReference(inverted = inverted, featherPx = safeFeather)
        return graph.updateNode(nodeId) { node ->
            node.copy(maskRef = maskRef)
        }
    }

    fun upsertCurvePoint(
        graph: EditGraph,
        node: EditNode,
        channel: CurveChannel,
        x: Float,
        y: Float
    ): Pair<EditGraph, Int> {
        val current = ToneCurveEngine.decodePoints(node.floatListParam(channel.paramKey))
        val (updated, activeIdx) = ToneCurveEngine.upsertPoint(current, x, y)
        val nextGraph = graph.updateParameter(
            node.id,
            channel.paramKey,
            NodeParamValue.FloatListValue(ToneCurveEngine.encodePoints(updated))
        )
        return nextGraph to activeIdx
    }

    fun removeCurvePoint(
        graph: EditGraph,
        node: EditNode,
        channel: CurveChannel,
        index: Int
    ): EditGraph {
        val current = ToneCurveEngine.decodePoints(node.floatListParam(channel.paramKey))
        val updated = ToneCurveEngine.removeInteriorPoint(current, index)
        return graph.updateParameter(
            node.id,
            channel.paramKey,
            NodeParamValue.FloatListValue(ToneCurveEngine.encodePoints(updated))
        )
    }

    fun resetCurveChannel(
        graph: EditGraph,
        nodeId: EditNodeId,
        channel: CurveChannel
    ): EditGraph {
        val defaults = ToneCurveEngine.encodePoints(ToneCurveEngine.defaultFivePointCurve())
        return graph.updateParameter(nodeId, channel.paramKey, NodeParamValue.FloatListValue(defaults))
    }

    fun applyAutoTone(
        graph: EditGraph,
        suggestion: AutoToneSuggestion
    ): Pair<EditGraph, EditNodeId?> {
        val targetNode = graph.nodes.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE }
            ?: return graph to null
        val updated = graph.updateNode(targetNode.id) { node ->
            val nextParams = node.parameters.toMutableMap().apply {
                put(EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(suggestion.exposureEv))
                put(EditGraph.PARAM_CONTRAST, NodeParamValue.FloatValue(suggestion.contrast))
                put(EditGraph.PARAM_HIGHLIGHTS, NodeParamValue.FloatValue(suggestion.highlights))
                put(EditGraph.PARAM_SHADOWS, NodeParamValue.FloatValue(suggestion.shadows))
                put(EditGraph.PARAM_WHITES, NodeParamValue.FloatValue(suggestion.whites))
                put(EditGraph.PARAM_BLACKS, NodeParamValue.FloatValue(suggestion.blacks))
            }
            node.copy(isEnabled = true, parameters = nextParams)
        }
        return updated to targetNode.id
    }

    /**
     * Deterministic, non-destructive on-device Auto adjustment tailored to the active [EditNode].
     */
    fun applyAutoForNode(
        graph: EditGraph,
        node: EditNode,
        histogram: LuminanceHistogram?,
        wbSuggestion: AutoWhiteBalanceSuggestion?,
        autoStraightenDeg: Float = 0f,
        autoHealSpots: List<HealStroke> = emptyList(),
        defaultSelectiveCenterRgb: Triple<Float, Float, Float> = Triple(0.18f, 0.18f, 0.18f)
    ): Pair<EditGraph, String> = when (node.kind) {
        EditNodeKind.EXPOSURE_TONE -> {
            val suggestion = histogram?.let { AutoToneAnalyzer.analyze(it) }
                ?: AutoToneSuggestion(0f, 0.12f, -0.10f, 0.12f, 0.08f, -0.05f)
            val (next, _) = applyAutoTone(graph, suggestion)
            next to String.format(Locale.US, "Auto-Tone applied (%+.2f EV)", suggestion.exposureEv)
        }
        EditNodeKind.WHITE_BALANCE -> {
            val wb = wbSuggestion ?: AutoWhiteBalanceSuggestion(0f, 0f)
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_TEMPERATURE, NodeParamValue.FloatValue(wb.temperature))
                    put(EditGraph.PARAM_TINT, NodeParamValue.FloatValue(wb.tint))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to String.format(
                Locale.US,
                "Auto White Balance (Temp %+d, Tint %+d)",
                (wb.temperature * 100f).toInt(),
                (wb.tint * 100f).toInt()
            )
        }
        EditNodeKind.CURVE -> {
            val inBlack = (histogram?.percentile(0.01f)?.times(0.85f) ?: 0.03f).coerceIn(0f, 0.25f)
            val inWhite = (histogram?.percentile(0.99f)?.coerceAtLeast(inBlack + 0.35f) ?: 0.96f)
                .coerceIn((inBlack + LevelsParams.MIN_LEVEL_SPAN).coerceAtMost(0.95f), 1f)
            val median = histogram?.percentile(0.50f) ?: 0.45f
            val gamma = (1f + (0.46f - median) * 0.55f).coerceIn(0.75f, 1.35f)
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_LEVELS_IN_BLACK, NodeParamValue.FloatValue(inBlack))
                    put(EditGraph.PARAM_LEVELS_IN_WHITE, NodeParamValue.FloatValue(inWhite))
                    put(EditGraph.PARAM_LEVELS_GAMMA, NodeParamValue.FloatValue(gamma))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to String.format(Locale.US, "Auto-Levels applied (Gamma %.2f)", gamma)
        }
        EditNodeKind.COLOR_GRADE_LUT -> {
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_VIBRANCE, NodeParamValue.FloatValue(0.18f))
                    put(ColorWheelZone.SHADOWS.hueParamKey, NodeParamValue.FloatValue(215f))
                    put(ColorWheelZone.SHADOWS.satParamKey, NodeParamValue.FloatValue(0.08f))
                    put(ColorWheelZone.HIGHLIGHTS.hueParamKey, NodeParamValue.FloatValue(38f))
                    put(ColorWheelZone.HIGHLIGHTS.satParamKey, NodeParamValue.FloatValue(0.08f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Balanced Color Grade applied"
        }
        EditNodeKind.HSL_MIXER -> {
            var bands = ColorGradingEngine.updateHslBand(
                ColorGradingEngine.defaultHslList(),
                HslBand.ORANGE
            ) { it.copy(luminance = 0.08f, saturation = 0.06f) }
            bands = ColorGradingEngine.updateHslBand(bands, HslBand.GREEN) {
                it.copy(saturation = 0.08f)
            }
            bands = ColorGradingEngine.updateHslBand(bands, HslBand.BLUE) {
                it.copy(saturation = 0.12f, luminance = -0.05f)
            }
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_HSL_BANDS, NodeParamValue.FloatListValue(bands))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Auto HSL Color balance applied"
        }
        EditNodeKind.SHARPEN_DETAIL -> {
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_STRUCTURE, NodeParamValue.FloatValue(0.18f))
                    put(EditGraph.PARAM_SHARPEN_AMOUNT, NodeParamValue.FloatValue(0.28f))
                    put(EditGraph.PARAM_SHARPEN_RADIUS, NodeParamValue.FloatValue(1.1f))
                    put(EditGraph.PARAM_HALO_CONTROL, NodeParamValue.FloatValue(0.65f))
                    put(EditGraph.PARAM_CLARITY, NodeParamValue.FloatValue(0.15f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Auto Detail & Structure applied"
        }
        EditNodeKind.FILM_GRAIN -> {
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_GRAIN_AMOUNT, NodeParamValue.FloatValue(0.24f))
                    put(EditGraph.PARAM_GRAIN_SIZE, NodeParamValue.FloatValue(1.15f))
                    put(EditGraph.PARAM_GRAIN_ROUGHNESS, NodeParamValue.FloatValue(0.42f))
                    put(EditGraph.PARAM_GRAIN_SHADOW_WEIGHT, NodeParamValue.FloatValue(0.60f))
                    put(EditGraph.PARAM_GRAIN_MIDTONE_WEIGHT, NodeParamValue.FloatValue(0.95f))
                    put(EditGraph.PARAM_GRAIN_HIGHLIGHT_WEIGHT, NodeParamValue.FloatValue(0.28f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "35mm Fine Film Grain applied"
        }
        EditNodeKind.VIGNETTE_OPTICS -> {
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_VIGNETTE_AMOUNT, NodeParamValue.FloatValue(-0.22f))
                    put(EditGraph.PARAM_VIGNETTE_MIDPOINT, NodeParamValue.FloatValue(0.48f))
                    put(EditGraph.PARAM_VIGNETTE_ROUNDNESS, NodeParamValue.FloatValue(0.52f))
                    put(EditGraph.PARAM_VIGNETTE_FEATHER, NodeParamValue.FloatValue(0.68f))
                    put(EditGraph.PARAM_VIGNETTE_HIGHLIGHT_PROTECT, NodeParamValue.FloatValue(0.58f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Optical Vignette (-22) applied"
        }
        EditNodeKind.NOISE_REDUCTION -> {
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_DENOISE_LUMA, NodeParamValue.FloatValue(0.28f))
                    put(EditGraph.PARAM_DENOISE_DETAIL, NodeParamValue.FloatValue(0.62f))
                    put(EditGraph.PARAM_DENOISE_CHROMA, NodeParamValue.FloatValue(0.42f))
                    put(EditGraph.PARAM_DENOISE_CHROMA_EDGE, NodeParamValue.FloatValue(0.65f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Auto Denoise (Luma 28%, Chroma 42%) applied"
        }
        EditNodeKind.DEHAZE -> {
            val shadowFloor = histogram?.percentile(0.05f) ?: 0.06f
            val targetStrength = (0.18f + ((shadowFloor - 0.04f).coerceAtLeast(0f) * 1.1f))
                .coerceIn(0.18f, 0.36f)
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_DEHAZE_STRENGTH, NodeParamValue.FloatValue(targetStrength))
                    put(EditGraph.PARAM_DEHAZE_DEPTH_PROTECT, NodeParamValue.FloatValue(0.55f))
                    put(EditGraph.PARAM_DEHAZE_HIGHLIGHT_ROLLOFF, NodeParamValue.FloatValue(0.70f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to String.format(Locale.US, "Auto Dehaze (+%d) applied", (targetStrength * 100f).roundToInt())
        }
        EditNodeKind.BLOOM_GLOW -> {
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_BLOOM_INTENSITY, NodeParamValue.FloatValue(0.26f))
                    put(EditGraph.PARAM_BLOOM_THRESHOLD, NodeParamValue.FloatValue(0.68f))
                    put(EditGraph.PARAM_BLOOM_RADIUS, NodeParamValue.FloatValue(0.48f))
                    put(EditGraph.PARAM_BLOOM_WARMTH, NodeParamValue.FloatValue(0.18f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Soft Highlight Bloom applied"
        }
        EditNodeKind.HALATION -> {
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_HALATION_INTENSITY, NodeParamValue.FloatValue(0.30f))
                    put(EditGraph.PARAM_HALATION_THRESHOLD, NodeParamValue.FloatValue(0.74f))
                    put(EditGraph.PARAM_HALATION_SPREAD, NodeParamValue.FloatValue(0.52f))
                    put(EditGraph.PARAM_HALATION_WARMTH, NodeParamValue.FloatValue(0.62f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "35mm Film Halation applied"
        }
        EditNodeKind.CHROMATIC_ABERRATION -> {
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_CA_DEFRINGE, NodeParamValue.FloatValue(0.55f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Auto Fringe Removal (55%) applied"
        }
        EditNodeKind.CROP_TRANSFORM -> {
            val safeDeg = if (autoStraightenDeg.isFinite()) {
                autoStraightenDeg.coerceIn(-10f, 10f)
            } else {
                0f
            }
            val next = updateGeometryParams(graph, node.id) { current ->
                current.copy(
                    straightenDegrees = safeDeg,
                    autoCropFraming = true
                )
            }
            val msg = if (abs(safeDeg) >= 0.1f) {
                String.format(Locale.US, "Auto-Straighten (%+.1f°) & Auto-Fit applied", safeDeg)
            } else {
                "Horizon level — Auto-Fit framing enabled"
            }
            next to msg
        }
        EditNodeKind.HEAL_RETOUCH -> {
            if (autoHealSpots.isEmpty()) {
                graph to "No isolated dust spots detected — tap any blemish to heal"
            } else {
                val next = graph.updateNode(node.id) { n ->
                    val existing = HealingEngine.decodeStrokes(n.floatListParam(EditGraph.PARAM_HEAL_STROKES))
                    val merged = (existing + autoHealSpots.map { it.sanitized() })
                        .takeLast(HealingEngine.MAX_STROKES)
                    val p = n.parameters.toMutableMap().apply {
                        put(
                            EditGraph.PARAM_HEAL_STROKES,
                            NodeParamValue.FloatListValue(HealingEngine.encodeStrokes(merged))
                        )
                    }
                    n.copy(isEnabled = true, parameters = p)
                }
                val suffix = if (autoHealSpots.size == 1) "spot" else "spots"
                next to "Auto-Heal removed ${autoHealSpots.size} dust $suffix"
            }
        }
        EditNodeKind.SELECTIVE_POINTS -> {
            val current = SelectiveControlPointEngine.decodePoints(node.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS))
            if (current.isEmpty()) {
                val (sr, sg, sb) = defaultSelectiveCenterRgb
                val centerPin = SelectiveControlPoint(
                    centerX = 0.5f,
                    centerY = 0.5f,
                    sampleR = sr,
                    sampleG = sg,
                    sampleB = sb,
                    brightness = 0.18f,
                    contrast = 0.14f,
                    structure = 0.16f
                )
                val (next, _) = addSelectivePoint(graph, node.id, centerPin)
                next to "Added balanced center U-Point pin"
            } else {
                val next = updateSelectivePoint(graph, node.id, current.lastIndex) { p ->
                    p.copy(
                        brightness = (p.brightness + 0.15f).coerceIn(-1.5f, 1.5f),
                        contrast = (p.contrast + 0.12f).coerceIn(-1f, 1f),
                        structure = (p.structure + 0.14f).coerceIn(-1f, 1f)
                    )
                }
                next to "Enhanced active U-Point P${current.size}"
            }
        }
        EditNodeKind.AI_RESTORE -> {
            val current = AiRestorationParams.fromNode(node)
            val preset = AiRestorationParams.presetForMode(
                mode = current.mode,
                strength = AiRestorationParams.AUTO_STRENGTH
            )
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    putAll(preset.toNodeParameters())
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Auto AI Restore (${preset.mode.displayName} 60%) applied"
        }
        else -> graph to "No auto adjustment for ${node.label}"
    }
}
