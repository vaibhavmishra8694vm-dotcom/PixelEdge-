package com.example.ui.editor

import android.graphics.Bitmap
import com.example.core.ai.InstalledAiModelInfo
import com.example.core.gpu.GpuRenderTelemetry
import com.example.core.gpu.ImagePyramidPlan
import com.example.core.gpu.TileGridPlan
import com.example.core.gpu.TileMemoryBudget
import com.example.core.graph.DraftRecoverySource
import com.example.core.graph.EditGraph
import com.example.core.graph.EditHistoryState
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.graph.PresetImportPreview
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.ColorPipelineTransform
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportProgressState
import com.example.core.imaging.HslBand
import com.example.core.imaging.ImageMetadataDescriptor
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.MaskBrushSettings
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.StudioLookPreset
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.raw.LinearRgba16FBuffer
import com.example.core.imaging.raw.RawDecodeProgress
import com.example.core.ml.DeviceHardwareProfile
import com.example.ui.gallery.ExifInspectorState

/**
 * Active modal bottom sheet in the studio editor (persisted across configuration changes).
 */
enum class EditorActiveSheet {
    NONE,
    TOOL_HUB,
    MASK,
    LAYERS,
    SNAPSHOTS,
    EXPORT,
    BATCH_EXPORT,
    HISTORY
}

/**
 * Active Snapseed-style single-row horizontal strip docked directly above the 4-tab bottom bar.
 */
enum class EditorBottomStripTab {
    NONE,
    STYLES,
    LAYERS,
    TOOLS,
    EXPORT
}

/**
 * Primary single-finger interaction mode over the full-screen canvas.
 * - [TUNE]: Vertical swipe switches active tool parameter; horizontal swipe adjusts value live.
 * - [INSPECT]: Single-finger drag pans across the canvas (2-finger pinch-zoom works in BOTH modes).
 */
enum class EditorInteractionMode {
    TUNE,
    INSPECT
}

/**
 * Dominant-axis lock acquired during a single-finger Tune drag so diagonal jitter never
 * accidentally switches parameters mid-adjustment.
 */
enum class GestureAxisLock {
    NONE,
    VERTICAL_SELECT,
    HORIZONTAL_ADJUST
}

enum class ParameterGestureMode {
    UNDECIDED,
    PARAMETER_SELECTION,
    VALUE_ADJUSTMENT
}

fun GestureAxisLock.toParameterGestureMode(): ParameterGestureMode = when (this) {
    GestureAxisLock.NONE -> ParameterGestureMode.UNDECIDED
    GestureAxisLock.VERTICAL_SELECT -> ParameterGestureMode.PARAMETER_SELECTION
    GestureAxisLock.HORIZONTAL_ADJUST -> ParameterGestureMode.VALUE_ADJUSTMENT
}

/**
 * Persisted viewport zoom and pan offset (in canvas pixels) for the studio preview canvas.
 */
data class CanvasViewportState(
    val scale: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f
) {
    val isZoomed: Boolean
        get() = scale > 1.05f
}

/**
 * Transient HUD visibility state driven by live canvas gestures.
 */
data class ActiveGestureOverlayState(
    val isDragging: Boolean = false,
    val axisLock: GestureAxisLock = GestureAxisLock.NONE,
    val showParamHud: Boolean = false,
    val hasInteractedWithGesture: Boolean = false
)

enum class DraftAutoSaveStatus {
    IDLE,
    PENDING,
    SAVED,
    RESTORED
}

data class DraftRecoveryBannerState(
    val visible: Boolean = false,
    val source: DraftRecoverySource = DraftRecoverySource.NONE,
    val recoveredAtMillis: Long = 0L,
    val editedNodeCount: Int = 0
)

data class AiRestoreSessionState(
    val isRunning: Boolean = false,
    val isModelLoaded: Boolean = false,
    val usedMlModel: Boolean = false,
    val progress: Float = 0f,
    val completedTiles: Int = 0,
    val totalTiles: Int = 0,
    val activeDelegateBadge: String = "CLASSIC",
    val budgetLabel: String = "",
    val activeModelSlotLabel: String = "",
    val engineDisplayLabel: String = "",
    val installedModels: List<InstalledAiModelInfo> = emptyList(),
    val activeScaleFactor: Int = 1,
    val targetResolutionLabel: String? = null,
    val isUpscaleCappedTo24Mp: Boolean = false,
    val isCacheMissing: Boolean = false,
    val isThermalPaused: Boolean = false,
    val pendingBenchmarkEtaText: String? = null,
    val fallbackOrErrorMessage: String? = null,
    val isError: Boolean = false,
    val lastSummary: String? = null
)

