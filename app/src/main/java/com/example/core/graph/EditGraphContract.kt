package com.example.core.graph

import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.NodeMaskStack
import java.util.UUID

@JvmInline
value class EditNodeId(val value: String)

enum class EditNodeKind(val displayName: String) {
    SOURCE_INPUT("Source Input"),
    EXPOSURE_TONE("Tune Image"),
    WHITE_BALANCE("White Balance"),
    COLOR_GRADE_LUT("Colour Grade"),
    HSL_MIXER("HSL Color"),
    CURVE("Curves"),
    SHARPEN_DETAIL("Details"),
    NOISE_REDUCTION("Denoise"),
    DEHAZE("Dehaze"),
    FILM_GRAIN("Film Look"),
    VIGNETTE_OPTICS("Vignette"),
    BLOOM_GLOW("Bloom"),
    HALATION("Halation"),
    CHROMATIC_ABERRATION("Optics"),
    CROP_TRANSFORM("Crop"),
    HEAL_RETOUCH("Healing"),
    SELECTIVE_POINTS("Selective"),
    AI_RESTORE("Restore"),
    ML_MASK_REFINEMENT("Mask Refinement"),
    FRAME_BORDER("Frames"),
    TEXT_OVERLAY("Text"),
    LENS_BLUR("Lens Blur"),
    MOTION_BLUR("Motion Blur"),
    COLOUR("Colour"),
    TONAL_CONTRAST("Tonal Contrast"),
    BRUSH_ADJUST("Brush"),
    DRAMA("Drama"),
    VINTAGE("Vintage"),
    RETRO_LUX("Retro Light"),
    GRUNGE("Grunge"),
    NOIR("Noir"),
    GLAMOUR_GLOW("Soft Glow"),
    BLACK_WHITE("Black and White"),
    HDR_SCAPE("HDR Tone"),
    DOUBLE_EXPOSURE("Double Exposure"),
    CANVAS_EXPAND("Expand"),
    PORTRAIT_RETOUCH("Portrait")
}

enum class BlendMode(val displayName: String, val shaderId: Int) {
    NORMAL("Normal", 0),
    MULTIPLY("Multiply", 1),
    SCREEN("Screen", 2),
    OVERLAY("Overlay", 3),
    SOFT_LIGHT("Soft Light", 4),
    LUMINOSITY("Luminosity", 5),
    COLOR("Color", 6),
    LIGHTEN("Lighten", 7),
    DARKEN("Darken", 8),
    ADD("Add", 9),
    SUBTRACT("Subtract", 10),
    DIFFERENCE("Difference", 11)
}

data class MaskReference(
    val maskId: String,
    val inverted: Boolean = false,
    val featherPx: Float = 0f
)

sealed interface NodeParamValue {
    data class FloatValue(val value: Float) : NodeParamValue
    data class IntValue(val value: Int) : NodeParamValue
    data class BoolValue(val value: Boolean) : NodeParamValue
    data class StringValue(val value: String) : NodeParamValue
    data class FloatListValue(val values: List<Float>) : NodeParamValue
}

/**
 * Immutable operation node inside a non-destructive [EditGraph].
 */
data class EditNode(
    val id: EditNodeId,
    val kind: EditNodeKind,
    val label: String = kind.displayName,
    val isEnabled: Boolean = true,
    val opacity: Float = 1f,
    val blendMode: BlendMode = BlendMode.NORMAL,
    val maskRef: MaskReference? = null,
    val maskStack: NodeMaskStack? = null,
    val parameters: Map<String, NodeParamValue> = emptyMap(),
    val layerId: String? = null
) {
    val clampedOpacity: Float
        get() = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f

    val hasAnyMask: Boolean
        get() = (maskStack?.isEmpty == false) || maskRef != null

    val hasActiveMask: Boolean
        get() = (maskStack?.hasActiveMask == true) || (maskStack == null && maskRef != null)

    fun effectiveMaskStack(): NodeMaskStack? =
        maskStack?.takeIf { !it.isEmpty } ?: MaskEngine.fromLegacyMaskReference(maskRef)

    fun floatParam(key: String, default: Float = 0f): Float {
        val v = (parameters[key] as? NodeParamValue.FloatValue)?.value
        return if (v != null && v.isFinite()) v else default
    }

    fun intParam(key: String, default: Int = 0): Int =
        (parameters[key] as? NodeParamValue.IntValue)?.value ?: default

    fun boolParam(key: String, default: Boolean = false): Boolean =
        (parameters[key] as? NodeParamValue.BoolValue)?.value ?: default

    fun stringParam(key: String, default: String = ""): String =
        (parameters[key] as? NodeParamValue.StringValue)?.value ?: default

    fun floatListParam(key: String): List<Float>? =
        (parameters[key] as? NodeParamValue.FloatListValue)?.values
}

/**
 * Named point-in-time checkpoint of an [EditGraph].
 */
data class EditSnapshot(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val graph: EditGraph
)

/**
 * Immutable, ordered, non-destructive edit graph representing the full processing stack
 * for a single photo asset.
 */
