package com.example.core.imaging

import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin 100% offline engine for applying Style Packs / Film Simulations / Custom Presets
 * to an [EditGraph], scaling overall Look Strength (0%..150%) smoothly in linear working space
 * without touching geometric transforms, healing strokes, selective points, denoise, or node masks.
 */
object StudioLookEngine {

    const val MIN_LOOK_STRENGTH = 0f
    const val MAX_LOOK_STRENGTH = 1.5f
    const val DEFAULT_LOOK_STRENGTH = 1.0f

    /**
     * Canonical GPU execution order for creative/tonal look nodes.
     */
    val LOOK_SUPPORTED_KINDS: List<EditNodeKind> = listOf(
        EditNodeKind.WHITE_BALANCE,
        EditNodeKind.EXPOSURE_TONE,
        EditNodeKind.CURVE,
        EditNodeKind.COLOR_GRADE_LUT,
        EditNodeKind.HSL_MIXER,
        EditNodeKind.DEHAZE,
        EditNodeKind.SHARPEN_DETAIL,
        EditNodeKind.BLOOM_GLOW,
        EditNodeKind.HALATION,
        EditNodeKind.CHROMATIC_ABERRATION,
        EditNodeKind.VIGNETTE_OPTICS,
        EditNodeKind.FILM_GRAIN
    )

    private val LOOK_KIND_SET: Set<EditNodeKind> = LOOK_SUPPORTED_KINDS.toSet()

    // Character/direction keys that define optical hue/shape rather than scalar effect magnitude
    private val CHARACTER_PARAMETER_KEYS: Set<String> = setOf(
        EditGraph.PARAM_GRADE_SHADOW_HUE,
        EditGraph.PARAM_GRADE_MID_HUE,
        EditGraph.PARAM_GRADE_HIGH_HUE,
        EditGraph.PARAM_SHARPEN_RADIUS,
        EditGraph.PARAM_HALO_CONTROL,
        EditGraph.PARAM_GRAIN_SIZE,
        EditGraph.PARAM_GRAIN_ROUGHNESS,
        EditGraph.PARAM_GRAIN_SHADOW_WEIGHT,
        EditGraph.PARAM_GRAIN_MIDTONE_WEIGHT,
        EditGraph.PARAM_GRAIN_HIGHLIGHT_WEIGHT,
        EditGraph.PARAM_GRAIN_SEED,
        EditGraph.PARAM_DEHAZE_DEPTH_PROTECT,
        EditGraph.PARAM_DEHAZE_HIGHLIGHT_ROLLOFF,
        EditGraph.PARAM_VIGNETTE_MIDPOINT,
        EditGraph.PARAM_VIGNETTE_ROUNDNESS,
        EditGraph.PARAM_VIGNETTE_FEATHER,
        EditGraph.PARAM_VIGNETTE_HIGHLIGHT_PROTECT,
        EditGraph.PARAM_BLOOM_THRESHOLD,
        EditGraph.PARAM_BLOOM_RADIUS,
        EditGraph.PARAM_BLOOM_WARMTH,
        EditGraph.PARAM_HALATION_THRESHOLD,
        EditGraph.PARAM_HALATION_SPREAD,
        EditGraph.PARAM_HALATION_WARMTH
    )