sealed interface EditorCanvasState {
    data object Loading : EditorCanvasState

    data class Ready(
        val bitmap: Bitmap,
        val descriptor: ImageMetadataDescriptor,
        val colorTransform: ColorPipelineTransform,
        val pyramidPlan: ImagePyramidPlan,
        val tileGridPlan: TileGridPlan,
        val budget: TileMemoryBudget,
        val displayName: String,
        val graph: EditGraph,
        val linearRgba16F: LinearRgba16FBuffer? = null
    ) : EditorCanvasState

    data class Error(val message: String) : EditorCanvasState
}

data class EditorUiState(
    val uriString: String = "",
    val canvasState: EditorCanvasState = EditorCanvasState.Loading,
    val hardwareProfile: DeviceHardwareProfile? = null,
    val gpuTelemetry: GpuRenderTelemetry = GpuRenderTelemetry(),
    val historyState: EditHistoryState = EditHistoryState(
        currentGraph = EditGraph.defaultStudioGraph(""),
        canUndo = false,
        canRedo = false,
        undoDepth = 0,
        redoDepth = 0,
        showBeforeOriginal = false,
        snapshots = emptyList(),
        lastActionLabel = "Initial"
    ),
    val selectedNodeId: EditNodeId? = null,
    val activeToolId: StudioToolId? = null,
    val selectedParamIndex: Int = 0,
    val selectedCurveChannel: CurveChannel = CurveChannel.MASTER,
    val selectedColorWheelZone: ColorWheelZone = ColorWheelZone.SHADOWS,
    val selectedHslBand: HslBand = HslBand.RED,
    val showCurveMiniGraph: Boolean = true,
    val showCropFrameOverlay: Boolean = true,
    val selectedHealStrokeIndex: Int = -1,
    val showHealPinsOverlay: Boolean = true,
    val selectedSelectivePointIndex: Int = -1,
    val showSelectivePinsOverlay: Boolean = true,
    val isMaskEditingMode: Boolean = false,
    val activeMaskTool: MaskToolMode = MaskToolMode.RADIAL,
    val selectedMaskComponentId: String? = null,
    val activeMaskRefinementParamIndex: Int = 0,
    val showMaskOverlay: Boolean = true,
    val isGeneratingSmartMask: Boolean = false,
    val activeSmartMaskTarget: SubjectMaskTarget = SubjectMaskTarget.SUBJECT,
    val maskBrushSettings: MaskBrushSettings = MaskBrushSettings(),
    val lumaHistogram: List<Float> = emptyList(),
    val interactionMode: EditorInteractionMode = EditorInteractionMode.TUNE,
    val viewport: CanvasViewportState = CanvasViewportState(),
    val gestureOverlay: ActiveGestureOverlayState = ActiveGestureOverlayState(),
    val activeSheet: EditorActiveSheet = EditorActiveSheet.NONE,
    val showGridOverlay: Boolean = false,
    val showTelemetryHud: Boolean = false,
    val isDraftPinned: Boolean = false,
    val exifInspector: ExifInspectorState = ExifInspectorState.Hidden,
    val activeExportPreset: ExportPresetProfile? = ExportPresetProfile.ARCHIVAL_HIGH_QUALITY,
    val exportOptions: ExportOptions = ExportPresetProfile.ARCHIVAL_HIGH_QUALITY.toExportOptions(),
    val exportState: ExportProgressState = ExportProgressState(),
    val batchQueuedItems: List<BatchExportItemInput> = emptyList(),
    val batchExportState: BatchExportProgressState = BatchExportProgressState(),
    val exportHistory: List<ExportHistoryRecord> = emptyList(),
    val historyFilter: ExportHistoryFilter = ExportHistoryFilter.ALL,
    val customPresets: List<StudioLookPreset> = emptyList(),
    val isLooksMode: Boolean = false,
    val selectedLookCategory: LookPackCategory = LookPackCategory.ALL,
    val favoriteLookIds: Set<String> = emptySet(),
    val recentLookIds: List<String> = emptyList(),
    val isSavePresetDialogVisible: Boolean = false,
    val managingCustomPreset: StudioLookPreset? = null,
    val isPresetPackDialogVisible: Boolean = false,
    val pendingPresetImportPreview: PresetImportPreview? = null,
    val selectedPresetImportStrategy: PresetImportConflictStrategy = PresetImportConflictStrategy.KEEP_BOTH_RENAME,
    val isTransferringPresets: Boolean = false,
    val comparingSnapshotId: String? = null,
    val comparingSnapshotName: String? = null,
    val isFavorite: Boolean = false,
    val draftSaveStatus: DraftAutoSaveStatus = DraftAutoSaveStatus.IDLE,
    val lastSavedDraftAtMillis: Long = 0L,
    val recoveryBanner: DraftRecoveryBannerState = DraftRecoveryBannerState(),
    val aiRestoreState: AiRestoreSessionState = AiRestoreSessionState(),
    val isAnalyzingChromaticAberration: Boolean = false,
    val lensProfileState: LensProfileUiState = LensProfileUiState(),
    val rawDecodeProgress: RawDecodeProgress? = null,
    val gestureHintUseCount: Int = 0,
    val activeLayerId: String? = null,
    val editingLayerMaskId: String? = null,
    val showActiveLayerOverlay: Boolean = false,
    val isNewLayerMenuVisible: Boolean = false,
    val pendingDeleteLayerId: String? = null,
    val pendingRenameLayerId: String? = null,
    val pendingOpacityLayerId: String? = null,
    val selectedTextItemId: String? = null,
    val editingTextItemId: String? = null,
    val customTextStyles: List<com.example.core.imaging.TextStylePreset> = emptyList(),
    val pinnedToolIds: List<StudioToolId> = StudioToolCatalog.defaultPinnedToolIds,
    val editClipboard: com.example.core.graph.EditClipboardPayload? = null,
    val copyEditsOptions: com.example.core.graph.CopyEditsOptions = com.example.core.graph.CopyEditsOptions(),
    val isCopyEditsDialogVisible: Boolean = false,
    val isPasteEditsDialogVisible: Boolean = false,
    val isSyncEditsDialogVisible: Boolean = false,
    val syncDraftCandidates: List<com.example.domain.model.ProjectDraft> = emptyList()
) {
    val activeCanvasGraph: EditGraph
        get() = comparingSnapshotId?.let { targetId ->
            historyState.snapshots.firstOrNull { it.id == targetId }?.graph
                ?.copy(sourceUri = historyState.currentGraph.sourceUri)
        } ?: historyState.currentGraph

    val isComparingSnapshot: Boolean
        get() = comparingSnapshotId != null &&
            historyState.snapshots.any { it.id == comparingSnapshotId }

    val activeLayer: EditLayer?
        get() = historyState.currentGraph.findLayer(activeLayerId)

    val isEditingCommonLayerMask: Boolean
        get() = isMaskEditingMode &&
            editingLayerMaskId != null &&
            historyState.currentGraph.findLayer(editingLayerMaskId) != null

    /**
     * Returns the node host used by the shared mask editor UI: when editing a common layer's
     * mask stack, exposes a read-only synthetic proxy carrying the layer's name and mask stack;
     * otherwise returns the selected tool node unchanged.
     */
    fun activeMaskHostNode(fallbackSelected: EditNode?): EditNode? {
        if (!isEditingCommonLayerMask) return fallbackSelected
        val layer = historyState.currentGraph.findLayer(editingLayerMaskId) ?: return fallbackSelected
        return EditNode(
            id = COMMON_LAYER_MASK_HOST_NODE_ID,
            kind = EditNodeKind.EXPOSURE_TONE,
            label = layer.name,
            maskStack = layer.effectiveMaskStack()
        )
    }

    companion object {
        val COMMON_LAYER_MASK_HOST_NODE_ID = EditNodeId("__common_layer_mask_host__")
    }
}

data class LensProfileUiState(
    val isLoadingMatch: Boolean = false,
    val matchResolvedForUri: String? = null,
    val databaseSummary: com.example.core.imaging.lens.LensDatabaseSummary =
        com.example.core.imaging.lens.LensDatabaseSummary(),
    val autoMatchedLens: com.example.core.imaging.lens.LensProfileEntry? = null,
    val autoMatchCandidates: List<com.example.core.imaging.lens.LensMatchCandidate> = emptyList(),
    val isPickerOpen: Boolean = false,
    val pickerQuery: String = "",
    val pickerResults: List<com.example.core.imaging.lens.LensProfileEntry> = emptyList(),
    val isSearchingPicker: Boolean = false,
    val isImportingXml: Boolean = false
)

sealed interface EditorEffect {
    data class ShowMessage(val message: String) : EditorEffect
    data class ShowStringRes(val resId: Int, val formatArgs: List<Any> = emptyList()) : EditorEffect
}