data class EditGraph(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val graphId: String = UUID.randomUUID().toString(),
    val sourceUri: String,
    val nodes: List<EditNode> = emptyList(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val activeLook: ActiveLookMetadata? = null,
    val layers: List<EditLayer> = emptyList()
) {
    fun findNode(nodeId: EditNodeId): EditNode? = nodes.firstOrNull { it.id == nodeId }

    fun indexOfNode(nodeId: EditNodeId): Int = nodes.indexOfFirst { it.id == nodeId }

    fun findLayer(layerId: String?): EditLayer? =
        if (layerId == null) null else layers.firstOrNull { it.id == layerId }

    fun sortedLayers(): List<EditLayer> = layers.sortedBy { it.order }

    fun canAddLayer(): Boolean = layers.size < EditLayer.MAX_LAYERS

    fun addLayer(layer: EditLayer): EditGraph {
        if (layers.size >= EditLayer.MAX_LAYERS) return this
        val clean = layer.sanitized()
        val existingIds = layers.map { it.id }.toSet()
        var uniqueId = clean.id
        var suffix = 2
        while (uniqueId in existingIds) {
            uniqueId = "${clean.id}_$suffix"
            suffix++
        }
        val ordered = EditLayer.normalizeOrder(layers + clean.copy(id = uniqueId, order = layers.size))
        return copy(layers = ordered, updatedAtMillis = System.currentTimeMillis())
    }

    fun updateLayer(layerId: String, transform: (EditLayer) -> EditLayer): EditGraph {
        var changed = false
        val updated = layers.map { layer ->
            if (layer.id == layerId) {
                val next = transform(layer).sanitized().copy(id = layer.id)
                if (next != layer) changed = true
                next
            } else {
                layer
            }
        }
        return if (changed) copy(layers = updated, updatedAtMillis = System.currentTimeMillis()) else this
    }

    fun renameLayer(layerId: String, newName: String): EditGraph {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return this
        return updateLayer(layerId) { it.copy(name = trimmed) }
    }

    fun toggleLayerVisibility(layerId: String): EditGraph =
        updateLayer(layerId) { it.copy(isVisible = !it.isVisible) }

    fun setLayerOpacity(layerId: String, opacity: Float): EditGraph =
        updateLayer(layerId) { layer ->
            val clean = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else layer.clampedOpacity
            layer.copy(opacity = clean)
        }

    fun toggleLayerInverted(layerId: String): EditGraph =
        updateLayer(layerId) { it.copy(inverted = !it.inverted) }

    fun setLayerMaskStack(layerId: String, maskStack: NodeMaskStack?): EditGraph =
        updateLayer(layerId) { layer ->
            layer.copy(maskStack = maskStack?.sanitized() ?: NodeMaskStack())
        }

    fun reorderLayers(fromIndex: Int, toIndex: Int): EditGraph {
        val sorted = sortedLayers().toMutableList()
        if (fromIndex !in sorted.indices || toIndex !in sorted.indices || fromIndex == toIndex) {
            return this
        }
        val moved = sorted.removeAt(fromIndex)
        sorted.add(toIndex, moved)
        val normalized = sorted.mapIndexed { idx, layer -> layer.copy(order = idx) }
        return copy(layers = normalized, updatedAtMillis = System.currentTimeMillis())
    }

    fun removeLayer(layerId: String): EditGraph {
        val remainingLayers = EditLayer.normalizeOrder(layers.filterNot { it.id == layerId })
        if (remainingLayers.size == layers.size) return this
        val remainingNodes = nodes.filterNot { it.layerId == layerId }
        return copy(
            layers = remainingLayers,
            nodes = remainingNodes,
            updatedAtMillis = System.currentTimeMillis()
        )
    }

    fun duplicateLayer(
        layerId: String,
        newLayerId: String = "layer_${UUID.randomUUID().toString().take(8)}",
        newName: String? = null
    ): EditGraph {
        val source = findLayer(layerId) ?: return this
        if (layers.size >= EditLayer.MAX_LAYERS) return this
        val existingIds = layers.map { it.id }.toSet()
        var uniqueId = newLayerId
        var suffix = 2
        while (uniqueId in existingIds) {
            uniqueId = "${newLayerId}_$suffix"
            suffix++
        }
        val copyName = (newName?.trim()?.takeIf { it.isNotEmpty() } ?: "${source.name} Copy")
            .take(EditLayer.MAX_NAME_LENGTH)
        val nextLayer = source.copy(
            id = uniqueId,
            name = copyName,
            order = source.order + 1
        )
        val orderedLayers = sortedLayers().toMutableList().apply {
            val insertIdx = indexOfFirst { it.id == layerId }.let { if (it >= 0) it + 1 else size }
            add(insertIdx, nextLayer)
        }.mapIndexed { idx, l -> l.copy(order = idx) }

        val copiedNodes = nodes
            .filter { it.layerId == layerId && !EditLayer.isGlobalOnly(it.kind) }
            .mapIndexed { idx, node ->
                node.copy(
                    id = EditNodeId("${node.id.value}_${uniqueId}_$idx"),
                    layerId = uniqueId
                )
            }
        return copy(
            layers = orderedLayers,
            nodes = nodes + copiedNodes,
            updatedAtMillis = System.currentTimeMillis()
        )
    }

    /**
     * Returns all nodes scoped to [layerId]. When [layerId] is `null`, returns all base
     * ("Photo") nodes plus any global-only nodes (Crop, Heal, AI Restore).
     */
    fun nodesForLayer(layerId: String?): List<EditNode> =
        if (layerId == null) {
            nodes.filter { it.layerId == null || EditLayer.isGlobalOnly(it.kind) }
        } else {
            nodes.filter { it.layerId == layerId && !EditLayer.isGlobalOnly(it.kind) }
        }

    /**
     * Canonical GPU/export execution order: base ("Photo") & global nodes first in list order,
     * followed by each common layer's nodes in ascending [EditLayer.order].
     */
    fun orderedNodesForExecution(): List<EditNode> {
        val ordered = if (layers.isEmpty()) {
            nodes
        } else {
            val validLayerIds = layers.map { it.id }.toSet()
            val baseNodes = nodes.filter {
                it.layerId == null || it.layerId !in validLayerIds || EditLayer.isGlobalOnly(it.kind)
            }
            ArrayList<EditNode>(nodes.size).apply {
                addAll(baseNodes)
                for (layer in sortedLayers()) {
                    for (node in nodes) {
                        if (node.layerId == layer.id && !EditLayer.isGlobalOnly(node.kind)) {
                            add(node)
                        }
                    }
                }
            }
        }
        var seenNonCrop = false
        var needsCropFirst = false
        for (node in ordered) {
            if (node.kind == EditNodeKind.CROP_TRANSFORM) {
                if (seenNonCrop) {
                    needsCropFirst = true
                    break
                }
            } else {
                seenNonCrop = true
            }
        }
        if (!needsCropFirst) return ordered
        val crops = ArrayList<EditNode>(1)
        val others = ArrayList<EditNode>(ordered.size)
        for (node in ordered) {
            if (node.kind == EditNodeKind.CROP_TRANSFORM) crops.add(node) else others.add(node)
        }
        return crops + others
    }

    fun findNodeOnLayer(kind: EditNodeKind, layerId: String?): EditNode? {
        val effectiveLayerId = if (EditLayer.isGlobalOnly(kind)) null else layerId
        return if (effectiveLayerId == null) {
            nodes.firstOrNull { it.kind == kind && (it.layerId == null || EditLayer.isGlobalOnly(it.kind)) }
        } else {
            nodes.firstOrNull { it.kind == kind && it.layerId == effectiveLayerId }
        }
    }

    fun ensureNodeOnLayer(
        kind: EditNodeKind,
        layerId: String?,
        nodeIdProvider: () -> EditNodeId = {
            EditNodeId("node_${kind.name.lowercase()}_${UUID.randomUUID().toString().take(8)}")
        }
    ): Pair<EditGraph, EditNodeId> {
        val effectiveLayerId = if (EditLayer.isGlobalOnly(kind)) null else layerId
        findNodeOnLayer(kind, effectiveLayerId)?.let { return this to it.id }
        val newId = nodeIdProvider()
        val newNode = defaultNodeForKind(kind, newId).copy(layerId = effectiveLayerId)
        return addNode(newNode) to newId
    }

    fun hasAdjustmentsOnLayer(layerId: String?): Boolean =
        nodesForLayer(layerId).any { node -> isNodeAdjusted(node) }

    fun hasActiveAdjustmentForKindOnLayer(kind: EditNodeKind, layerId: String?): Boolean {
        val node = findNodeOnLayer(kind, layerId) ?: return false
        return node.isEnabled && node.clampedOpacity > 0.001f && isNodeAdjusted(node)
    }

    fun addNode(node: EditNode, insertAtIndex: Int = nodes.size): EditGraph {
        val sanitizedNode = if (EditLayer.isGlobalOnly(node.kind) && node.layerId != null) {
            node.copy(layerId = null)
        } else {
            node
        }
        val idx = insertAtIndex.coerceIn(0, nodes.size)
        val mutable = nodes.toMutableList()
        mutable.add(idx, sanitizedNode)
        return copy(nodes = mutable, updatedAtMillis = System.currentTimeMillis())
    }

    fun updateNode(nodeId: EditNodeId, transform: (EditNode) -> EditNode): EditGraph {
        var changed = false
        val updated = nodes.map { node ->
            if (node.id == nodeId) {
                val next = transform(node)
                if (next != node) changed = true
                next
            } else {
                node
            }
        }
        return if (changed) copy(nodes = updated, updatedAtMillis = System.currentTimeMillis()) else this
    }

    fun updateParameter(nodeId: EditNodeId, key: String, value: NodeParamValue): EditGraph =
        updateNode(nodeId) { node ->
            val nextParams = node.parameters.toMutableMap().apply { put(key, value) }
            node.copy(parameters = nextParams)
        }

    fun toggleNodeEnabled(nodeId: EditNodeId): EditGraph =
        updateNode(nodeId) { node -> node.copy(isEnabled = !node.isEnabled) }

    fun setNodeOpacity(nodeId: EditNodeId, opacity: Float): EditGraph =
        updateNode(nodeId) { node ->
            val clean = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else node.clampedOpacity
            node.copy(opacity = clean)
        }

    fun setNodeBlendMode(nodeId: EditNodeId, blendMode: BlendMode): EditGraph =
        updateNode(nodeId) { node -> node.copy(blendMode = blendMode) }

    fun setNodeMask(nodeId: EditNodeId, maskRef: MaskReference?): EditGraph =
        updateNode(nodeId) { node -> node.copy(maskRef = maskRef) }

    fun setNodeMaskStack(nodeId: EditNodeId, maskStack: NodeMaskStack?): EditGraph =
        updateNode(nodeId) { node ->
            val clean = maskStack?.sanitized()?.takeIf { !it.isEmpty }
            node.copy(maskStack = clean, maskRef = if (clean != null) null else node.maskRef)
        }

    fun reorderNode(fromIndex: Int, toIndex: Int): EditGraph {
        if (fromIndex !in nodes.indices || toIndex !in nodes.indices || fromIndex == toIndex) {
            return this
        }
        val mutable = nodes.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        return copy(nodes = mutable, updatedAtMillis = System.currentTimeMillis())
    }

    fun removeNode(nodeId: EditNodeId): EditGraph {
        val filtered = nodes.filterNot { it.id == nodeId }
        return if (filtered.size == nodes.size) this else copy(
            nodes = filtered,
            updatedAtMillis = System.currentTimeMillis()
        )
    }

    fun resetNode(nodeId: EditNodeId): EditGraph =
        updateNode(nodeId) { node ->
            defaultNodeForKind(kind = node.kind, id = node.id).copy(layerId = node.layerId)
        }

    fun withActiveLook(look: ActiveLookMetadata?): EditGraph =
        copy(
            activeLook = look?.sanitized(),
            updatedAtMillis = System.currentTimeMillis()
        )

    fun resetAll(): EditGraph =
        copy(
            nodes = nodes
                .filter { it.layerId == null || EditLayer.isGlobalOnly(it.kind) }
                .map { defaultNodeForKind(kind = it.kind, id = it.id) },
            layers = emptyList(),
            activeLook = null,
            updatedAtMillis = System.currentTimeMillis()
        )

    fun hasActiveAdjustments(): Boolean =
        layers.isNotEmpty() || nodes.any { node ->
            if (!node.isEnabled || node.clampedOpacity <= 0.001f) return@any false
            isNodeAdjusted(node)
        }

    private fun isNodeAdjusted(node: EditNode): Boolean {
        val baseline = defaultNodeForKind(node.kind, node.id).copy(layerId = node.layerId)
        return node.parameters != baseline.parameters ||
            node.blendMode != BlendMode.NORMAL ||
            kotlin.math.abs(node.clampedOpacity - 1f) > 0.001f ||
            node.hasActiveMask
    }

    fun sceneToneRollOffAmount(fallbackEnabled: Boolean = true): Float {
        val expNode = nodes.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE && it.layerId == null }
            ?: nodes.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE }
            ?: return if (fallbackEnabled) 1f else 0f
        if (!expNode.isEnabled || expNode.clampedOpacity <= 0.001f) return 0f
        return expNode.floatParam(PARAM_SCENE_TONE_ROLLOFF, if (fallbackEnabled) 1f else 0f).coerceIn(0f, 1f)
    }

    fun toCompactJson(): String = PxeRecipeCodec.encode(graph = this, snapshots = emptyList(), pretty = false)

    companion object {
        const val CURRENT_SCHEMA_VERSION = 8

        // Standard parameter keys
        const val PARAM_EXPOSURE_EV = "exposureEv"
        const val PARAM_CONTRAST = "contrast"
        const val PARAM_HIGHLIGHTS = "highlights"
        const val PARAM_SHADOWS = "shadows"
        const val PARAM_WHITES = "whites"
        const val PARAM_BLACKS = "blacks"
        const val PARAM_SCENE_TONE_ROLLOFF = "sceneToneRollOff"
        const val PARAM_CURVE_MASTER = "curveMaster"
        const val PARAM_CURVE_RED = "curveRed"
        const val PARAM_CURVE_GREEN = "curveGreen"
        const val PARAM_CURVE_BLUE = "curveBlue"
        const val PARAM_LEVELS_IN_BLACK = "levelsInBlack"
        const val PARAM_LEVELS_IN_WHITE = "levelsInWhite"
        const val PARAM_LEVELS_GAMMA = "levelsGamma"
        const val PARAM_LEVELS_OUT_BLACK = "levelsOutBlack"
        const val PARAM_LEVELS_OUT_WHITE = "levelsOutWhite"
        const val PARAM_TEMPERATURE = "temperature"
        const val PARAM_TINT = "tint"
        const val PARAM_VIBRANCE = "vibrance"
        const val PARAM_SATURATION = "saturation"
        const val PARAM_GRADE_SHADOW_HUE = "gradeShadowHue"
        const val PARAM_GRADE_SHADOW_SAT = "gradeShadowSat"
        const val PARAM_GRADE_SHADOW_LUM = "gradeShadowLum"
        const val PARAM_GRADE_MID_HUE = "gradeMidHue"
        const val PARAM_GRADE_MID_SAT = "gradeMidSat"
        const val PARAM_GRADE_MID_LUM = "gradeMidLum"
        const val PARAM_GRADE_HIGH_HUE = "gradeHighHue"
        const val PARAM_GRADE_HIGH_SAT = "gradeHighSat"
        const val PARAM_GRADE_HIGH_LUM = "gradeHighLum"
        const val PARAM_GRADE_BALANCE = "gradeBalance"
        const val PARAM_HSL_BANDS = "hslBands"
        const val PARAM_CLARITY = "clarity"
        const val PARAM_STRUCTURE = "structure"
        const val PARAM_SHARPEN_AMOUNT = "sharpenAmount"
        const val PARAM_SHARPEN_RADIUS = "sharpenRadius"
        const val PARAM_HALO_CONTROL = "haloControl"
        const val PARAM_GRAIN_AMOUNT = "grainAmount"
        const val PARAM_GRAIN_SIZE = "grainSize"
        const val PARAM_GRAIN_ROUGHNESS = "grainRoughness"
        const val PARAM_GRAIN_SHADOW_WEIGHT = "grainShadowWeight"
        const val PARAM_GRAIN_MIDTONE_WEIGHT = "grainMidtoneWeight"
        const val PARAM_GRAIN_HIGHLIGHT_WEIGHT = "grainHighlightWeight"
        const val PARAM_GRAIN_SEED = "grainSeed"
        const val PARAM_DENOISE_LUMA = "denoiseLuma"
        const val PARAM_DENOISE_DETAIL = "denoiseDetail"
        const val PARAM_DENOISE_CHROMA = "denoiseChroma"
        const val PARAM_DENOISE_CHROMA_EDGE = "denoiseChromaEdge"
        const val PARAM_DEHAZE_STRENGTH = "dehazeStrength"
        const val PARAM_DEHAZE_DEPTH_PROTECT = "dehazeDepthProtect"
        const val PARAM_DEHAZE_HIGHLIGHT_ROLLOFF = "dehazeHighlightRollOff"
        const val PARAM_VIGNETTE_AMOUNT = "vignetteAmount"
        const val PARAM_VIGNETTE_MIDPOINT = "vignetteMidpoint"
        const val PARAM_VIGNETTE_ROUNDNESS = "vignetteRoundness"
        const val PARAM_VIGNETTE_FEATHER = "vignetteFeather"
        const val PARAM_VIGNETTE_HIGHLIGHT_PROTECT = "vignetteHighlightProtect"
        const val PARAM_BLOOM_INTENSITY = "bloomIntensity"
        const val PARAM_BLOOM_THRESHOLD = "bloomThreshold"
        const val PARAM_BLOOM_RADIUS = "bloomRadius"
        const val PARAM_BLOOM_WARMTH = "bloomWarmth"
        const val PARAM_HALATION_INTENSITY = "halationIntensity"
        const val PARAM_HALATION_THRESHOLD = "halationThreshold"
        const val PARAM_HALATION_SPREAD = "halationSpread"
        const val PARAM_HALATION_WARMTH = "halationWarmth"
        const val PARAM_CA_RED_CYAN = "caRedCyan"
        const val PARAM_CA_BLUE_YELLOW = "caBlueYellow"
        const val PARAM_CA_DEFRINGE = "caDefringe"
        const val PARAM_CA_AUTO_ENABLED = "caAutoEnabled"
        const val PARAM_OPTICS_PROFILE_ENABLED = "lensProfileEnabled"
        const val PARAM_OPTICS_AUTO_RED_CYAN = "opticsAutoRedCyan"
        const val PARAM_OPTICS_AUTO_BLUE_YELLOW = "opticsAutoBlueYellow"
        const val PARAM_OPTICS_AUTO_DEFRINGE = "opticsAutoDefringe"
        const val PARAM_OPTICS_PROFILE_DISTORTION = "opticsProfileDistortion"
        const val PARAM_OPTICS_PROFILE_VIGNETTE = "opticsProfileVignette"
        const val PARAM_OPTICS_PROFILE_CA_R = "opticsProfileCaR"
        const val PARAM_OPTICS_PROFILE_CA_B = "opticsProfileCaB"
        const val PARAM_OPTICS_PROFILE_ID = "opticsProfileId"
        const val PARAM_OPTICS_PROFILE_SOURCE = "opticsProfileSource"
        const val PARAM_OPTICS_PROFILE_LABEL = "opticsProfileLabel"
        const val PARAM_CROP_LEFT = "cropLeft"
        const val PARAM_CROP_TOP = "cropTop"
        const val PARAM_CROP_RIGHT = "cropRight"
        const val PARAM_CROP_BOTTOM = "cropBottom"
        const val PARAM_CROP_ASPECT_RATIO = "cropAspectRatio"
        const val PARAM_CROP_ASPECT_SWAPPED = "cropAspectSwapped"
        const val PARAM_ROTATION_TURNS = "rotationQuarterTurns"
        const val PARAM_FLIP_HORIZONTAL = "flipHorizontal"
        const val PARAM_FLIP_VERTICAL = "flipVertical"
        const val PARAM_STRAIGHTEN_DEG = "straightenDegrees"
        const val PARAM_PERSPECTIVE_V = "perspectiveVertical"
        const val PARAM_PERSPECTIVE_H = "perspectiveHorizontal"
        const val PARAM_PERSPECTIVE_SCALE = "perspectiveScale"
        const val PARAM_LENS_DISTORTION = "lensDistortion"
        const val PARAM_AUTO_CROP_FRAMING = "autoCropFraming"
        const val PARAM_COLOUR_WARMTH = "colourWarmth"
        const val PARAM_HEAL_STROKES = "healStrokes"
        const val PARAM_HEAL_BRUSH_RADIUS = "healBrushRadius"
        const val PARAM_HEAL_BRUSH_FEATHER = "healBrushFeather"
        const val PARAM_HEAL_BRUSH_OPACITY = "healBrushOpacity"
        const val PARAM_HEAL_MODE = "healMode"
        const val PARAM_SELECTIVE_POINTS = "selectivePoints"
        const val PARAM_AI_RESTORE_STRENGTH = "aiRestoreStrength"
        const val PARAM_AI_RESTORE_DEBLUR = "aiRestoreDeblur"
        const val PARAM_AI_RESTORE_DENOISE = "aiRestoreDenoise"
        const val PARAM_AI_RESTORE_DETAIL = "aiRestoreDetail"
        const val PARAM_AI_RESTORE_MODE = "aiRestoreMode"
        const val PARAM_AI_RESTORE_BYPASS = "aiRestoreBypass"
        const val PARAM_AI_RESTORE_BLEND = "aiRestoreBlend"
        const val PARAM_AI_RESTORE_SCALE = "aiRestoreScale"
        const val PARAM_AI_RESTORE_ASSET_KEY = "aiRestoreAssetKey"
        const val PARAM_AI_RESTORE_MODEL_SHA = "aiRestoreModelSha"
        const val PARAM_AI_RESTORE_ENGINE_LABEL = "aiRestoreEngineLabel"
        const val PARAM_AI_RESTORE_USED_ML = "aiRestoreUsedMl"
        const val PARAM_FRAME_ENABLED = "frameEnabled"
        const val PARAM_FRAME_STYLE = "frameStyle"
        const val PARAM_FRAME_BORDER_PCT = "frameBorderPct"
        const val PARAM_FRAME_PADDING_PCT = "framePaddingPct"
        const val PARAM_FRAME_CORNER_PCT = "frameCornerPct"
        const val PARAM_FRAME_PRIMARY_COLOR = "framePrimaryColor"
        const val PARAM_FRAME_SECONDARY_COLOR = "frameSecondaryColor"
        const val PARAM_FRAME_ASPECT_RATIO = "frameAspectRatio"
        const val PARAM_TEXT_ITEMS_JSON = "textItemsJson"
        const val PARAM_LENS_BLUR_AMOUNT = "lensBlurAmount"
        const val PARAM_LENS_BLUR_MODE = "lensBlurMode"
        const val PARAM_LENS_BLUR_CENTER_X = "lensBlurCenterX"
        const val PARAM_LENS_BLUR_CENTER_Y = "lensBlurCenterY"
        const val PARAM_LENS_BLUR_RADIUS = "lensBlurRadius"
        const val PARAM_LENS_BLUR_TRANSITION = "lensBlurTransition"
        const val PARAM_LENS_BLUR_ANGLE = "lensBlurAngle"
        const val PARAM_LENS_BLUR_BOKEH_BRIGHTNESS = "lensBlurBokehBrightness"
        const val PARAM_LENS_BLUR_SHAPE = "lensBlurShape"
        const val PARAM_LENS_BLUR_EDGE_SOFTNESS = "lensBlurEdgeSoftness"
        const val PARAM_MOTION_BLUR_MODE = "motionBlurMode"
        const val PARAM_MOTION_BLUR_STRENGTH = "motionBlurStrength"
        const val PARAM_MOTION_BLUR_DISTANCE = "motionBlurDistance"
        const val PARAM_MOTION_BLUR_ANGLE = "motionBlurAngle"
        const val PARAM_MOTION_BLUR_KEEP_SUBJECT = "motionBlurKeepSubject"
        const val PARAM_MOTION_BLUR_CENTER_X = "motionBlurCenterX"
        const val PARAM_MOTION_BLUR_CENTER_Y = "motionBlurCenterY"
        const val PARAM_STYLE_ID = "styleId"
        const val PARAM_STYLE_STRENGTH = "styleStrength"
        const val PARAM_STYLE_BRIGHTNESS = "styleBrightness"
        const val PARAM_STYLE_CONTRAST = "styleContrast"
        const val PARAM_STYLE_SATURATION = "styleSaturation"
        const val PARAM_STYLE_BLUR = "styleBlur"
        const val PARAM_STYLE_VIGNETTE = "styleVignette"
        const val PARAM_STYLE_SCRATCHES = "styleScratches"
        const val PARAM_STYLE_LIGHT_LEAKS = "styleLightLeaks"
        const val PARAM_STYLE_TEXTURE = "styleTexture"
        const val PARAM_STYLE_FADE = "styleFade"
        const val PARAM_STYLE_GRAIN = "styleGrain"
        const val PARAM_STYLE_GLOW = "styleGlow"
        const val PARAM_STYLE_WARMTH = "styleWarmth"
        const val PARAM_STYLE_SEED = "styleSeed"
        const val PARAM_TONAL_HIGH = "tonalHigh"
        const val PARAM_TONAL_MID = "tonalMid"
        const val PARAM_TONAL_LOW = "tonalLow"
        const val PARAM_TONAL_PROTECT_SHADOWS = "tonalProtectShadows"
        const val PARAM_TONAL_PROTECT_HIGHLIGHTS = "tonalProtectHighlights"
        const val PARAM_BRUSH_MODE = "brushAdjustMode"
        const val PARAM_BRUSH_STRENGTH_STEP = "brushAdjustStrengthStep"
        const val PARAM_BRUSH_RADIUS = "brushAdjustRadius"
        const val PARAM_BRUSH_SOFTNESS = "brushAdjustSoftness"
        const val PARAM_BRUSH_FLOW = "brushAdjustFlow"
        const val PARAM_BRUSH_SHOW_OVERLAY = "brushAdjustShowOverlay"
        const val PARAM_BRUSH_INVERTED = "brushAdjustInverted"
        const val PARAM_BRUSH_STROKES_JSON = "brushAdjustStrokesJson"
        const val PARAM_GRAIN_FILM_STYLE_ID = "grainFilmStyleId"
        const val PARAM_GRAIN_STYLE_STRENGTH = "grainStyleStrength"
        const val PARAM_DBL_ASSET_ID = "dblAssetId"
        const val PARAM_DBL_CENTER_X = "dblCenterX"
        const val PARAM_DBL_CENTER_Y = "dblCenterY"
        const val PARAM_DBL_SCALE = "dblScale"
        const val PARAM_DBL_ROTATION_DEG = "dblRotationDeg"
        const val PARAM_DBL_FLIP_H = "dblFlipH"
        const val PARAM_DBL_FIT_MODE = "dblFitMode"
        const val PARAM_DBL_BRIGHTNESS = "dblBrightness"
        const val PARAM_DBL_CONTRAST = "dblContrast"
        const val PARAM_DBL_SATURATION = "dblSaturation"
        const val PARAM_DBL_ASPECT = "dblAspect"
        const val PARAM_EXPAND_LEFT = "expandLeft"
        const val PARAM_EXPAND_TOP = "expandTop"
        const val PARAM_EXPAND_RIGHT = "expandRight"
        const val PARAM_EXPAND_BOTTOM = "expandBottom"
        const val PARAM_EXPAND_FILL_MODE = "expandFillMode"
        const val PARAM_EXPAND_USE_AVG_COLOR = "expandUseAvgColor"
        const val PARAM_EXPAND_COLOR_ARGB = "expandColorArgb"
        const val PARAM_EXPAND_SEED = "expandSeed"
        const val PARAM_PORTRAIT_SKIN_SMOOTH = "portraitSkinSmooth"
        const val PARAM_PORTRAIT_TEXTURE_KEEP = "portraitTextureKeep"
        const val PARAM_PORTRAIT_FACE_LIGHT = "portraitFaceLight"
        const val PARAM_PORTRAIT_SKIN_TONE = "portraitSkinTone"
        const val PARAM_PORTRAIT_EYE_CLARITY = "portraitEyeClarity"
        const val PARAM_PORTRAIT_EYE_BRIGHTEN = "portraitEyeBrighten"
        const val PARAM_PORTRAIT_TEETH_WHITE = "portraitTeethWhite"
        const val PARAM_PORTRAIT_SELECTED_FACE = "portraitSelectedFace"
        const val PARAM_PORTRAIT_FACES_DATA = "portraitFacesData"
        const val PARAM_PORTRAIT_USE_MANUAL = "portraitUseManual"
        const val PARAM_PORTRAIT_MANUAL_DATA = "portraitManualData"

        private val DEFAULT_CURVE_POINTS_FLAT: List<Float> = listOf(
            0.00f, 0.00f,
            0.25f, 0.25f,
            0.50f, 0.50f,
            0.75f, 0.75f,
            1.00f, 1.00f
        )

        private val DEFAULT_HSL_BANDS_FLAT: List<Float> = List(24) { 0f }

        fun defaultNodeForKind(kind: EditNodeKind, id: EditNodeId): EditNode = when (kind) {
            EditNodeKind.EXPOSURE_TONE -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_EXPOSURE_EV to NodeParamValue.FloatValue(0f),
                    PARAM_CONTRAST to NodeParamValue.FloatValue(0f),
                    PARAM_HIGHLIGHTS to NodeParamValue.FloatValue(0f),
                    PARAM_SHADOWS to NodeParamValue.FloatValue(0f),
                    PARAM_WHITES to NodeParamValue.FloatValue(0f),
                    PARAM_BLACKS to NodeParamValue.FloatValue(0f),
                    PARAM_SCENE_TONE_ROLLOFF to NodeParamValue.FloatValue(1f)
                )
            )
            EditNodeKind.CURVE -> EditNode(
                id = id,
                kind = kind,
                label = "Curves & Levels",
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_CURVE_MASTER to NodeParamValue.FloatListValue(DEFAULT_CURVE_POINTS_FLAT),
                    PARAM_CURVE_RED to NodeParamValue.FloatListValue(DEFAULT_CURVE_POINTS_FLAT),
                    PARAM_CURVE_GREEN to NodeParamValue.FloatListValue(DEFAULT_CURVE_POINTS_FLAT),
                    PARAM_CURVE_BLUE to NodeParamValue.FloatListValue(DEFAULT_CURVE_POINTS_FLAT),
                    PARAM_LEVELS_IN_BLACK to NodeParamValue.FloatValue(0f),
                    PARAM_LEVELS_IN_WHITE to NodeParamValue.FloatValue(1f),
                    PARAM_LEVELS_GAMMA to NodeParamValue.FloatValue(1f),
                    PARAM_LEVELS_OUT_BLACK to NodeParamValue.FloatValue(0f),
                    PARAM_LEVELS_OUT_WHITE to NodeParamValue.FloatValue(1f)
                )
            )
            EditNodeKind.WHITE_BALANCE -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_TEMPERATURE to NodeParamValue.FloatValue(0f),
                    PARAM_TINT to NodeParamValue.FloatValue(0f)
                )
            )
            EditNodeKind.COLOR_GRADE_LUT -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_VIBRANCE to NodeParamValue.FloatValue(0f),
                    PARAM_SATURATION to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_SHADOW_HUE to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_SHADOW_SAT to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_SHADOW_LUM to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_MID_HUE to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_MID_SAT to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_MID_LUM to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_HIGH_HUE to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_HIGH_SAT to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_HIGH_LUM to NodeParamValue.FloatValue(0f),
                    PARAM_GRADE_BALANCE to NodeParamValue.FloatValue(0f)
                )
            )
            EditNodeKind.HSL_MIXER -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_HSL_BANDS to NodeParamValue.FloatListValue(DEFAULT_HSL_BANDS_FLAT)
                )
            )
            EditNodeKind.VIGNETTE_OPTICS -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_VIGNETTE_AMOUNT to NodeParamValue.FloatValue(0f),
                    PARAM_VIGNETTE_MIDPOINT to NodeParamValue.FloatValue(0.50f),
                    PARAM_VIGNETTE_ROUNDNESS to NodeParamValue.FloatValue(0.50f),
                    PARAM_VIGNETTE_FEATHER to NodeParamValue.FloatValue(0.65f),
                    PARAM_VIGNETTE_HIGHLIGHT_PROTECT to NodeParamValue.FloatValue(0.50f)
                )
            )
            EditNodeKind.NOISE_REDUCTION -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_DENOISE_LUMA to NodeParamValue.FloatValue(0f),
                    PARAM_DENOISE_DETAIL to NodeParamValue.FloatValue(0.55f),
                    PARAM_DENOISE_CHROMA to NodeParamValue.FloatValue(0f),
                    PARAM_DENOISE_CHROMA_EDGE to NodeParamValue.FloatValue(0.60f)
                )
            )
            EditNodeKind.DEHAZE -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_DEHAZE_STRENGTH to NodeParamValue.FloatValue(0f),
                    PARAM_DEHAZE_DEPTH_PROTECT to NodeParamValue.FloatValue(0.50f),
                    PARAM_DEHAZE_HIGHLIGHT_ROLLOFF to NodeParamValue.FloatValue(0.65f)
                )
            )
            EditNodeKind.BLOOM_GLOW -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_BLOOM_INTENSITY to NodeParamValue.FloatValue(0f),
                    PARAM_BLOOM_THRESHOLD to NodeParamValue.FloatValue(0.65f),
                    PARAM_BLOOM_RADIUS to NodeParamValue.FloatValue(0.45f),
                    PARAM_BLOOM_WARMTH to NodeParamValue.FloatValue(0.15f)
                )
            )
            EditNodeKind.HALATION -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_HALATION_INTENSITY to NodeParamValue.FloatValue(0f),
                    PARAM_HALATION_THRESHOLD to NodeParamValue.FloatValue(0.72f),
                    PARAM_HALATION_SPREAD to NodeParamValue.FloatValue(0.50f),
                    PARAM_HALATION_WARMTH to NodeParamValue.FloatValue(0.65f)
                )
            )
            EditNodeKind.CHROMATIC_ABERRATION -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_CA_RED_CYAN to NodeParamValue.FloatValue(0f),
                    PARAM_CA_BLUE_YELLOW to NodeParamValue.FloatValue(0f),
                    PARAM_CA_DEFRINGE to NodeParamValue.FloatValue(0f),
                    PARAM_CA_AUTO_ENABLED to NodeParamValue.BoolValue(false),
                    PARAM_OPTICS_PROFILE_ENABLED to NodeParamValue.BoolValue(false)
                )
            )
            EditNodeKind.SHARPEN_DETAIL -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_CLARITY to NodeParamValue.FloatValue(0f),
                    PARAM_STRUCTURE to NodeParamValue.FloatValue(0f),
                    PARAM_SHARPEN_AMOUNT to NodeParamValue.FloatValue(0f),
                    PARAM_SHARPEN_RADIUS to NodeParamValue.FloatValue(1.2f),
                    PARAM_HALO_CONTROL to NodeParamValue.FloatValue(0.55f)
                )
            )
            EditNodeKind.FILM_GRAIN -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_GRAIN_AMOUNT to NodeParamValue.FloatValue(0f),
                    PARAM_GRAIN_SIZE to NodeParamValue.FloatValue(1.25f),
                    PARAM_GRAIN_ROUGHNESS to NodeParamValue.FloatValue(0.45f),
                    PARAM_GRAIN_SHADOW_WEIGHT to NodeParamValue.FloatValue(0.65f),
                    PARAM_GRAIN_MIDTONE_WEIGHT to NodeParamValue.FloatValue(1.0f),
                    PARAM_GRAIN_HIGHLIGHT_WEIGHT to NodeParamValue.FloatValue(0.35f),
                    PARAM_GRAIN_SEED to NodeParamValue.IntValue(137)
                )
            )
            EditNodeKind.CROP_TRANSFORM -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_CROP_LEFT to NodeParamValue.FloatValue(0f),
                    PARAM_CROP_TOP to NodeParamValue.FloatValue(0f),
                    PARAM_CROP_RIGHT to NodeParamValue.FloatValue(1f),
                    PARAM_CROP_BOTTOM to NodeParamValue.FloatValue(1f),
                    PARAM_CROP_ASPECT_RATIO to NodeParamValue.StringValue("FREE"),
                    PARAM_CROP_ASPECT_SWAPPED to NodeParamValue.BoolValue(false),
                    PARAM_ROTATION_TURNS to NodeParamValue.IntValue(0),
                    PARAM_FLIP_HORIZONTAL to NodeParamValue.BoolValue(false),
                    PARAM_FLIP_VERTICAL to NodeParamValue.BoolValue(false),
                    PARAM_STRAIGHTEN_DEG to NodeParamValue.FloatValue(0f),
                    PARAM_PERSPECTIVE_V to NodeParamValue.FloatValue(0f),
                    PARAM_PERSPECTIVE_H to NodeParamValue.FloatValue(0f),
                    PARAM_PERSPECTIVE_SCALE to NodeParamValue.FloatValue(1f),
                    PARAM_LENS_DISTORTION to NodeParamValue.FloatValue(0f),
                    PARAM_AUTO_CROP_FRAMING to NodeParamValue.BoolValue(true)
                )
            )
            EditNodeKind.HEAL_RETOUCH -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_HEAL_STROKES to NodeParamValue.FloatListValue(emptyList()),
                    PARAM_HEAL_BRUSH_RADIUS to NodeParamValue.FloatValue(0.032f),
                    PARAM_HEAL_BRUSH_FEATHER to NodeParamValue.FloatValue(0.65f),
                    PARAM_HEAL_BRUSH_OPACITY to NodeParamValue.FloatValue(1.0f),
                    PARAM_HEAL_MODE to NodeParamValue.StringValue("HEAL")
                )
            )
            EditNodeKind.SELECTIVE_POINTS -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_SELECTIVE_POINTS to NodeParamValue.FloatListValue(emptyList())
                )
            )
            EditNodeKind.AI_RESTORE -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_AI_RESTORE_STRENGTH to NodeParamValue.FloatValue(0f),
                    PARAM_AI_RESTORE_DEBLUR to NodeParamValue.FloatValue(0.50f),
                    PARAM_AI_RESTORE_DENOISE to NodeParamValue.FloatValue(0.55f),
                    PARAM_AI_RESTORE_DETAIL to NodeParamValue.FloatValue(0.65f),
                    PARAM_AI_RESTORE_MODE to NodeParamValue.StringValue("BALANCED"),
                    PARAM_AI_RESTORE_BYPASS to NodeParamValue.BoolValue(false),
                    PARAM_AI_RESTORE_BLEND to NodeParamValue.FloatValue(1.0f),
                    PARAM_AI_RESTORE_SCALE to NodeParamValue.IntValue(1),
                    PARAM_AI_RESTORE_ASSET_KEY to NodeParamValue.StringValue(""),
                    PARAM_AI_RESTORE_MODEL_SHA to NodeParamValue.StringValue(""),
                    PARAM_AI_RESTORE_ENGINE_LABEL to NodeParamValue.StringValue(""),
                    PARAM_AI_RESTORE_USED_ML to NodeParamValue.BoolValue(false)
                )
            )
            EditNodeKind.FRAME_BORDER -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_FRAME_ENABLED to NodeParamValue.BoolValue(false),
                    PARAM_FRAME_STYLE to NodeParamValue.StringValue("SOLID_WHITE"),
                    PARAM_FRAME_BORDER_PCT to NodeParamValue.FloatValue(0.06f),
                    PARAM_FRAME_PADDING_PCT to NodeParamValue.FloatValue(0f),
                    PARAM_FRAME_CORNER_PCT to NodeParamValue.FloatValue(0f),
                    PARAM_FRAME_PRIMARY_COLOR to NodeParamValue.StringValue("#FFFFFFFF"),
                    PARAM_FRAME_SECONDARY_COLOR to NodeParamValue.StringValue("#FFE6E6E6"),
                    PARAM_FRAME_ASPECT_RATIO to NodeParamValue.StringValue("ORIGINAL")
                )
            )
            EditNodeKind.TEXT_OVERLAY -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_TEXT_ITEMS_JSON to NodeParamValue.StringValue("[]")
                )
            )
            EditNodeKind.LENS_BLUR -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_LENS_BLUR_AMOUNT to NodeParamValue.FloatValue(0f),
                    PARAM_LENS_BLUR_MODE to NodeParamValue.StringValue("RADIAL"),
                    PARAM_LENS_BLUR_CENTER_X to NodeParamValue.FloatValue(0.5f),
                    PARAM_LENS_BLUR_CENTER_Y to NodeParamValue.FloatValue(0.5f),
                    PARAM_LENS_BLUR_RADIUS to NodeParamValue.FloatValue(0.28f),
                    PARAM_LENS_BLUR_TRANSITION to NodeParamValue.FloatValue(0.22f),
                    PARAM_LENS_BLUR_ANGLE to NodeParamValue.FloatValue(0f),
                    PARAM_LENS_BLUR_BOKEH_BRIGHTNESS to NodeParamValue.FloatValue(0.2f),
                    PARAM_LENS_BLUR_SHAPE to NodeParamValue.StringValue("CIRCLE"),
                    PARAM_LENS_BLUR_EDGE_SOFTNESS to NodeParamValue.FloatValue(0.5f)
                )
            )
            EditNodeKind.MOTION_BLUR -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_MOTION_BLUR_MODE to NodeParamValue.StringValue("LINEAR"),
                    PARAM_MOTION_BLUR_STRENGTH to NodeParamValue.FloatValue(0f),
                    PARAM_MOTION_BLUR_DISTANCE to NodeParamValue.FloatValue(0.04f),
                    PARAM_MOTION_BLUR_ANGLE to NodeParamValue.FloatValue(0f),
                    PARAM_MOTION_BLUR_KEEP_SUBJECT to NodeParamValue.BoolValue(false),
                    PARAM_MOTION_BLUR_CENTER_X to NodeParamValue.FloatValue(0.5f),
                    PARAM_MOTION_BLUR_CENTER_Y to NodeParamValue.FloatValue(0.5f)
                )
            )
            EditNodeKind.COLOUR -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_SATURATION to NodeParamValue.FloatValue(0f),
                    PARAM_VIBRANCE to NodeParamValue.FloatValue(0f),
                    PARAM_COLOUR_WARMTH to NodeParamValue.FloatValue(0f)
                )
            )
            EditNodeKind.DRAMA -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_STYLE_ID to NodeParamValue.StringValue("drama_1"),
                    PARAM_STYLE_STRENGTH to NodeParamValue.FloatValue(0.6f),
                    PARAM_STYLE_SATURATION to NodeParamValue.FloatValue(0f)
                )
            )
            EditNodeKind.VINTAGE -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_STYLE_ID to NodeParamValue.StringValue("vintage_01"),
                    PARAM_STYLE_BRIGHTNESS to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_SATURATION to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_STRENGTH to NodeParamValue.FloatValue(0.65f),
                    PARAM_STYLE_BLUR to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_VIGNETTE to NodeParamValue.FloatValue(0.25f)
                )
            )
            EditNodeKind.RETRO_LUX -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_STYLE_ID to NodeParamValue.StringValue("retro_01"),
                    PARAM_STYLE_BRIGHTNESS to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_CONTRAST to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_SATURATION to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_STRENGTH to NodeParamValue.FloatValue(0.65f),
                    PARAM_STYLE_SCRATCHES to NodeParamValue.FloatValue(0.15f),
                    PARAM_STYLE_LIGHT_LEAKS to NodeParamValue.FloatValue(0.2f),
                    PARAM_STYLE_SEED to NodeParamValue.IntValue(1337)
                )
            )
            EditNodeKind.GRUNGE -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_STYLE_ID to NodeParamValue.StringValue("grunge_01"),
                    PARAM_STYLE_BRIGHTNESS to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_CONTRAST to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_SATURATION to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_STRENGTH to NodeParamValue.FloatValue(0.65f),
                    PARAM_STYLE_TEXTURE to NodeParamValue.FloatValue(0.35f),
                    PARAM_STYLE_SEED to NodeParamValue.IntValue(1337)
                )
            )
            EditNodeKind.NOIR -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_STYLE_ID to NodeParamValue.StringValue("noir_01"),
                    PARAM_STYLE_BRIGHTNESS to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_STRENGTH to NodeParamValue.FloatValue(0.75f),
                    PARAM_STYLE_FADE to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_GRAIN to NodeParamValue.FloatValue(0.15f),
                    PARAM_STYLE_SEED to NodeParamValue.IntValue(1337)
                )
            )
            EditNodeKind.GLAMOUR_GLOW -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_STYLE_ID to NodeParamValue.StringValue("glow_01"),
                    PARAM_STYLE_GLOW to NodeParamValue.FloatValue(0.5f),
                    PARAM_STYLE_SATURATION to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_WARMTH to NodeParamValue.FloatValue(0f)
                )
            )
            EditNodeKind.BLACK_WHITE -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_STYLE_ID to NodeParamValue.StringValue("bw_neutral"),
                    PARAM_STYLE_BRIGHTNESS to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_CONTRAST to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_GRAIN to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_SEED to NodeParamValue.IntValue(1337)
                )
            )
            EditNodeKind.TONAL_CONTRAST -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_TONAL_HIGH to NodeParamValue.FloatValue(0f),
                    PARAM_TONAL_MID to NodeParamValue.FloatValue(0f),
                    PARAM_TONAL_LOW to NodeParamValue.FloatValue(0f),
                    PARAM_TONAL_PROTECT_SHADOWS to NodeParamValue.FloatValue(0.2f),
                    PARAM_TONAL_PROTECT_HIGHLIGHTS to NodeParamValue.FloatValue(0.2f)
                )
            )
            EditNodeKind.BRUSH_ADJUST -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_BRUSH_MODE to NodeParamValue.StringValue("dodge_burn"),
                    PARAM_BRUSH_STRENGTH_STEP to NodeParamValue.IntValue(5),
                    PARAM_BRUSH_RADIUS to NodeParamValue.FloatValue(0.06f),
                    PARAM_BRUSH_SOFTNESS to NodeParamValue.FloatValue(0.5f),
                    PARAM_BRUSH_FLOW to NodeParamValue.FloatValue(0.85f),
                    PARAM_BRUSH_SHOW_OVERLAY to NodeParamValue.BoolValue(false),
                    PARAM_BRUSH_INVERTED to NodeParamValue.BoolValue(false),
                    PARAM_BRUSH_STROKES_JSON to NodeParamValue.StringValue("[]")
                )
            )
            EditNodeKind.HDR_SCAPE -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_STYLE_ID to NodeParamValue.StringValue("hdr_natural"),
                    PARAM_STYLE_STRENGTH to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_BRIGHTNESS to NodeParamValue.FloatValue(0f),
                    PARAM_STYLE_SATURATION to NodeParamValue.FloatValue(0f)
                )
            )
            EditNodeKind.DOUBLE_EXPOSURE -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 0.7f,
                blendMode = BlendMode.SCREEN,
                parameters = mapOf(
                    PARAM_DBL_ASSET_ID to NodeParamValue.StringValue(""),
                    PARAM_DBL_CENTER_X to NodeParamValue.FloatValue(0.5f),
                    PARAM_DBL_CENTER_Y to NodeParamValue.FloatValue(0.5f),
                    PARAM_DBL_SCALE to NodeParamValue.FloatValue(1.0f),
                    PARAM_DBL_ROTATION_DEG to NodeParamValue.FloatValue(0f),
                    PARAM_DBL_FLIP_H to NodeParamValue.BoolValue(false),
                    PARAM_DBL_FIT_MODE to NodeParamValue.StringValue("fill"),
                    PARAM_DBL_BRIGHTNESS to NodeParamValue.FloatValue(0f),
                    PARAM_DBL_CONTRAST to NodeParamValue.FloatValue(0f),
                    PARAM_DBL_SATURATION to NodeParamValue.FloatValue(0f),
                    PARAM_DBL_ASPECT to NodeParamValue.FloatValue(1f)
                )
            )
            EditNodeKind.CANVAS_EXPAND -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                parameters = mapOf(
                    PARAM_EXPAND_LEFT to NodeParamValue.FloatValue(0f),
                    PARAM_EXPAND_TOP to NodeParamValue.FloatValue(0f),
                    PARAM_EXPAND_RIGHT to NodeParamValue.FloatValue(0f),
                    PARAM_EXPAND_BOTTOM to NodeParamValue.FloatValue(0f),
                    PARAM_EXPAND_FILL_MODE to NodeParamValue.StringValue("smart"),
                    PARAM_EXPAND_USE_AVG_COLOR to NodeParamValue.BoolValue(true),
                    PARAM_EXPAND_COLOR_ARGB to NodeParamValue.IntValue(0xFF141418.toInt()),
                    PARAM_EXPAND_SEED to NodeParamValue.IntValue(42071)
                )
            )
            EditNodeKind.PORTRAIT_RETOUCH -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    PARAM_STYLE_ID to NodeParamValue.StringValue("portrait_natural"),
                    PARAM_PORTRAIT_SKIN_SMOOTH to NodeParamValue.FloatValue(0f),
                    PARAM_PORTRAIT_TEXTURE_KEEP to NodeParamValue.FloatValue(0.5f),
                    PARAM_PORTRAIT_FACE_LIGHT to NodeParamValue.FloatValue(0f),
                    PARAM_PORTRAIT_SKIN_TONE to NodeParamValue.FloatValue(0f),
                    PARAM_PORTRAIT_EYE_CLARITY to NodeParamValue.FloatValue(0f),
                    PARAM_PORTRAIT_EYE_BRIGHTEN to NodeParamValue.FloatValue(0f),
                    PARAM_PORTRAIT_TEETH_WHITE to NodeParamValue.FloatValue(0f),
                    PARAM_PORTRAIT_SELECTED_FACE to NodeParamValue.IntValue(-1),
                    PARAM_PORTRAIT_FACES_DATA to NodeParamValue.StringValue(""),
                    PARAM_PORTRAIT_USE_MANUAL to NodeParamValue.BoolValue(false),
                    PARAM_PORTRAIT_MANUAL_DATA to NodeParamValue.StringValue("")
                )
            )
            else -> EditNode(
                id = id,
                kind = kind,
                label = kind.displayName,
                isEnabled = true,
                opacity = 1f,
                blendMode = BlendMode.NORMAL
            )
        }

        fun defaultStudioGraph(sourceUri: String): EditGraph = EditGraph(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            sourceUri = sourceUri,
            nodes = listOf(
                defaultNodeForKind(EditNodeKind.EXPOSURE_TONE, EditNodeId("node_exposure")),
                defaultNodeForKind(EditNodeKind.CURVE, EditNodeId("node_tone_curve")),
                defaultNodeForKind(EditNodeKind.WHITE_BALANCE, EditNodeId("node_white_balance")),
                defaultNodeForKind(EditNodeKind.COLOR_GRADE_LUT, EditNodeId("node_color_grade")),
                defaultNodeForKind(EditNodeKind.HSL_MIXER, EditNodeId("node_hsl_mixer")),
                defaultNodeForKind(EditNodeKind.VIGNETTE_OPTICS, EditNodeId("node_vignette"))
            )
        )
    }
}

typealias EditGraphSnapshot = EditGraph

interface EditPipelinePort {
    val activeGraph: EditGraph?
    fun attachSource(sourceUri: String)
    fun detach()
}
