package com.example.core.graph

import kotlin.math.abs

/**
 * Pure, non-destructive migration helpers for older PixelEdge `.pxe` graphs (schema v1..v5).
 */
object EditGraphMigration {

    /**
     * Safely migrates non-zero `saturation` and `vibrance` parameters stored on a legacy
     * `COLOR_GRADE_LUT` node into a dedicated `COLOUR` node on the same layer, zeroing them
     * out on the `COLOR_GRADE_LUT` node to prevent double-application.
     *
     * Old recipes that are decoded without invoking migration continue to render identically
     * because `applyColorGrade` still honors its own saturation/vibrance fields when non-zero.
     */
    fun migrateColorControlsToColourNode(graph: EditGraph): EditGraph {
        var next = graph
        val candidates = graph.nodes.filter { node ->
            node.kind == EditNodeKind.COLOR_GRADE_LUT &&
                (abs(node.floatParam(EditGraph.PARAM_SATURATION, 0f)) > 0.0005f ||
                    abs(node.floatParam(EditGraph.PARAM_VIBRANCE, 0f)) > 0.0005f)
        }
        for (gradeNode in candidates) {
            val sat = gradeNode.floatParam(EditGraph.PARAM_SATURATION, 0f)
            val vib = gradeNode.floatParam(EditGraph.PARAM_VIBRANCE, 0f)
            val existingColour = next.findNodeOnLayer(EditNodeKind.COLOUR, gradeNode.layerId)
            if (existingColour == null) {
                val (withColour, colourId) = next.ensureNodeOnLayer(EditNodeKind.COLOUR, gradeNode.layerId)
                next = withColour
                    .updateParameter(colourId, EditGraph.PARAM_SATURATION, NodeParamValue.FloatValue(sat))
                    .updateParameter(colourId, EditGraph.PARAM_VIBRANCE, NodeParamValue.FloatValue(vib))
                    .updateNode(gradeNode.id) { n ->
                        val updatedParams = n.parameters.toMutableMap().apply {
                            put(EditGraph.PARAM_SATURATION, NodeParamValue.FloatValue(0f))
                            put(EditGraph.PARAM_VIBRANCE, NodeParamValue.FloatValue(0f))
                        }
                        n.copy(parameters = updatedParams)
                    }
            }
        }
        return next
    }
}