    /**
     * Applies [look] scaled by [strength] (`0.0f .. 1.5f`) onto [graph].
     * Preserves all non-look nodes (`CROP_TRANSFORM`, `HEAL_RETOUCH`, `SELECTIVE_POINTS`,
     * `NOISE_REDUCTION`) and preserves existing `maskRef` / `maskStack` on every node.
     */
    fun applyLook(
        graph: EditGraph,
        look: StudioLookPreset,
        strength: Float = DEFAULT_LOOK_STRENGTH,
        targetLayerId: String? = null
    ): EditGraph {
        val cleanStrength = clampLookStrength(strength)
        val isNodeOnTarget: (EditNode) -> Boolean = { node ->
            if (targetLayerId == null) node.layerId == null else node.layerId == targetLayerId
        }
        val existingByKind = graph.nodes
            .filter(isNodeOnTarget)
            .associateBy { it.kind }
        val handledKinds = HashSet<EditNodeKind>()
        val updatedNodes = ArrayList<EditNode>(graph.nodes.size + look.nodeRecipes.size)

        for (node in graph.nodes) {
            if (!isNodeOnTarget(node) || node.kind !in LOOK_KIND_SET) {
                updatedNodes.add(node)
                continue
            }
            handledKinds.add(node.kind)
            val recipe = look.nodeRecipes[node.kind]
            if (recipe == null) {
                // Reset previous look parameters back to neutral baseline while keeping node ID, layerId, and masks intact
                val neutral = EditGraph.defaultNodeForKind(node.kind, node.id).copy(layerId = node.layerId)
                updatedNodes.add(
                    node.copy(
                        isEnabled = true,
                        opacity = 1f,
                        blendMode = BlendMode.NORMAL,
                        parameters = neutral.parameters
                    )
                )
            } else {
                updatedNodes.add(buildScaledNode(existingNode = node, recipe = recipe, strength = cleanStrength))
            }
        }

        // Insert any look-specific node kind missing from the target layer, respecting canonical placement.
        if (cleanStrength > 0.0005f) {
            for (kind in LOOK_SUPPORTED_KINDS) {
                if (kind in handledKinds || existingByKind.containsKey(kind)) continue
                val recipe = look.nodeRecipes[kind] ?: continue
                val idSuffix = if (targetLayerId == null) "" else "_${targetLayerId.take(12)}"
                val newId = EditNodeId("node_${kind.name.lowercase(Locale.US)}$idSuffix")
                val baseNode = EditGraph.defaultNodeForKind(kind, newId).copy(layerId = targetLayerId)
                val scaled = buildScaledNode(existingNode = baseNode, recipe = recipe, strength = cleanStrength)
                val insertAt = findCanonicalInsertIndex(updatedNodes, kind)
                updatedNodes.add(insertAt, scaled)
            }
        }

        return graph.copy(
            nodes = updatedNodes,
            activeLook = ActiveLookMetadata(
                lookId = look.id,
                lookName = look.name,
                strength = cleanStrength
            ),
            updatedAtMillis = System.currentTimeMillis()
        )
    }

    /**
     * Resets all look-supported nodes back to neutral defaults and clears `activeLook` metadata,
     * while preserving Crop/Transform, Heal/Clone, Selective U-Points, Denoise, and all node masks.
     */
    fun clearLook(
        graph: EditGraph,
        targetLayerId: String? = null
    ): EditGraph {
        val updatedNodes = graph.nodes.map { node ->
            val onTarget = if (targetLayerId == null) node.layerId == null else node.layerId == targetLayerId
            if (!onTarget || node.kind !in LOOK_KIND_SET) {
                node
            } else {
                val neutral = EditGraph.defaultNodeForKind(node.kind, node.id).copy(layerId = node.layerId)
                node.copy(
                    isEnabled = true,
                    opacity = 1f,
                    blendMode = BlendMode.NORMAL,
                    parameters = neutral.parameters
                )
            }
        }
        return graph.copy(
            nodes = updatedNodes,
            activeLook = null,
            updatedAtMillis = System.currentTimeMillis()
        )
    }

