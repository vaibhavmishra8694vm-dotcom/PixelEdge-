package com.example.ui.editor

import androidx.lifecycle.SavedStateHandle
import com.example.core.ai.AiRestoreMode
import com.example.core.graph.DraftRecoveryEngine
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeId
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.ExportColorProfileOption
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportMetadataMode
import com.example.core.imaging.ExportNamingConfig
import com.example.core.imaging.ExportNamingTemplate
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportScaleMode
import com.example.core.imaging.HslBand
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.MaskBrushSettings
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SubjectMaskTarget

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
        return PxeIntegrityEngine.decodeWithIntegrityRecovery(raw, "").document?.graph
    }

    fun saveGraphAndCompare(graph: EditGraph, showBeforeOriginal: Boolean) {
        handle[KEY_ACTIVE_PXE_JSON] = DraftRecoveryEngine.compactGraphJsonForSavedState(graph)
        handle[KEY_BEFORE_AFTER] = showBeforeOriginal
    }

    fun restoreRecoveryBannerDismissed(): Boolean =
        handle.get<Boolean>(KEY_RECOVERY_BANNER_DISMISSED) ?: false

    fun saveRecoveryBannerDismissed(dismissed: Boolean) {
        handle[KEY_RECOVERY_BANNER_DISMISSED] = dismissed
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

    fun restoreActiveToolId(graph: EditGraph, nodeId: EditNodeId?): StudioToolId? {
        val node = nodeId?.let { graph.findNode(it) } ?: graph.nodes.firstOrNull()
        val stored = handle.get<String>(KEY_ACTIVE_TOOL_ID)
            ?.let { raw -> runCatching { StudioToolId.valueOf(raw) }.getOrNull() }
        return if (stored != null && (node == null || stored.defaultNodeKind == node.kind)) {
            stored
        } else {
            node?.kind?.let { StudioToolCatalog.defaultToolIdForKind(it) }
        }
    }

    fun saveActiveToolId(toolId: StudioToolId?) {
        handle[KEY_ACTIVE_TOOL_ID] = toolId?.name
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

    fun restoreHistoryFilter(): ExportHistoryFilter =
        handle.get<String>(KEY_HISTORY_FILTER)
            ?.let { raw -> runCatching { ExportHistoryFilter.valueOf(raw) }.getOrNull() }
            ?: ExportHistoryFilter.ALL

    fun saveHistoryFilter(filter: ExportHistoryFilter) {
        handle[KEY_HISTORY_FILTER] = filter.name
    }

    fun restoreIsLooksMode(): Boolean =
        handle.get<Boolean>(KEY_IS_LOOKS_MODE) ?: false

    fun saveIsLooksMode(active: Boolean) {
        handle[KEY_IS_LOOKS_MODE] = active
    }

    fun restoreSelectedLookCategory(): LookPackCategory =
        LookPackCategory.fromStoredName(handle.get<String>(KEY_SELECTED_LOOK_CATEGORY))

    fun saveSelectedLookCategory(category: LookPackCategory) {
        handle[KEY_SELECTED_LOOK_CATEGORY] = category.name
    }

    fun restoreIsPresetPackDialogVisible(): Boolean =
        handle.get<Boolean>(KEY_IS_PRESET_PACK_DIALOG_VISIBLE) ?: false

    fun saveIsPresetPackDialogVisible(visible: Boolean) {
        handle[KEY_IS_PRESET_PACK_DIALOG_VISIBLE] = visible
    }

    fun restoreIsSavePresetDialogVisible(): Boolean =
        handle.get<Boolean>(KEY_IS_SAVE_PRESET_DIALOG_VISIBLE) ?: false

    fun saveIsSavePresetDialogVisible(visible: Boolean) {
        handle[KEY_IS_SAVE_PRESET_DIALOG_VISIBLE] = visible
    }

    fun restoreManagingCustomPresetId(): String? =
        handle.get<String>(KEY_MANAGING_CUSTOM_PRESET_ID)?.takeIf { it.isNotBlank() }

    fun saveManagingCustomPresetId(presetId: String?) {
        handle[KEY_MANAGING_CUSTOM_PRESET_ID] = presetId
    }

    fun restoreComparingSnapshotId(): String? =
        handle.get<String>(KEY_COMPARING_SNAPSHOT_ID)?.takeIf { it.isNotBlank() }

    fun saveComparingSnapshotId(snapshotId: String?) {
        handle[KEY_COMPARING_SNAPSHOT_ID] = snapshotId
    }

    fun restorePresetImportStrategy(): PresetImportConflictStrategy =
        PresetImportConflictStrategy.fromStoredName(handle.get<String>(KEY_PRESET_IMPORT_STRATEGY))

    fun savePresetImportStrategy(strategy: PresetImportConflictStrategy) {
        handle[KEY_PRESET_IMPORT_STRATEGY] = strategy.name
    }

    fun restorePendingPresetImportJson(): String? =
        handle.get<String>(KEY_PENDING_PRESET_IMPORT_JSON)

    fun savePendingPresetImportJson(json: String?) {
        handle[KEY_PENDING_PRESET_IMPORT_JSON] = json
    }

    fun restorePendingExportPresetId(): String? =
        handle.get<String>(KEY_PENDING_EXPORT_PRESET_ID)

    fun savePendingExportPresetId(presetId: String?) {
        handle[KEY_PENDING_EXPORT_PRESET_ID] = presetId
    }

    fun restoreShowCropFrameOverlay(): Boolean =
        handle.get<Boolean>(KEY_SHOW_CROP_FRAME_OVERLAY) ?: true

    fun saveShowCropFrameOverlay(show: Boolean) {
        handle[KEY_SHOW_CROP_FRAME_OVERLAY] = show
    }

    fun restoreShowGridOverlay(): Boolean =
        handle.get<Boolean>(KEY_SHOW_GRID_OVERLAY) ?: true

    fun saveShowGridOverlay(show: Boolean) {
        handle[KEY_SHOW_GRID_OVERLAY] = show
    }

    fun restoreShowTelemetryHud(): Boolean =
        handle.get<Boolean>(KEY_SHOW_TELEMETRY_HUD) ?: false

    fun saveShowTelemetryHud(show: Boolean) {
        handle[KEY_SHOW_TELEMETRY_HUD] = show
    }

    fun restoreShowCurveMiniGraph(): Boolean =
        handle.get<Boolean>(KEY_SHOW_CURVE_MINI_GRAPH) ?: true

    fun saveShowCurveMiniGraph(show: Boolean) {
        handle[KEY_SHOW_CURVE_MINI_GRAPH] = show
    }

    fun restoreSelectedHealStrokeIndex(): Int =
        handle.get<Int>(KEY_SELECTED_HEAL_STROKE_INDEX) ?: -1

    fun saveSelectedHealStrokeIndex(index: Int) {
        handle[KEY_SELECTED_HEAL_STROKE_INDEX] = index
    }

    fun restoreShowHealPinsOverlay(): Boolean =
        handle.get<Boolean>(KEY_SHOW_HEAL_PINS_OVERLAY) ?: true

    fun saveShowHealPinsOverlay(show: Boolean) {
        handle[KEY_SHOW_HEAL_PINS_OVERLAY] = show
    }

    fun restoreSelectedSelectivePointIndex(): Int =
        handle.get<Int>(KEY_SELECTED_SELECTIVE_POINT_INDEX) ?: -1

    fun saveSelectedSelectivePointIndex(index: Int) {
        handle[KEY_SELECTED_SELECTIVE_POINT_INDEX] = index
    }

    fun restoreShowSelectivePinsOverlay(): Boolean =
        handle.get<Boolean>(KEY_SHOW_SELECTIVE_PINS_OVERLAY) ?: true

    fun saveShowSelectivePinsOverlay(show: Boolean) {
        handle[KEY_SHOW_SELECTIVE_PINS_OVERLAY] = show
    }

    fun restoreIsMaskEditingMode(): Boolean =
        handle.get<Boolean>(KEY_IS_MASK_EDITING_MODE) ?: false

    fun saveIsMaskEditingMode(active: Boolean) {
        handle[KEY_IS_MASK_EDITING_MODE] = active
    }

    fun restoreActiveMaskTool(): MaskToolMode =
        handle.get<String>(KEY_ACTIVE_MASK_TOOL)
            ?.let { raw -> runCatching { MaskToolMode.valueOf(raw) }.getOrNull() }
            ?: MaskToolMode.RADIAL

    fun saveActiveMaskTool(tool: MaskToolMode) {
        handle[KEY_ACTIVE_MASK_TOOL] = tool.name
    }

    fun restoreSelectedMaskComponentId(): String? =
        handle.get<String>(KEY_SELECTED_MASK_COMPONENT_ID)?.takeIf { it.isNotBlank() }

    fun saveSelectedMaskComponentId(componentId: String?) {
        handle[KEY_SELECTED_MASK_COMPONENT_ID] = componentId
    }

    fun restoreMaskRefinementParamIndex(): Int =
        (handle.get<Int>(KEY_MASK_REFINEMENT_PARAM_INDEX) ?: 0)
            .coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)

    fun saveMaskRefinementParamIndex(index: Int) {
        handle[KEY_MASK_REFINEMENT_PARAM_INDEX] = index.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)
    }

    fun restoreShowMaskOverlay(): Boolean =
        handle.get<Boolean>(KEY_SHOW_MASK_OVERLAY) ?: true

    fun saveShowMaskOverlay(show: Boolean) {
        handle[KEY_SHOW_MASK_OVERLAY] = show
    }

    fun restoreActiveSmartMaskTarget(): SubjectMaskTarget =
        handle.get<String>(KEY_ACTIVE_SMART_MASK_TARGET)
            ?.let { raw -> runCatching { SubjectMaskTarget.valueOf(raw) }.getOrNull() }
            ?: SubjectMaskTarget.SUBJECT

    fun saveActiveSmartMaskTarget(target: SubjectMaskTarget) {
        handle[KEY_ACTIVE_SMART_MASK_TARGET] = target.name
    }

    fun restoreMaskBrushSettings(): MaskBrushSettings = MaskBrushSettings(
        size = handle.get<Float>(KEY_MASK_BRUSH_SIZE) ?: MaskBrushStroke.DEFAULT_BRUSH_SIZE,
        feather = handle.get<Float>(KEY_MASK_BRUSH_FEATHER) ?: MaskBrushStroke.DEFAULT_BRUSH_FEATHER,
        flow = handle.get<Float>(KEY_MASK_BRUSH_FLOW) ?: MaskBrushStroke.DEFAULT_BRUSH_FLOW,
        opacity = handle.get<Float>(KEY_MASK_BRUSH_OPACITY) ?: MaskBrushStroke.DEFAULT_BRUSH_OPACITY
    ).sanitized()

    fun saveMaskBrushSettings(settings: MaskBrushSettings) {
        val clean = settings.sanitized()
        handle[KEY_MASK_BRUSH_SIZE] = clean.size
        handle[KEY_MASK_BRUSH_FEATHER] = clean.feather
        handle[KEY_MASK_BRUSH_FLOW] = clean.flow
        handle[KEY_MASK_BRUSH_OPACITY] = clean.opacity
    }

    fun restoreSelectedParamIndex(
        graph: EditGraph,
        nodeId: EditNodeId?,
        curveChannel: CurveChannel,
        wheelZone: ColorWheelZone,
        hslBand: HslBand,
        selectivePointIndex: Int = -1,
        activeToolId: StudioToolId? = null
    ): Int = clampParamIndex(
        graph = graph,
        nodeId = nodeId,
        curveChannel = curveChannel,
        wheelZone = wheelZone,
        hslBand = hslBand,
        selectivePointIndex = selectivePointIndex,
        activeToolId = activeToolId,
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

    fun restoreExportOptions(): ExportOptions {
        val naming = ExportNamingConfig(
            template = ExportNamingTemplate.fromStoredId(handle.get<String>(KEY_EXPORT_NAMING_TEMPLATE)),
            prefix = handle.get<String>(KEY_EXPORT_NAMING_PREFIX) ?: "",
            suffix = handle.get<String>(KEY_EXPORT_NAMING_SUFFIX) ?: ExportNamingConfig.DEFAULT_SUFFIX,
            includeSequence = handle.get<Boolean>(KEY_EXPORT_NAMING_INCLUDE_SEQ) ?: false,
            outputSubfolder = handle.get<String>(KEY_EXPORT_SUBFOLDER) ?: ExportNamingConfig.DEFAULT_SUBFOLDER
        ).sanitized()
        val storedFormat = handle.get<String>(KEY_EXPORT_FORMAT)
        if (storedFormat == null) {
            return ExportPresetProfile.ARCHIVAL_HIGH_QUALITY.toExportOptions().copy(namingConfig = naming)
        }
        val legacyPreserve = handle.get<Boolean>(KEY_EXPORT_PRESERVE_EXIF) ?: true
        val mode = ExportMetadataMode.fromStoredName(handle.get<String>(KEY_EXPORT_METADATA_MODE))
            ?: if (legacyPreserve) ExportMetadataMode.PRESERVE_ESSENTIAL else ExportMetadataMode.STRIP_ALL
        val preset = ExportPresetProfile.fromStoredId(handle.get<String>(KEY_EXPORT_PRESET_ID))
        return ExportOptions(
            format = ExportFormat.fromStoredName(storedFormat),
            quality = handle.get<Int>(KEY_EXPORT_QUALITY) ?: ExportOptions.DEFAULT_QUALITY,
            scaleMode = ExportScaleMode.fromStoredName(handle.get<String>(KEY_EXPORT_SCALE)),
            colorProfile = ExportColorProfileOption.fromStoredName(handle.get<String>(KEY_EXPORT_COLOR_PROFILE)),
            preserveExif = mode != ExportMetadataMode.STRIP_ALL,
            metadataMode = mode,
            use16BitPipeline = handle.get<Boolean>(KEY_EXPORT_USE_16_BIT) ?: true,
            activePresetId = preset?.id,
            namingConfig = naming,
            tiffDeflateCompression = handle.get<Boolean>(KEY_EXPORT_TIFF_DEFLATE) ?: true
        ).withAutoMatchedPreset()
    }

    fun saveExportOptions(options: ExportOptions) {
        val clean = options.sanitized().withAutoMatchedPreset()
        val naming = clean.namingConfig.sanitized()
        handle[KEY_EXPORT_PRESET_ID] = clean.activePresetId ?: "custom"
        handle[KEY_EXPORT_FORMAT] = clean.format.name
        handle[KEY_EXPORT_QUALITY] = clean.quality
        handle[KEY_EXPORT_SCALE] = clean.scaleMode.name
        handle[KEY_EXPORT_COLOR_PROFILE] = clean.colorProfile.name
        handle[KEY_EXPORT_PRESERVE_EXIF] = clean.preserveExif
        handle[KEY_EXPORT_METADATA_MODE] = clean.effectiveMetadataMode.name
        handle[KEY_EXPORT_USE_16_BIT] = clean.use16BitPipeline
        handle[KEY_EXPORT_TIFF_DEFLATE] = clean.tiffDeflateCompression
        handle[KEY_EXPORT_NAMING_TEMPLATE] = naming.template.id
        handle[KEY_EXPORT_NAMING_PREFIX] = naming.prefix
        handle[KEY_EXPORT_NAMING_SUFFIX] = naming.suffix
        handle[KEY_EXPORT_NAMING_INCLUDE_SEQ] = naming.includeSequence
        handle[KEY_EXPORT_SUBFOLDER] = naming.outputSubfolder
    }

    fun restoreBatchQueuedItems(): List<BatchExportItemInput> {
        val encoded = handle.get<ArrayList<String>>(KEY_BATCH_QUEUED_ITEMS) ?: return emptyList()
        return encoded.mapIndexedNotNull { idx, entry ->
            val uri = entry.substringBefore('|')
            val name = entry.substringAfter('|', "Photo_${idx + 1}").ifBlank { "Photo_${idx + 1}" }
            if (uri.isBlank()) null
            else BatchExportItemInput(
                itemId = "editor_batch_$idx",
                sourceUriString = uri,
                displayName = name
            )
        }
    }

    fun saveBatchQueuedItems(items: List<BatchExportItemInput>) {
        val encoded = ArrayList(items.map { "${it.sourceUriString}|${it.displayName.replace('|', '_')}" })
        handle[KEY_BATCH_QUEUED_ITEMS] = encoded
    }

    fun clampParamIndex(
        graph: EditGraph,
        nodeId: EditNodeId?,
        curveChannel: CurveChannel,
        wheelZone: ColorWheelZone = ColorWheelZone.SHADOWS,
        hslBand: HslBand = HslBand.RED,
        selectivePointIndex: Int = -1,
        activeToolId: StudioToolId? = null,
        requestedIndex: Int
    ): Int {
        val node = graph.findNode(nodeId ?: EditNodeId("")) ?: graph.nodes.firstOrNull() ?: return 0
        val count = EditorGestureEngine.paramsForNode(
            node = node,
            curveChannel = curveChannel,
            wheelZone = wheelZone,
            hslBand = hslBand,
            selectivePointIndex = selectivePointIndex,
            activeToolId = activeToolId
        ).size
        return requestedIndex.coerceIn(0, (count - 1).coerceAtLeast(0))
    }

    fun restoreAiRestoreMode(): AiRestoreMode =
        AiRestoreMode.fromStoredId(handle.get<String>(KEY_AI_RESTORE_MODE))

    fun saveAiRestoreMode(mode: AiRestoreMode) {
        handle[KEY_AI_RESTORE_MODE] = mode.id
    }

    fun restoreAiRestoreEngineBadge(): String =
        handle.get<String>(KEY_AI_RESTORE_ENGINE_BADGE)?.takeIf { it.isNotBlank() } ?: "DSP"

    fun saveAiRestoreEngineBadge(badge: String) {
        handle[KEY_AI_RESTORE_ENGINE_BADGE] = badge
    }

    fun restoreAiRestoreScaleFactor(): Int {
        val raw = handle.get<Int>(KEY_AI_RESTORE_SCALE_FACTOR) ?: 1
        return when {
            raw >= 4 -> 4
            raw >= 2 -> 2
            else -> 1
        }
    }

    fun saveAiRestoreScaleFactor(scaleFactor: Int) {
        val clean = when {
            scaleFactor >= 4 -> 4
            scaleFactor >= 2 -> 2
            else -> 1
        }
        handle[KEY_AI_RESTORE_SCALE_FACTOR] = clean
    }

    fun restoreAiRestoreBlend(): Float =
        (handle.get<Float>(KEY_AI_RESTORE_BLEND) ?: 1.0f).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1.0f

    fun saveAiRestoreBlend(blend: Float) {
        if (blend.isFinite()) {
            handle[KEY_AI_RESTORE_BLEND] = blend.coerceIn(0f, 1f)
        }
    }

    companion object {
        private const val KEY_ACTIVE_PXE_JSON = "editor_active_pxe_json"
        private const val KEY_BEFORE_AFTER = "editor_before_after_original"
        private const val KEY_SELECTED_NODE_ID = "editor_selected_node_id"
        private const val KEY_ACTIVE_TOOL_ID = "editor_active_tool_id"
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
        private const val KEY_SELECTED_HEAL_STROKE_INDEX = "editor_selected_heal_stroke_index"
        private const val KEY_SHOW_HEAL_PINS_OVERLAY = "editor_show_heal_pins_overlay"
        private const val KEY_SELECTED_SELECTIVE_POINT_INDEX = "editor_selected_selective_point_index"
        private const val KEY_SHOW_SELECTIVE_PINS_OVERLAY = "editor_show_selective_pins_overlay"
        private const val KEY_IS_MASK_EDITING_MODE = "editor_is_mask_editing_mode"
        private const val KEY_ACTIVE_MASK_TOOL = "editor_active_mask_tool"
        private const val KEY_SELECTED_MASK_COMPONENT_ID = "editor_selected_mask_component_id"
        private const val KEY_MASK_REFINEMENT_PARAM_INDEX = "editor_mask_refinement_param_index"
        private const val KEY_SHOW_MASK_OVERLAY = "editor_show_mask_overlay"
        private const val KEY_ACTIVE_SMART_MASK_TARGET = "editor_active_smart_mask_target"
        private const val KEY_MASK_BRUSH_SIZE = "editor_mask_brush_size"
        private const val KEY_MASK_BRUSH_FEATHER = "editor_mask_brush_feather"
        private const val KEY_MASK_BRUSH_FLOW = "editor_mask_brush_flow"
        private const val KEY_MASK_BRUSH_OPACITY = "editor_mask_brush_opacity"
        private const val KEY_EXPORT_PRESET_ID = "editor_export_preset_id"
        private const val KEY_EXPORT_FORMAT = "editor_export_format"
        private const val KEY_EXPORT_QUALITY = "editor_export_quality"
        private const val KEY_EXPORT_SCALE = "editor_export_scale"
        private const val KEY_EXPORT_COLOR_PROFILE = "editor_export_color_profile"
        private const val KEY_EXPORT_PRESERVE_EXIF = "editor_export_preserve_exif"
        private const val KEY_EXPORT_METADATA_MODE = "editor_export_metadata_mode"
        private const val KEY_EXPORT_USE_16_BIT = "editor_export_use_16_bit"
        private const val KEY_EXPORT_TIFF_DEFLATE = "editor_export_tiff_deflate"
        private const val KEY_EXPORT_NAMING_TEMPLATE = "editor_export_naming_template"
        private const val KEY_EXPORT_NAMING_PREFIX = "editor_export_naming_prefix"
        private const val KEY_EXPORT_NAMING_SUFFIX = "editor_export_naming_suffix"
        private const val KEY_EXPORT_NAMING_INCLUDE_SEQ = "editor_export_naming_include_seq"
        private const val KEY_EXPORT_SUBFOLDER = "editor_export_subfolder"
        private const val KEY_HISTORY_FILTER = "editor_export_history_filter"
        private const val KEY_BATCH_QUEUED_ITEMS = "editor_batch_queued_items"
        private const val KEY_IS_LOOKS_MODE = "editor_is_looks_mode"
        private const val KEY_SELECTED_LOOK_CATEGORY = "editor_selected_look_category"
        private const val KEY_IS_PRESET_PACK_DIALOG_VISIBLE = "editor_is_preset_pack_dialog_visible"
        private const val KEY_IS_SAVE_PRESET_DIALOG_VISIBLE = "editor_is_save_preset_dialog_visible"
        private const val KEY_MANAGING_CUSTOM_PRESET_ID = "editor_managing_custom_preset_id"
        private const val KEY_PRESET_IMPORT_STRATEGY = "editor_preset_import_strategy"
        private const val KEY_PENDING_PRESET_IMPORT_JSON = "editor_pending_preset_import_json"
        private const val KEY_PENDING_EXPORT_PRESET_ID = "editor_pending_export_preset_id"
        private const val KEY_COMPARING_SNAPSHOT_ID = "editor_comparing_snapshot_id"
        private const val KEY_RECOVERY_BANNER_DISMISSED = "editor_recovery_banner_dismissed"
        private const val KEY_SHOW_GRID_OVERLAY = "editor_show_grid_overlay"
        private const val KEY_SHOW_TELEMETRY_HUD = "editor_show_telemetry_hud"
        private const val KEY_SHOW_CURVE_MINI_GRAPH = "editor_show_curve_mini_graph"
        private const val KEY_AI_RESTORE_MODE = "editor_ai_restore_mode"
        private const val KEY_AI_RESTORE_ENGINE_BADGE = "editor_ai_restore_engine_badge"
        private const val KEY_AI_RESTORE_SCALE_FACTOR = "editor_ai_restore_scale_factor"
        private const val KEY_AI_RESTORE_BLEND = "editor_ai_restore_blend"
    }
}
