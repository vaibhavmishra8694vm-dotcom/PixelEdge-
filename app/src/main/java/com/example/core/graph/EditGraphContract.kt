package com.example.core.graph

import java.util.UUID

@JvmInline
value class EditNodeId(val value: String)

enum class EditNodeKind(val displayName: String) {
    SOURCE_INPUT("Source Input"),
    EXPOSURE_TONE("Tune Image"),
    WHITE_BALANCE("White Balance"),
    COLOR_GRADE_LUT("Color Grade"),
    HSL_MIXER("HSL Color"),
    CURVE("Curves & Levels"),
    SHARPEN_DETAIL("Detail & Clarity"),
    VIGNETTE_OPTICS("Vignette"),
    CROP_TRANSFORM("Crop & Transform"),
    ML_MASK_REFINEMENT("Mask Refinement")
}

enum class BlendMode(val displayName: String, val shaderId: Int) {
    NORMAL("Normal", 0),
    MULTIPLY("Multiply", 1),
    SCREEN("Screen", 2),
    OVERLAY("Overlay", 3),
    SOFT_LIGHT("Soft Light", 4),
    LUMINOSITY("Luminosity", 5),
    COLOR("Color", 6)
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
    val parameters: Map<String, NodeParamValue> = emptyMap()
) {
    val clampedOpacity: Float
        get() = opacity.coerceIn(0f, 1f)

    fun floatParam(key: String, default: Float = 0f): Float =
        (parameters[key] as? NodeParamValue.FloatValue)?.value ?: default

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
    val updatedAtMillis: Long = System.currentTimeMillis()
) {
    fun findNode(nodeId: EditNodeId): EditNode? = nodes.firstOrNull { it.id == nodeId }

    fun indexOfNode(nodeId: EditNodeId): Int = nodes.indexOfFirst { it.id == nodeId }

    fun addNode(node: EditNode, insertAtIndex: Int = nodes.size): EditGraph {
        val idx = insertAtIndex.coerceIn(0, nodes.size)
        val mutable = nodes.toMutableList()
        mutable.add(idx, node)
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
        updateNode(nodeId) { node -> node.copy(opacity = opacity.coerceIn(0f, 1f)) }

    fun setNodeBlendMode(nodeId: EditNodeId, blendMode: BlendMode): EditGraph =
        updateNode(nodeId) { node -> node.copy(blendMode = blendMode) }

    fun setNodeMask(nodeId: EditNodeId, maskRef: MaskReference?): EditGraph =
        updateNode(nodeId) { node -> node.copy(maskRef = maskRef) }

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
            defaultNodeForKind(kind = node.kind, id = node.id)
        }

    fun resetAll(): EditGraph =
        copy(
            nodes = nodes.map { defaultNodeForKind(kind = it.kind, id = it.id) },
            updatedAtMillis = System.currentTimeMillis()
        )

    fun hasActiveAdjustments(): Boolean = nodes.any { node ->
        if (!node.isEnabled || node.clampedOpacity <= 0.001f) return@any false
        val baseline = defaultNodeForKind(node.kind, node.id)
        node.parameters != baseline.parameters || node.blendMode != BlendMode.NORMAL
    }

    fun toCompactJson(): String = PxeRecipeCodec.encode(graph = this, snapshots = emptyList(), pretty = false)

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        // Standard parameter keys
        const val PARAM_EXPOSURE_EV = "exposureEv"
        const val PARAM_CONTRAST = "contrast"
        const val PARAM_HIGHLIGHTS = "highlights"
        const val PARAM_SHADOWS = "shadows"
        const val PARAM_WHITES = "whites"
        const val PARAM_BLACKS = "blacks"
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
        const val PARAM_VIGNETTE_AMOUNT = "vignetteAmount"
        const val PARAM_VIGNETTE_FEATHER = "vignetteFeather"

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
                    PARAM_BLACKS to NodeParamValue.FloatValue(0f)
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
                    PARAM_VIGNETTE_FEATHER to NodeParamValue.FloatValue(0.65f)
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
                    PARAM_CLARITY to NodeParamValue.FloatValue(0f)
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