    /**
     * Captures the active look-compatible adjustments from [graph] into a portable [StudioLookPreset].
     * Explicitly omits photo-specific geometry, healing strokes, selective pins, denoise, and masks.
     */
    fun captureCustomPreset(
        graph: EditGraph,
        id: String,
        name: String,
        subtitle: String = "Custom Studio Preset",
        timestampMillis: Long = System.currentTimeMillis()
    ): StudioLookPreset {
        val captured = LinkedHashMap<EditNodeKind, LookNodeRecipe>()
        for (node in graph.nodes) {
            if (node.kind !in LOOK_KIND_SET) continue
            if (!node.isEnabled || node.clampedOpacity <= 0.001f) continue
            val baseline = EditGraph.defaultNodeForKind(node.kind, node.id)
            val isEdited = node.parameters != baseline.parameters ||
                node.blendMode != BlendMode.NORMAL ||
                abs(node.clampedOpacity - 1f) > 0.005f
            if (!isEdited) continue

            // Keep only keys that differ from neutral defaults plus linked character keys so recipes stay compact
            val diffParams = LinkedHashMap<String, NodeParamValue>()
            for ((k, v) in node.parameters) {
                val baseV = baseline.parameters[k]
                if (v != baseV || k in CHARACTER_PARAMETER_KEYS) {
                    diffParams[k] = v
                }
            }
            captured[node.kind] = LookNodeRecipe(
                kind = node.kind,
                opacity = node.clampedOpacity,
                blendMode = node.blendMode,
                parameters = diffParams
            ).sanitized()
        }

        val cleanName = name.trim().ifBlank { "Custom Preset" }.take(36)
        val cleanSubtitle = subtitle.trim().ifBlank {
            if (captured.isEmpty()) "Clean Neutral Look" else "${captured.size} Look Layers"
        }.take(60)

        return StudioLookPreset(
            id = id.ifBlank { "custom_$timestampMillis" },
            name = cleanName,
            subtitle = cleanSubtitle,
            category = LookPackCategory.CUSTOM,
            isBuiltIn = false,
            swatch = deriveSwatchFromGraph(graph),
            nodeRecipes = captured,
            createdAtMillis = timestampMillis,
            updatedAtMillis = timestampMillis
        )
    }

    fun sanitizePreset(preset: StudioLookPreset): StudioLookPreset {
        val cleanRecipes = LinkedHashMap<EditNodeKind, LookNodeRecipe>()
        for (kind in LOOK_SUPPORTED_KINDS) {
            val recipe = preset.nodeRecipes[kind] ?: continue
            val baseline = EditGraph.defaultNodeForKind(kind, EditNodeId("sanitize_${kind.name}"))
            val sanitizedParams = scaleNodeParameters(
                kind = kind,
                baselineParams = baseline.parameters,
                recipe = recipe.sanitized(),
                strength = DEFAULT_LOOK_STRENGTH
            )
            cleanRecipes[kind] = recipe.sanitized().copy(parameters = sanitizedParams)
        }
        return preset.copy(
            name = preset.name.trim().ifBlank { "Custom Preset" }.take(36),
            subtitle = preset.subtitle.trim().ifBlank { "Studio Preset" }.take(60),
            nodeRecipes = cleanRecipes
        )
    }

    fun clampLookStrength(strength: Float): Float =
        if (strength.isFinite()) strength.coerceIn(MIN_LOOK_STRENGTH, MAX_LOOK_STRENGTH) else DEFAULT_LOOK_STRENGTH

    fun formatStrengthPercent(strength: Float): String =
        "${(clampLookStrength(strength) * 100f).roundToInt()}%"

    fun scaleNodeParameters(
        kind: EditNodeKind,
        baselineParams: Map<String, NodeParamValue>,
        recipe: LookNodeRecipe,
        strength: Float
    ): Map<String, NodeParamValue> {
        val s = clampLookStrength(strength)
        val out = baselineParams.toMutableMap()
        if (s <= 0.0005f) {
            return out
        }

        for ((key, targetVal) in recipe.parameters) {
            val baseVal = baselineParams[key]
            out[key] = scaleSingleParam(kind, key, baseVal, targetVal, s)
        }

        // Post-pass invariants for Levels (never cross black/white or clamp gamma illegally)
        if (kind == EditNodeKind.CURVE) {
            val inB = (out[EditGraph.PARAM_LEVELS_IN_BLACK] as? NodeParamValue.FloatValue)?.value ?: 0f
            val inW = (out[EditGraph.PARAM_LEVELS_IN_WHITE] as? NodeParamValue.FloatValue)?.value ?: 1f
            val gamma = (out[EditGraph.PARAM_LEVELS_GAMMA] as? NodeParamValue.FloatValue)?.value ?: 1f
            val outB = (out[EditGraph.PARAM_LEVELS_OUT_BLACK] as? NodeParamValue.FloatValue)?.value ?: 0f
            val outW = (out[EditGraph.PARAM_LEVELS_OUT_WHITE] as? NodeParamValue.FloatValue)?.value ?: 1f
            val cleanLevels = LevelsParams(inB, inW, gamma, outB, outW).sanitized()
            out[EditGraph.PARAM_LEVELS_IN_BLACK] = NodeParamValue.FloatValue(cleanLevels.inputBlack)
            out[EditGraph.PARAM_LEVELS_IN_WHITE] = NodeParamValue.FloatValue(cleanLevels.inputWhite)
            out[EditGraph.PARAM_LEVELS_GAMMA] = NodeParamValue.FloatValue(cleanLevels.midtoneGamma)
            out[EditGraph.PARAM_LEVELS_OUT_BLACK] = NodeParamValue.FloatValue(cleanLevels.outputBlack)
            out[EditGraph.PARAM_LEVELS_OUT_WHITE] = NodeParamValue.FloatValue(cleanLevels.outputWhite)
        }

        return out
    }

