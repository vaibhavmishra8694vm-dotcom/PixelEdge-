package com.example.core.gpu

import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.GraphDirtyDiff
import kotlin.math.abs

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

    private fun compileNode(node: EditNode, cumulativeFp: Long): CompiledGpuNode? {
        return when (node.kind) {
            EditNodeKind.EXPOSURE_TONE -> {
                val ev = node.floatParam(EditGraph.PARAM_EXPOSURE_EV, 0f).coerceIn(-4f, 4f)
                val contrast = node.floatParam(EditGraph.PARAM_CONTRAST, 0f).coerceIn(-1f, 1f)
                val highlights = node.floatParam(EditGraph.PARAM_HIGHLIGHTS, 0f).coerceIn(-1f, 1f)
                val shadows = node.floatParam(EditGraph.PARAM_SHADOWS, 0f).coerceIn(-1f, 1f)
                if (isAllZero(ev, contrast, highlights, shadows) && node.blendMode.shaderId == 0) {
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
                    cumulativeFingerprint = cumulativeFp
                )
            }
            EditNodeKind.COLOR_GRADE_LUT -> {
                val vibrance = node.floatParam(EditGraph.PARAM_VIBRANCE, 0f).coerceIn(-1f, 1f)
                val saturation = node.floatParam(EditGraph.PARAM_SATURATION, 0f).coerceIn(-1f, 1f)
                if (isAllZero(vibrance, saturation) && node.blendMode.shaderId == 0) {
                    return null
                }
                CompiledGpuNode(
                    nodeId = node.id,
                    shaderKindId = SHADER_KIND_COLOR_GRADE,
                    opacity = node.clampedOpacity,
                    blendModeId = node.blendMode.shaderId,
                    p0 = vibrance,
                    p1 = saturation,
                    p2 = 0f,
                    p3 = 0f,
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
                    cumulativeFingerprint = cumulativeFp
                )
            }
            else -> null
        }
    }

    private fun isAllZero(vararg values: Float): Boolean =
        values.all { abs(it) < 0.0005f }
}
