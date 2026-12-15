package com.example.ui.editor

import androidx.lifecycle.SavedStateHandle
import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeId
import com.example.core.graph.PxeRecipeCodec

/**
 * Encapsulates SavedStateHandle persistence for process-death and configuration-change
 * restoration of the active edit graph, selected tool/parameter, interaction mode, and viewport.
 */
internal class EditorSavedStateStore(
    private val handle: SavedStateHandle
) {
    fun hasSavedGraph(): Boolean = handle.get<String>(KEY_ACTIVE_PXE_JSON) != null

    fun restoreGraph(): EditGraph? {
        val raw = handle.get<String>(KEY_ACTIVE_PXE_JSON) ?: return null
        return (PxeRecipeCodec.decode(raw) as? AppResult.Success)?.data?.graph
    }

    fun saveGraphAndCompare(graph: EditGraph, showBeforeOriginal: Boolean) {
        handle[KEY_ACTIVE_PXE_JSON] = graph.toCompactJson()
        handle[KEY_BEFORE_AFTER] = showBeforeOriginal
    }

    fun restoreBeforeAfter(): Boolean = handle.get<Boolean>(KEY_BEFORE_AFTER) ?: false

    fun restoreSelectedNodeId(graph: EditGraph): EditNodeId? =
        handle.get<String>(KEY_SELECTED_NODE_ID)
            ?.let { EditNodeId(it) }
            ?.takeIf { graph.findNode(it) != null }
            ?: graph.nodes.firstOrNull()?.id

    fun saveSelectedNode(nodeId: EditNodeId?, paramIndex: Int) {
        handle[KEY_SELECTED_NODE_ID] = nodeId?.value
        handle[KEY_SELECTED_PARAM_INDEX] = paramIndex
    }

    fun restoreSelectedParamIndex(graph: EditGraph, nodeId: EditNodeId?): Int =
        clampParamIndex(graph, nodeId, handle.get<Int>(KEY_SELECTED_PARAM_INDEX) ?: 0)

    fun saveSelectedParamIndex(paramIndex: Int) {
        handle[KEY_SELECTED_PARAM_INDEX] = paramIndex
    }

    fun restoreInteractionMode(): EditorInteractionMode =
        handle.get<String>(KEY_INTERACTION_MODE)
            ?.let { raw -> runCatching { EditorInteractionMode.valueOf(raw) }.getOrNull() }
            ?: EditorInteractionMode.TUNE

    fun saveInteractionMode(mode: EditorInteractionMode) {
        handle[KEY_INTERACTION_MODE] = mode.name
    }

    fun restoreViewport(): CanvasViewportState = CanvasViewportState(
        scale = (handle.get<Float>(KEY_VIEWPORT_SCALE) ?: 1f)
            .coerceIn(EditorGestureEngine.MIN_ZOOM, EditorGestureEngine.MAX_ZOOM),
        panX = handle.get<Float>(KEY_VIEWPORT_PAN_X) ?: 0f,
        panY = handle.get<Float>(KEY_VIEWPORT_PAN_Y) ?: 0f
    )

    fun saveViewport(viewport: CanvasViewportState) {
        handle[KEY_VIEWPORT_SCALE] = viewport.scale
        handle[KEY_VIEWPORT_PAN_X] = viewport.panX
        handle[KEY_VIEWPORT_PAN_Y] = viewport.panY
    }

    fun clampParamIndex(graph: EditGraph, nodeId: EditNodeId?, requestedIndex: Int): Int {
        val node = graph.findNode(nodeId ?: EditNodeId("")) ?: graph.nodes.firstOrNull() ?: return 0
        val count = EditorGestureEngine.paramsForNode(node).size
        return requestedIndex.coerceIn(0, (count - 1).coerceAtLeast(0))
    }

    companion object {
        private const val KEY_ACTIVE_PXE_JSON = "editor_active_pxe_json"
        private const val KEY_BEFORE_AFTER = "editor_before_after_original"
        private const val KEY_SELECTED_NODE_ID = "editor_selected_node_id"
        private const val KEY_SELECTED_PARAM_INDEX = "editor_selected_param_index"
        private const val KEY_INTERACTION_MODE = "editor_interaction_mode"
        private const val KEY_VIEWPORT_SCALE = "editor_viewport_scale"
        private const val KEY_VIEWPORT_PAN_X = "editor_viewport_pan_x"
        private const val KEY_VIEWPORT_PAN_Y = "editor_viewport_pan_y"
    }
}