    private fun buildScaledNode(
        existingNode: EditNode,
        recipe: LookNodeRecipe,
        strength: Float
    ): EditNode {
        val cleanRecipe = recipe.sanitized()
        val baseline = EditGraph.defaultNodeForKind(existingNode.kind, existingNode.id)
        val scaledParams = scaleNodeParameters(
            kind = existingNode.kind,
            baselineParams = baseline.parameters,
            recipe = cleanRecipe,
            strength = strength
        )
        val effectiveOpacity = if (strength <= 0.0005f) {
            1f
        } else {
            (cleanRecipe.opacity * strength.coerceAtMost(1f)).coerceIn(0f, 1f)
        }
        return existingNode.copy(
            isEnabled = true,
            opacity = if (abs(cleanRecipe.opacity - 1f) < 0.001f) 1f else effectiveOpacity,
            blendMode = if (strength <= 0.0005f) BlendMode.NORMAL else cleanRecipe.blendMode,
            parameters = scaledParams
        )
    }

    private fun scaleSingleParam(
        kind: EditNodeKind,
        key: String,
        baseVal: NodeParamValue?,
        targetVal: NodeParamValue,
        strength: Float
    ): NodeParamValue {
        if (key in CHARACTER_PARAMETER_KEYS) {
            return targetVal
        }
        return when (targetVal) {
            is NodeParamValue.FloatValue -> {
                val baseF = (baseVal as? NodeParamValue.FloatValue)?.value ?: 0f
                val targetF = if (targetVal.value.isFinite()) targetVal.value else baseF
                val scaled = baseF + (targetF - baseF) * strength
                NodeParamValue.FloatValue(clampFloatParam(kind, key, scaled))
            }
            is NodeParamValue.FloatListValue -> {
                scaleFloatListParam(kind, key, baseVal as? NodeParamValue.FloatListValue, targetVal, strength)
            }
            is NodeParamValue.IntValue,
            is NodeParamValue.BoolValue,
            is NodeParamValue.StringValue -> targetVal
        }
    }

    private fun scaleFloatListParam(
        kind: EditNodeKind,
        key: String,
        baseList: NodeParamValue.FloatListValue?,
        targetList: NodeParamValue.FloatListValue,
        strength: Float
    ): NodeParamValue.FloatListValue {
        if (kind == EditNodeKind.CURVE) {
            val targetPts = ToneCurveEngine.decodePoints(targetList.values)
            val scaledPts = targetPts.map { pt ->
                // Identity curve baseline has y == x
                val safeY = if (pt.y.isFinite()) pt.y else pt.x
                val safeX = if (pt.x.isFinite()) pt.x else 0f
                val scaledY = (safeX + (safeY - safeX) * strength).coerceIn(0f, 1f)
                CurvePoint(x = safeX.coerceIn(0f, 1f), y = scaledY)
            }
            return NodeParamValue.FloatListValue(ToneCurveEngine.encodePoints(ToneCurveEngine.sanitizePoints(scaledPts)))
        }
        if (kind == EditNodeKind.HSL_MIXER && key == EditGraph.PARAM_HSL_BANDS) {
            val baseVals = baseList?.values ?: List(targetList.values.size) { 0f }
            val scaled = targetList.values.mapIndexed { idx, t ->
                val b = baseVals.getOrElse(idx) { 0f }.let { if (it.isFinite()) it else 0f }
                val safeT = if (t.isFinite()) t else b
                (b + (safeT - b) * strength).coerceIn(-1f, 1f)
            }
            return NodeParamValue.FloatListValue(scaled)
        }
        val baseVals = baseList?.values.orEmpty()
        val scaled = targetList.values.mapIndexed { idx, t ->
            val b = baseVals.getOrElse(idx) { 0f }.let { if (it.isFinite()) it else 0f }
            val safeT = if (t.isFinite()) t else b
            (b + (safeT - b) * strength).coerceIn(-4f, 4f)
        }
        return NodeParamValue.FloatListValue(scaled)
    }

