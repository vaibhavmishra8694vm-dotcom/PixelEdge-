package com.example.ui.editor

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
import com.example.core.imaging.HslBand
import com.example.core.imaging.LevelsParams
import com.example.core.imaging.LuminanceHistogram
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.ToneCurveEngine
import java.util.Locale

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
        value: Float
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
        if (spec.isOpacity) {
            return graph.setNodeOpacity(node.id, clamped)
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
        kind: EditNodeKind
    ): Pair<EditGraph, EditNodeId> {
        val existing = graph.nodes.firstOrNull { it.kind == kind }
        if (existing != null) {
            val ensured = if (existing.isEnabled) graph else graph.toggleNodeEnabled(existing.id)
            return ensured to existing.id
        }
        val newId = EditNodeId("node_${kind.name.lowercase(Locale.US)}")
        val newNode = EditGraph.defaultNodeForKind(kind, newId)
        return graph.addNode(newNode) to newId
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
        wbSuggestion: AutoWhiteBalanceSuggestion?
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
                    put(EditGraph.PARAM_CLARITY, NodeParamValue.FloatValue(0.22f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Auto Clarity (+22) applied"
        }
        EditNodeKind.VIGNETTE_OPTICS -> {
            val next = graph.updateNode(node.id) { n ->
                val p = n.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_VIGNETTE_AMOUNT, NodeParamValue.FloatValue(-0.22f))
                    put(EditGraph.PARAM_VIGNETTE_FEATHER, NodeParamValue.FloatValue(0.68f))
                }
                n.copy(isEnabled = true, parameters = p)
            }
            next to "Subtle Vignette (-22) applied"
        }
        else -> graph to "No auto adjustment for ${node.label}"
    }
}
