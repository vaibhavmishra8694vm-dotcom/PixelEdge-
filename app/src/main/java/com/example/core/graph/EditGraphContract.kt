package com.example.core.graph

@JvmInline
value class EditNodeId(val value: String)

enum class EditNodeKind {
    SOURCE_INPUT,
    EXPOSURE_TONE,
    WHITE_BALANCE,
    COLOR_GRADE_LUT,
    CURVE,
    SHARPEN_DETAIL,
    CROP_TRANSFORM,
    ML_MASK_REFINEMENT
}

sealed interface NodeParamValue {
    data class FloatValue(val value: Float) : NodeParamValue
    data class IntValue(val value: Int) : NodeParamValue
    data class BoolValue(val value: Boolean) : NodeParamValue
    data class StringValue(val value: String) : NodeParamValue
}

data class EditNode(
    val id: EditNodeId,
    val kind: EditNodeKind,
    val enabled: Boolean = true,
    val parameters: Map<String, NodeParamValue> = emptyMap()
)

data class EditGraphSnapshot(
    val schemaVersion: Int = 1,
    val sourceUri: String,
    val nodes: List<EditNode> = emptyList()
) {
    fun toCompactJson(): String {
        val escapedUri = sourceUri.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{"schemaVersion":$schemaVersion,"sourceUri":"$escapedUri","nodeCount":${nodes.size}}"""
    }
}

interface EditPipelinePort {
    val activeGraph: EditGraphSnapshot?
    fun attachSource(sourceUri: String)
    fun detach()
}