    private fun clampFloatParam(kind: EditNodeKind, key: String, value: Float): Float {
        if (!value.isFinite()) return 0f
        return when (key) {
            EditGraph.PARAM_EXPOSURE_EV -> value.coerceIn(-4f, 4f)
            EditGraph.PARAM_LEVELS_GAMMA -> value.coerceIn(LevelsParams.MIN_GAMMA, LevelsParams.MAX_GAMMA)
            EditGraph.PARAM_LEVELS_IN_BLACK,
            EditGraph.PARAM_LEVELS_IN_WHITE,
            EditGraph.PARAM_LEVELS_OUT_BLACK,
            EditGraph.PARAM_LEVELS_OUT_WHITE -> value.coerceIn(0f, 1f)
            EditGraph.PARAM_GRADE_SHADOW_SAT,
            EditGraph.PARAM_GRADE_MID_SAT,
            EditGraph.PARAM_GRADE_HIGH_SAT,
            EditGraph.PARAM_SHARPEN_AMOUNT,
            EditGraph.PARAM_GRAIN_AMOUNT,
            EditGraph.PARAM_BLOOM_INTENSITY,
            EditGraph.PARAM_HALATION_INTENSITY,
            EditGraph.PARAM_CA_DEFRINGE -> value.coerceIn(0f, 1f)
            EditGraph.PARAM_GRADE_SHADOW_HUE,
            EditGraph.PARAM_GRADE_MID_HUE,
            EditGraph.PARAM_GRADE_HIGH_HUE -> ((value % 360f) + 360f) % 360f
            else -> when (kind) {
                EditNodeKind.EXPOSURE_TONE,
                EditNodeKind.WHITE_BALANCE,
                EditNodeKind.COLOR_GRADE_LUT,
                EditNodeKind.SHARPEN_DETAIL,
                EditNodeKind.DEHAZE,
                EditNodeKind.VIGNETTE_OPTICS,
                EditNodeKind.CHROMATIC_ABERRATION -> value.coerceIn(-1f, 1f)
                else -> value.coerceIn(-4f, 4f)
            }
        }
    }

    private fun findCanonicalInsertIndex(nodes: List<EditNode>, kind: EditNodeKind): Int {
        val targetRank = LOOK_SUPPORTED_KINDS.indexOf(kind).takeIf { it >= 0 } ?: LOOK_SUPPORTED_KINDS.size
        // Always stay after CROP_TRANSFORM / HEAL_RETOUCH / NOISE_REDUCTION when present
        var minAfter = 0
        nodes.forEachIndexed { idx, n ->
            if (n.kind == EditNodeKind.CROP_TRANSFORM ||
                n.kind == EditNodeKind.HEAL_RETOUCH ||
                n.kind == EditNodeKind.NOISE_REDUCTION
            ) {
                minAfter = idx + 1
            }
        }
        for (i in minAfter until nodes.size) {
            val rank = LOOK_SUPPORTED_KINDS.indexOf(nodes[i].kind)
            if (rank > targetRank) return i
        }
        return nodes.size.coerceAtLeast(minAfter)
    }

