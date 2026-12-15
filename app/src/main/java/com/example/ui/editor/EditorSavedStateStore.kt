package com.example.ui.editor

import androidx.lifecycle.SavedStateHandle
import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeId
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.HslBand

/**
 * Encapsulates SavedStateHandle persistence for process-death and configuration-change
 * restoration of the active edit graph, selected tool/parameter, curve channel, color wheel zone,
 * HSL band, active sheet, interaction mode, and viewport.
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

    fun restoreCurveChannel(): CurveChannel =
        handle.get<String>(KEY_SELECTED_CURVE_CHANNEL)
            ?.let { raw -> runCatching { CurveChannel.valueOf(raw) }.getOrNull() }
            ?: CurveChannel.MASTER

    fun saveCurveChannel(channel: CurveChannel) {
        handle[KEY_SELECTED_CURVE_CHANNEL] = channel.name
    }

    fun restoreColorWheelZone(): ColorWheelZone =
        handle.get<String>(KEY_SELECTED_WHEEL_ZONE)
            ?.let { raw -> runCatching { ColorWheelZone.valueOf(raw) }.getOrNull() }
            ?: ColorWheelZone.SHADOWS

    fun saveColorWheelZone(zone: ColorWheelZone) {
        handle[KEY_SELECTED_WHEEL_ZONE] = zone.name
    }

    fun restoreHslBand(): HslBand =
        handle.get<String>(KEY_SELECTED_HSL_BAND)
            ?.let { raw -> runCatching { HslBand.valueOf(raw) }.getOrNull() }
            ?: HslBand.RED

    fun saveHslBand(band: HslBand) {
        handle[KEY_SELECTED_HSL_BAND] = band.name
    }

    fun restoreActiveSheet(): EditorActiveSheet =
        handle.get<String>(KEY_ACTIVE_SHEET)
            ?.let { raw -> runCatching { EditorActiveSheet.valueOf(raw) }.getOrNull() }
            ?: EditorActiveSheet.NONE

    fun saveActiveSheet(sheet: EditorActiveSheet) {
        handle[KEY_ACTIVE_SHEET] = sheet.name
    }

    fun restoreShowCropFrameOverlay(): Boolean =
        handle.get<Boolean>(KEY_SHOW_CROP_FRAME_OVERLAY) ?: true

    fun saveShowCropFrameOverlay(show: Boolean) {
        handle[KEY_SHOW_CROP_FRAME_OVERLAY] = show
    }

    fun restoreSelectedParamIndex(
        graph: EditGraph,
        nodeId: EditNodeId?,
        curveChannel: CurveChannel,
        wheelZone: ColorWheelZone,
        hslBand: HslBand
    ): Int = clampParamIndex(
        graph = graph,
        nodeId = nodeId,
        curveChannel = curveChannel,
        wheelZone = wheelZone,
        hslBand = hslBand,
        requestedIndex = handle.get<Int>(KEY_SELECTED_PARAM_INDEX) ?: 0
    )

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

    fun clampParamIndex(
        graph: EditGraph,
        nodeId: EditNodeId?,
        curveChannel: CurveChannel,
        wheelZone: ColorWheelZone = ColorWheelZone.SHADOWS,
        hslBand: HslBand = HslBand.RED,
        requestedIndex: Int
    ): Int {
        val node = graph.findNode(nodeId ?: EditNodeId("")) ?: graph.nodes.firstOrNull() ?: return 0
        val count = EditorGestureEngine.paramsForNode(node, curveChannel, wheelZone, hslBand).size
        return requestedIndex.coerceIn(0, (count - 1).coerceAtLeast(0))
    }

    companion object {
        private const val KEY_ACTIVE_PXE_JSON = "editor_active_pxe_json"
        private const val KEY_BEFORE_AFTER = "editor_before_after_original"
        private const val KEY_SELECTED_NODE_ID = "editor_selected_node_id"
        private const val KEY_SELECTED_PARAM_INDEX = "editor_selected_param_index"
        private const val KEY_SELECTED_CURVE_CHANNEL = "editor_selected_curve_channel"
        private const val KEY_SELECTED_WHEEL_ZONE = "editor_selected_wheel_zone"
        private const val KEY_SELECTED_HSL_BAND = "editor_selected_hsl_band"
        private const val KEY_ACTIVE_SHEET = "editor_active_sheet"
        private const val KEY_INTERACTION_MODE = "editor_interaction_mode"
        private const val KEY_VIEWPORT_SCALE = "editor_viewport_scale"
        private const val KEY_VIEWPORT_PAN_X = "editor_viewport_pan_x"
        private const val KEY_VIEWPORT_PAN_Y = "editor_viewport_pan_y"
        private const val KEY_SHOW_CROP_FRAME_OVERLAY = "editor_show_crop_frame_overlay"
    }
}