    fun deriveSwatchFromGraph(graph: EditGraph): LookPreviewSwatch {
        val colorNode = graph.nodes.firstOrNull { it.kind == EditNodeKind.COLOR_GRADE_LUT && it.isEnabled }
        val wbNode = graph.nodes.firstOrNull { it.kind == EditNodeKind.WHITE_BALANCE && it.isEnabled }
        val expNode = graph.nodes.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE && it.isEnabled }
        val sat = colorNode?.floatParam(EditGraph.PARAM_SATURATION, 0f) ?: 0f
        val temp = wbNode?.floatParam(EditGraph.PARAM_TEMPERATURE, 0f) ?: 0f
        val ev = expNode?.floatParam(EditGraph.PARAM_EXPOSURE_EV, 0f) ?: 0f

        if (sat <= -0.92f) {
            return LookPreviewSwatch(0xFF161616, 0xFF7B7B7B, 0xFFEAEAEA, isMonochrome = true)
        }

        val shHue = colorNode?.floatParam(EditGraph.PARAM_GRADE_SHADOW_HUE, 0f) ?: 0f
        val shSat = colorNode?.floatParam(EditGraph.PARAM_GRADE_SHADOW_SAT, 0f) ?: 0f
        val hiHue = colorNode?.floatParam(EditGraph.PARAM_GRADE_HIGH_HUE, 0f) ?: 0f
        val hiSat = colorNode?.floatParam(EditGraph.PARAM_GRADE_HIGH_SAT, 0f) ?: 0f

        val shadowRgb = mixSwatchRgb(
            base = floatArrayOf(0.14f, 0.16f, 0.20f),
            tintHue = shHue,
            tintSat = shSat,
            temp = temp * 0.4f,
            lumBias = ev * 0.04f
        )
        val midRgb = mixSwatchRgb(
            base = floatArrayOf(0.48f, 0.48f, 0.50f),
            tintHue = if (temp >= 0f) 38f else 208f,
            tintSat = (abs(temp) * 0.65f + (colorNode?.floatParam(EditGraph.PARAM_GRADE_MID_SAT, 0f) ?: 0f)),
            temp = temp,
            lumBias = ev * 0.08f
        )
        val hiRgb = mixSwatchRgb(
            base = floatArrayOf(0.92f, 0.91f, 0.90f),
            tintHue = hiHue,
            tintSat = hiSat,
            temp = temp * 0.7f,
            lumBias = ev * 0.05f
        )
        return LookPreviewSwatch(
            shadowArgb = rgbToArgbLong(shadowRgb[0], shadowRgb[1], shadowRgb[2]),
            midtoneArgb = rgbToArgbLong(midRgb[0], midRgb[1], midRgb[2]),
            highlightArgb = rgbToArgbLong(hiRgb[0], hiRgb[1], hiRgb[2]),
            isMonochrome = false
        )
    }

    private fun mixSwatchRgb(
        base: FloatArray,
        tintHue: Float,
        tintSat: Float,
        temp: Float,
        lumBias: Float
    ): FloatArray {
        val tint = ColorGradingEngine.computeWheelTintRgb(tintHue, tintSat.coerceIn(0f, 1f))
        val r = (base[0] + tint[0] * 0.65f + temp * 0.18f + lumBias).coerceIn(0.03f, 0.98f)
        val g = (base[1] + tint[1] * 0.65f + lumBias).coerceIn(0.03f, 0.98f)
        val b = (base[2] + tint[2] * 0.65f - temp * 0.18f + lumBias).coerceIn(0.03f, 0.98f)
        return floatArrayOf(r, g, b)
    }

    private fun rgbToArgbLong(r: Float, g: Float, b: Float): Long {
        val ri = (r.coerceIn(0f, 1f) * 255f).roundToInt()
        val gi = (g.coerceIn(0f, 1f) * 255f).roundToInt()
        val bi = (b.coerceIn(0f, 1f) * 255f).roundToInt()
        return (0xFFL shl 24) or (ri.toLong() shl 16) or (gi.toLong() shl 8) or bi.toLong()
    }
}
