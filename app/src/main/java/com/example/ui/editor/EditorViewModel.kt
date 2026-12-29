package com.example.ui.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.core.ai.AiRestoreMode
import com.example.core.ai.AiRuntimeManager
import com.example.core.ai.RestoreDerivedAssetStore
import com.example.core.common.ResourceLeaseManager
import com.example.core.gpu.GpuRenderTelemetry
import com.example.R
import com.example.core.graph.BlendMode
import com.example.core.graph.CopyEditsOptions
import com.example.core.graph.EditClipboardCodec
import com.example.core.graph.EditClipboardEngine
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.EditPasteMode
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.graph.PxeIntegrityEngine
import com.example.domain.model.ProjectDraft
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CropAspectRatio
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.FullResExportEngine
import com.example.core.imaging.HealMode
import com.example.core.imaging.HslBand
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.NormalizedCropRect
import com.example.core.imaging.PyramidProxyGenerator
import com.example.core.imaging.lens.LensProfileEntry
import com.example.core.imaging.lens.LensProfileRepository
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.FrameBorderParams
import com.example.core.imaging.StudioLookPreset
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.TextOverlayCodec
import com.example.core.imaging.TextOverlayItem
import com.example.core.imaging.TextStylePreset
import java.util.UUID
import com.example.core.ml.HardwareProfileInspector
import com.example.core.storage.PresetDocumentStorage
import com.example.data.repository.CustomPresetRepository
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.ui.navigation.PixelEdgeRoutes
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Thin orchestration facade exposing [uiState] and [effects] while delegating domain logic to
 * cohesive feature controllers (`EditorPreviewLoader`, `EditorLayerSelectionController`,
 * `EditorToolController`, `EditorMaskController`, `EditorLookPresetController`,
 * `EditorProjectController`, `EditorExportController`, and `EditorAiRestoreController`).
 */
class EditorViewModel(
    pyramidProxyGenerator: PyramidProxyGenerator,
    fullResExportEngine: FullResExportEngine,
    batchExportEngine: BatchExportEngine,
    mediaRepository: MediaRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val settingsRepository: SettingsRepository,
    exportHistoryRepository: ExportHistoryRepository,
    customPresetRepository: CustomPresetRepository,
    presetDocumentStorage: PresetDocumentStorage,
    hardwareProfileInspector: HardwareProfileInspector,
    aiRuntimeManager: AiRuntimeManager,
    val memoryPressureEvents: SharedFlow<Int>,
    private val savedStateHandle: SavedStateHandle,
    restoreDerivedAssetStore: RestoreDerivedAssetStore? = null,
    lensProfileRepository: LensProfileRepository? = null
) : ViewModel() {

    private val stateStore = EditorSavedStateStore(savedStateHandle)
    private var photoUriString: String = savedStateHandle
        .get<String>(PixelEdgeRoutes.ARG_PHOTO_URI)
        .orEmpty()
    private val hadSavedGraphOnInit: Boolean = stateStore.hasSavedGraph()

    private val initialGraph: EditGraph = stateStore.restoreGraph()
        ?: EditGraph.defaultStudioGraph(photoUriString)

    private val historyManager = EditGraphHistoryManager(
        initialGraph = initialGraph,
        initialShowBeforeOriginal = stateStore.restoreBeforeAfter()
    )

    private val initialSelectedNodeId: EditNodeId? = stateStore.restoreSelectedNodeId(initialGraph)
    private val initialActiveToolId: StudioToolId? = stateStore.restoreActiveToolId(initialGraph, initialSelectedNodeId)
    private val initialCurveChannel: CurveChannel = stateStore.restoreCurveChannel()
    private val initialWheelZone: ColorWheelZone = stateStore.restoreColorWheelZone()
    private val initialHslBand: HslBand = stateStore.restoreHslBand()
    private val initialSelectiveIdx: Int = stateStore.restoreSelectedSelectivePointIndex()

    private val _uiState = MutableStateFlow(
        EditorUiState(
            uriString = photoUriString,
            historyState = historyManager.state(),
            selectedNodeId = initialSelectedNodeId,
            activeToolId = initialActiveToolId,
            selectedCurveChannel = initialCurveChannel,
            selectedColorWheelZone = initialWheelZone,
            selectedHslBand = initialHslBand,
            selectedParamIndex = stateStore.restoreSelectedParamIndex(
                initialGraph,
                initialSelectedNodeId,
                initialCurveChannel,
                initialWheelZone,
                initialHslBand,
                initialSelectiveIdx,
                initialActiveToolId
            ),
            interactionMode = stateStore.restoreInteractionMode(),
            viewport = stateStore.restoreViewport(),
            activeSheet = stateStore.restoreActiveSheet(),
            showCropFrameOverlay = stateStore.restoreShowCropFrameOverlay(),
            selectedHealStrokeIndex = stateStore.restoreSelectedHealStrokeIndex(),
            showHealPinsOverlay = stateStore.restoreShowHealPinsOverlay(),
            selectedSelectivePointIndex = initialSelectiveIdx,
            showSelectivePinsOverlay = stateStore.restoreShowSelectivePinsOverlay(),
            isMaskEditingMode = stateStore.restoreIsMaskEditingMode(),
            activeMaskTool = stateStore.restoreActiveMaskTool(),
            selectedMaskComponentId = stateStore.restoreSelectedMaskComponentId(),
            activeMaskRefinementParamIndex = stateStore.restoreMaskRefinementParamIndex(),
            showMaskOverlay = stateStore.restoreShowMaskOverlay(),
            activeSmartMaskTarget = stateStore.restoreActiveSmartMaskTarget(),
            maskBrushSettings = stateStore.restoreMaskBrushSettings(),
            activeExportPreset = ExportPresetProfile.matchBuiltIn(stateStore.restoreExportOptions()),
            exportOptions = stateStore.restoreExportOptions(),
            batchQueuedItems = stateStore.restoreBatchQueuedItems(),
            historyFilter = stateStore.restoreHistoryFilter(),
            isLooksMode = stateStore.restoreIsLooksMode(),
            selectedLookCategory = stateStore.restoreSelectedLookCategory(),
            isSavePresetDialogVisible = stateStore.restoreIsSavePresetDialogVisible(),
            isPresetPackDialogVisible = stateStore.restoreIsPresetPackDialogVisible(),
            selectedPresetImportStrategy = stateStore.restorePresetImportStrategy(),
            comparingSnapshotId = stateStore.restoreComparingSnapshotId(),
            showGridOverlay = stateStore.restoreShowGridOverlay(),
            showTelemetryHud = stateStore.restoreShowTelemetryHud(),
            showCurveMiniGraph = stateStore.restoreShowCurveMiniGraph(),
            aiRestoreState = AiRestoreSessionState(
                activeDelegateBadge = stateStore.restoreAiRestoreEngineBadge().takeIf { it != "DSP" } ?: "CLASSIC",
                budgetLabel = "",
                activeModelSlotLabel = "",
                activeScaleFactor = stateStore.restoreAiRestoreScaleFactor()
            )
        )
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<EditorEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<EditorEffect> = _effects.asSharedFlow()

    private val proxyBitmapLeases = ResourceLeaseManager<Bitmap>(
        isStillValid = { !it.isRecycled && it.width > 0 && it.height > 0 },
        onRetire = { if (!it.isRecycled) runCatching { it.recycle() } }
    )

    private val toolController = EditorToolController(
        scope = viewModelScope,
        uiState = _uiState,
        effects = _effects,
        stateStore = stateStore,
        historyManager = historyManager,
        proxyBitmapLeases = proxyBitmapLeases,
        syncHistoryToUiState = ::syncHistoryToUiState
    )

    private val maskController = EditorMaskController(
        scope = viewModelScope,
        uiState = _uiState,
        effects = _effects,
        stateStore = stateStore,
        historyManager = historyManager,
        proxyBitmapLeases = proxyBitmapLeases,
        sampleLinearColorAtCanvasUv = toolController::sampleLinearColorAtCanvasUv,
        syncHistoryToUiState = ::syncHistoryToUiState,
        mlSubjectSegmentationRunner = aiRuntimeManager.createSubjectSegmentationRunner()
    )

    private val commonLayerController = EditorCommonLayerController(
        scope = viewModelScope,
        uiState = _uiState,
        effects = _effects,
        stateStore = stateStore,
        historyManager = historyManager,
        maskController = maskController,
        syncHistoryToUiState = ::syncHistoryToUiState
    )

    private val lookPresetController = EditorLookPresetController(
        scope = viewModelScope,
        uiState = _uiState,
        effects = _effects,
        stateStore = stateStore,
        historyManager = historyManager,
        customPresetRepository = customPresetRepository,
        presetDocumentStorage = presetDocumentStorage,
        settingsRepository = settingsRepository,
        syncHistoryToUiState = ::syncHistoryToUiState
    )

    private val projectController = EditorProjectController(
        scope = viewModelScope,
        uiState = _uiState,
        effects = _effects,
        stateStore = stateStore,
        historyManager = historyManager,
        mediaRepository = mediaRepository,
        projectDraftRepository = projectDraftRepository,
        photoUriProvider = { photoUriString },
        onPhotoUriRelinked = { newUriString ->
            photoUriString = newUriString
            savedStateHandle[PixelEdgeRoutes.ARG_PHOTO_URI] = newUriString
            _uiState.update { it.copy(uriString = newUriString) }
            syncHistoryToUiState(scheduleAutoSave = false)
            loadFullResolutionPreview()
        },
        syncHistoryToUiState = ::syncHistoryToUiState,
        hydrateSmartMasks = { maskController.hydratePendingSubjectMasksIfNeeded() },
        dismissSheet = ::dismissSheet
    )

    private val exportController = EditorExportController(
        scope = viewModelScope,
        uiState = _uiState,
        effects = _effects,
        stateStore = stateStore,
        historyManager = historyManager,
        fullResExportEngine = fullResExportEngine,
        batchExportEngine = batchExportEngine,
        mediaRepository = mediaRepository,
        settingsRepository = settingsRepository,
        exportHistoryRepository = exportHistoryRepository,
        hardwareProfileInspector = hardwareProfileInspector,
        photoUriProvider = { photoUriString },
        flushPendingDraftSave = ::flushPendingDraftSave,
        openSheet = ::openSheet
    )

    private val aiRestoreController = EditorAiRestoreController(
        scope = viewModelScope,
        uiState = _uiState,
        effects = _effects,
        stateStore = stateStore,
        historyManager = historyManager,
        proxyBitmapLeases = proxyBitmapLeases,
        aiRuntimeManager = aiRuntimeManager,
        syncHistoryToUiState = ::syncHistoryToUiState,
        restoreAssetStore = restoreDerivedAssetStore
    )

    private val opticsController = EditorOpticsController(
        scope = viewModelScope,
        uiState = _uiState,
        effects = _effects,
        historyManager = historyManager,
        proxyBitmapLeases = proxyBitmapLeases,
        syncHistoryToUiState = ::syncHistoryToUiState,
        lensProfileRepository = lensProfileRepository
    )

    private val layerController = EditorLayerSelectionController(
        scope = viewModelScope,
        uiState = _uiState,
        effects = _effects,
        stateStore = stateStore,
        historyManager = historyManager,
        aiRestoreController = aiRestoreController,
        exitLooksMode = lookPresetController::exitLooksMode,
        exitMaskMode = maskController::exitMaskMode,
        syncHistoryToUiState = ::syncHistoryToUiState,
        onGestureUsed = {
            viewModelScope.launch {
                settingsRepository.incrementGestureHintUseCount()
            }
        },
        onResetOptics = opticsController::resetOptics
    )

    private val previewLoader = EditorPreviewLoader(
        scope = viewModelScope,
        uiState = _uiState,
        stateStore = stateStore,
        historyManager = historyManager,
        proxyBitmapLeases = proxyBitmapLeases,
        pyramidProxyGenerator = pyramidProxyGenerator,
        mediaRepository = mediaRepository,
        projectDraftRepository = projectDraftRepository,
        hardwareProfileInspector = hardwareProfileInspector,
        toolController = toolController,
        maskController = maskController,
        projectController = projectController,
        exportController = exportController,
        aiRestoreController = aiRestoreController,
        photoUriProvider = { photoUriString },
        hadSavedGraphOnInit = hadSavedGraphOnInit,
        syncHistoryToUiState = ::syncHistoryToUiState
    )

    init {
        previewLoader.observeHardwareAndMemory(memoryPressureEvents)
        projectController.observeDraftStatus()
        exportController.startObserving()
        lookPresetController.startObserving()
        viewModelScope.launch {
            settingsRepository.customTextStyles.collectLatest { styles ->
                _uiState.update { it.copy(customTextStyles = styles) }
            }
        }
        aiRestoreController.startObserving()
        viewModelScope.launch {
            settingsRepository.settings.collectLatest { appSettings ->
                _uiState.update { it.copy(gestureHintUseCount = appSettings.gestureHintUseCount) }
            }
        }
        viewModelScope.launch {
            settingsRepository.pinnedToolIds.collectLatest { ids ->
                _uiState.update { it.copy(pinnedToolIds = ids) }
            }
        }
        viewModelScope.launch {
            settingsRepository.editClipboardJson.collectLatest { raw ->
                val decoded = EditClipboardCodec.decodePayload(raw)
                _uiState.update { it.copy(editClipboard = decoded) }
            }
        }
        viewModelScope.launch {
            settingsRepository.copyEditsOptionsJson.collectLatest { raw ->
                val decoded = EditClipboardCodec.decodeOptions(raw)
                _uiState.update { it.copy(copyEditsOptions = decoded) }
            }
        }
        loadFullResolutionPreview()
    }

    // --- Preview & Telemetry ---

    fun relinkCurrentProjectUri(newUri: Uri) = projectController.relinkCurrentProjectUri(newUri)
    fun loadFullResolutionPreview(): Unit = previewLoader.loadFullResolutionPreview()
    fun onGpuTelemetryUpdated(telemetry: GpuRenderTelemetry) {
        if (_uiState.value.gpuTelemetry != telemetry) {
            _uiState.update { it.copy(gpuTelemetry = telemetry) }
        }
    }

    // --- Node/Parameter Selection, Layer Stack, Gestures & Viewport ---

    fun selectNode(nodeId: EditNodeId) = layerController.selectNode(nodeId)
    fun selectToolFromHub(kind: EditNodeKind) = layerController.selectToolFromHub(kind)
    fun selectToolById(toolId: StudioToolId) = layerController.selectToolById(toolId)
    fun beginToolSession(label: String? = null) = layerController.beginToolSession(label)
    fun applyToolSession() = layerController.applyToolSession()
    fun cancelToolSession() = layerController.cancelToolSession()
    fun selectStylePreset(styleId: String) {
        val state = _uiState.value
        val nodeId = state.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind == EditNodeKind.HDR_SCAPE) {
            val currentStrength = node.floatParam(EditGraph.PARAM_STYLE_STRENGTH, 0f)
            var next = graph.updateParameter(
                nodeId,
                EditGraph.PARAM_STYLE_ID,
                com.example.core.graph.NodeParamValue.StringValue(styleId)
            )
            if (currentStrength < 0.005f) {
                next = next.updateParameter(
                    nodeId,
                    EditGraph.PARAM_STYLE_STRENGTH,
                    com.example.core.graph.NodeParamValue.FloatValue(0.55f)
                )
            }
            historyManager.commit(next, actionLabel = "${node.label}: $styleId")
            syncHistoryToUiState(scheduleAutoSave = true)
            return
        }
        if (!com.example.core.imaging.StyleToolEngine.isStyleToolKind(node.kind)) return
        val next = graph.updateParameter(
            nodeId,
            EditGraph.PARAM_STYLE_ID,
            com.example.core.graph.NodeParamValue.StringValue(styleId)
        )
        historyManager.commit(next, actionLabel = "${node.label}: $styleId")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun randomizeStyleSeed() {
        val state = _uiState.value
        val nodeId = state.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (!com.example.core.imaging.StyleToolEngine.isStyleToolKind(node.kind)) return
        val currentSeed = node.intParam(EditGraph.PARAM_STYLE_SEED, com.example.core.imaging.StyleToolEngine.DEFAULT_SEED)
        val nextSeed = ((currentSeed * 1103515245L + 12345L) and 0x7FFFFFFFL).toInt().coerceAtLeast(1)
        val next = graph.updateParameter(
            nodeId,
            EditGraph.PARAM_STYLE_SEED,
            com.example.core.graph.NodeParamValue.IntValue(nextSeed)
        )
        historyManager.commit(next, actionLabel = "${node.label}: Randomize seed")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun updateBrushAdjustParams(params: com.example.core.imaging.BrushAdjustParams) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.BRUSH_ADJUST) return
        val nextNodes = graph.nodes.map {
            if (it.id == nodeId) it.copy(parameters = params.toNodeParameters()) else it
        }
        historyManager.commit(graph.copy(nodes = nextNodes), actionLabel = "Brush adjust")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun undoBrushAdjustStroke() {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.BRUSH_ADJUST) return
        val current = com.example.core.imaging.BrushAdjustParams.fromNode(node)
        updateBrushAdjustParams(com.example.core.imaging.BrushAdjustEngine.undoLastStroke(current))
    }

    fun attachDoubleExposureAsset(asset: com.example.core.storage.ImportedOverlayAsset) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.DOUBLE_EXPOSURE) return
        val current = com.example.core.imaging.DoubleExposureParams.fromNode(node)
        val updated = current.copy(
            assetId = asset.assetId,
            overlayAspect = asset.aspectRatio,
            centerX = 0.5f,
            centerY = 0.5f,
            scale = 1.0f,
            rotationDeg = 0f
        )
        val nextNodes = graph.nodes.map {
            if (it.id == nodeId) it.copy(parameters = updated.toNodeParameters()) else it
        }
        historyManager.commit(graph.copy(nodes = nextNodes), actionLabel = "Double Exposure: photo")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun updateDoubleExposureParams(
        params: com.example.core.imaging.DoubleExposureParams,
        coalesce: Boolean = true
    ) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.DOUBLE_EXPOSURE) return
        val nextNodes = graph.nodes.map {
            if (it.id == nodeId) it.copy(parameters = params.sanitized().toNodeParameters()) else it
        }
        historyManager.commit(
            graph.copy(nodes = nextNodes),
            actionLabel = "Double Exposure",
            coalesceSameAction = coalesce
        )
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun setDoubleExposureBlendMode(mode: BlendMode) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.DOUBLE_EXPOSURE) return
        setNodeBlendMode(nodeId, mode)
    }

    fun showEditorMessage(message: String) {
        viewModelScope.launch {
            _effects.emit(EditorEffect.ShowMessage(message))
        }
    }

    fun updateExpandParams(
        params: com.example.core.imaging.ExpandParams,
        coalesce: Boolean = true
    ) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.CANVAS_EXPAND) return
        val nextNodes = graph.nodes.map {
            if (it.id == nodeId) it.copy(parameters = params.sanitized().toNodeParameters()) else it
        }
        historyManager.commit(
            graph.copy(nodes = nextNodes),
            actionLabel = "Expand",
            coalesceSameAction = coalesce
        )
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun resetExpandParams() {
        updateExpandParams(com.example.core.imaging.ExpandParams(), coalesce = false)
    }

    fun applyExpandWithRemap(srcWidth: Int, srcHeight: Int) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.CANVAS_EXPAND) return
        val params = com.example.core.imaging.ExpandParams.fromNode(node)
        if (params.isNeutral) return
        val layout = com.example.core.imaging.CanvasExpandEngine.computeExpandedSize(srcWidth, srcHeight, params)
        val remapped = com.example.core.imaging.CanvasExpandEngine.remapGraphForCanvasExpand(graph, layout)
        historyManager.commit(remapped, actionLabel = "Apply Expand")
        syncHistoryToUiState(scheduleAutoSave = true)
        showEditorMessage("Expanded to ${layout.newW} × ${layout.newH} px")
    }

    fun updatePortraitParams(
        params: com.example.core.imaging.PortraitRetouchParams,
        coalesce: Boolean = true,
        actionLabel: String = "Portrait"
    ) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.PORTRAIT_RETOUCH) return
        val nextNodes = graph.nodes.map {
            if (it.id == nodeId) it.copy(parameters = params.sanitized().toNodeParameters()) else it
        }
        historyManager.commit(
            graph.copy(nodes = nextNodes),
            actionLabel = actionLabel,
            coalesceSameAction = coalesce
        )
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun selectPortraitStyle(preset: com.example.core.imaging.PortraitStylePreset) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val node = historyManager.state().currentGraph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.PORTRAIT_RETOUCH) return
        val cur = com.example.core.imaging.PortraitRetouchParams.fromNode(node)
        updatePortraitParams(cur.withStyle(preset), coalesce = false, actionLabel = "Portrait: ${preset.label}")
    }

    fun setPortraitFaces(faces: List<com.example.core.imaging.PortraitFaceRegion>) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val node = historyManager.state().currentGraph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.PORTRAIT_RETOUCH) return
        val cur = com.example.core.imaging.PortraitRetouchParams.fromNode(node)
        val nextIdx = if (faces.isEmpty()) com.example.core.imaging.PortraitRetouchParams.ALL_FACES
        else cur.selectedFaceIndex.coerceIn(-1, faces.lastIndex)
        // Updating detected contours should not pollute undo history unnecessarily when unchanged.
        if (cur.faces == faces) return
        val nextNodes = historyManager.state().currentGraph.nodes.map {
            if (it.id == nodeId) it.copy(
                parameters = cur.copy(
                    faces = faces,
                    selectedFaceIndex = nextIdx,
                    useManualRegion = if (faces.isNotEmpty()) false else cur.useManualRegion
                ).sanitized().toNodeParameters()
            ) else it
        }
        historyManager.commit(
            historyManager.state().currentGraph.copy(nodes = nextNodes),
            actionLabel = "Portrait Detect",
            coalesceSameAction = true
        )
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun selectPortraitFaceIndex(index: Int) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val node = historyManager.state().currentGraph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.PORTRAIT_RETOUCH) return
        val cur = com.example.core.imaging.PortraitRetouchParams.fromNode(node)
        updatePortraitParams(cur.copy(selectedFaceIndex = index), coalesce = false, actionLabel = "Portrait Face")
    }

    fun setPortraitUseManualRegion(useManual: Boolean) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val node = historyManager.state().currentGraph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.PORTRAIT_RETOUCH) return
        val cur = com.example.core.imaging.PortraitRetouchParams.fromNode(node)
        updatePortraitParams(cur.copy(useManualRegion = useManual), coalesce = false, actionLabel = "Portrait Region")
    }

    fun selectGrainyFilmStyle(style: com.example.core.imaging.GrainyFilmStyle) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.FILM_GRAIN) return
        val strength = node.floatParam(EditGraph.PARAM_GRAIN_STYLE_STRENGTH, 0.8f).let { if (it <= 0.01f) 0.8f else it }
        val updatedNode = com.example.core.imaging.GrainyFilmCatalog.applyStyleToNode(node, style, strength)
        val next = graph.copy(nodes = graph.nodes.map { if (it.id == nodeId) updatedNode else it })
        historyManager.commit(next, actionLabel = "Film Look: ${style.label}")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun updateGrainyFilmParam(key: String, value: com.example.core.graph.NodeParamValue) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val graph = historyManager.state().currentGraph
        val node = graph.findNode(nodeId) ?: return
        if (node.kind != EditNodeKind.FILM_GRAIN) return
        val next = graph.updateParameter(nodeId, key, value)
        historyManager.commit(next, actionLabel = "Film Look", coalesceSameAction = true)
        syncHistoryToUiState(scheduleAutoSave = true)
    }
    fun selectParameterIndex(index: Int) = layerController.selectParameterIndex(index)
    fun selectCurveChannel(channel: CurveChannel) = layerController.selectCurveChannel(channel)
    fun selectColorWheelZone(zone: ColorWheelZone) = layerController.selectColorWheelZone(zone)
    fun selectHslBand(band: HslBand) = layerController.selectHslBand(band)
    fun toggleCurveMiniGraph() = layerController.toggleCurveMiniGraph()
    fun applyActiveParameterValue(value: Float) = layerController.applyActiveParameterValue(value)
    fun resetActiveParameter() = layerController.resetActiveParameter()
    fun beginParameterDragSession() = layerController.beginParameterDragSession()
    fun endParameterDragSession() = layerController.endParameterDragSession()
    fun onGestureStarted(axisLock: GestureAxisLock) = layerController.onGestureStarted(axisLock)
    fun onGestureEnded() = layerController.onGestureEnded()
    fun hideParamHud() = layerController.hideParamHud()
    fun toggleInteractionMode() = layerController.toggleInteractionMode()
    fun updateViewport(viewport: CanvasViewportState) = layerController.updateViewport(viewport)
    fun resetViewport() = layerController.resetViewport()
    fun toggleNodeEnabled(nodeId: EditNodeId) = layerController.toggleNodeEnabled(nodeId)
    fun adjustNodeOpacity(nodeId: EditNodeId, delta: Float) = layerController.adjustNodeOpacity(nodeId, delta)
    fun removeLayerNode(nodeId: EditNodeId) = layerController.removeLayerNode(nodeId)
    fun setNodeBlendMode(nodeId: EditNodeId, blendMode: BlendMode) = layerController.setNodeBlendMode(nodeId, blendMode)
    fun moveNode(nodeId: EditNodeId, delta: Int) = layerController.moveNode(nodeId, delta)
    fun resetNode(nodeId: EditNodeId) = layerController.resetNode(nodeId)
    fun resetAllNodes() = layerController.resetAllNodes()
    fun undo() = layerController.undo()
    fun redo() = layerController.redo()
    fun toggleBeforeAfter() = layerController.toggleBeforeAfter()
    fun setHoldBeforeAfter(holding: Boolean) = layerController.setHoldBeforeAfter(holding)
    fun openSheet(sheet: EditorActiveSheet): Unit = layerController.openSheet(sheet)
    fun dismissSheet(): Unit = layerController.dismissSheet()
    fun toggleGridOverlay() = layerController.toggleGridOverlay()
    fun toggleTelemetryHud() = layerController.toggleTelemetryHud()
    fun dismissExifInspector() = layerController.dismissExifInspector()

    // --- Delegated Tool Operations (Curves, Geometry, Healing, U-Points, Auto) ---

    fun upsertActiveCurvePoint(x: Float, y: Float) = toolController.upsertActiveCurvePoint(x, y)
    fun removeActiveCurvePoint(index: Int) = toolController.removeActiveCurvePoint(index)
    fun resetActiveCurveChannel() = toolController.resetActiveCurveChannel()
    fun updateCropRect(rect: NormalizedCropRect) = toolController.updateCropRect(rect)
    fun selectCropAspectRatio(ratio: CropAspectRatio) = toolController.selectCropAspectRatio(ratio)
    fun swapCropAspectOrientation() = toolController.swapCropAspectOrientation()
    fun rotateGeometry90() = toolController.rotateGeometry90()
    fun toggleFlipHorizontal() = toolController.toggleFlipHorizontal()
    fun toggleFlipVertical() = toolController.toggleFlipVertical()
    fun toggleAutoCropFraming() = toolController.toggleAutoCropFraming()
    fun toggleCropFrameOverlay() = toolController.toggleCropFrameOverlay()
    fun addHealStroke(startU: Float, startV: Float, endU: Float, endV: Float) =
        toolController.addHealStroke(startU, startV, endU, endV)
    fun updateHealStrokeSource(strokeIndex: Int, sourceU: Float, sourceV: Float) =
        toolController.updateHealStrokeSource(strokeIndex, sourceU, sourceV)
    fun selectHealStroke(index: Int) = toolController.selectHealStroke(index)
    fun deleteSelectedHealStroke() = toolController.deleteSelectedHealStroke()
    fun setHealMode(mode: HealMode) = toolController.setHealMode(mode)
    fun adjustHealBrush(radiusDelta: Float = 0f, featherDelta: Float = 0f, opacityDelta: Float = 0f) =
        toolController.adjustHealBrush(radiusDelta, featherDelta, opacityDelta)
    fun toggleHealPinsOverlay() = toolController.toggleHealPinsOverlay()
    fun sampleLinearColorAtCanvasUv(u: Float, v: Float): Triple<Float, Float, Float> =
        toolController.sampleLinearColorAtCanvasUv(u, v)
    fun addSelectivePointAt(u: Float, v: Float) = toolController.addSelectivePointAt(u, v)
    fun moveSelectivePoint(index: Int, u: Float, v: Float, resampleColor: Boolean = true) =
        toolController.moveSelectivePoint(index, u, v, resampleColor)
    fun resizeSelectivePoint(index: Int, radius: Float) = toolController.resizeSelectivePoint(index, radius)
    fun selectSelectivePoint(index: Int) = toolController.selectSelectivePoint(index)
    fun toggleSelectivePointEnabled(index: Int) = toolController.toggleSelectivePointEnabled(index)
    fun duplicateSelectedSelectivePoint() = toolController.duplicateSelectedSelectivePoint()
    fun removeSelectedSelectivePoint() = toolController.removeSelectedSelectivePoint()
    fun toggleSelectivePinsOverlay() = toolController.toggleSelectivePinsOverlay()
    fun applyAutoToActiveNode() = toolController.applyAutoToActiveNode()

    // --- Delegated Masking & Smart Segmentation Operations ---

    fun updateNodeMask(nodeId: EditNodeId, preset: StudioMaskPreset, inverted: Boolean, feather: Float) =
        maskController.updateNodeMask(nodeId, preset, inverted, feather)
    fun enterMaskMode(nodeId: EditNodeId? = null, initialComponentId: String? = null) =
        maskController.enterMaskMode(nodeId, initialComponentId)
    fun enterMaskRefineMode(nodeId: EditNodeId? = null) = maskController.enterMaskRefineMode(nodeId)
    fun exitMaskMode() = maskController.exitMaskMode()
    fun selectMaskTool(tool: MaskToolMode) = maskController.selectMaskTool(tool)
    fun addMaskComponentForActiveTool(combineMode: MaskCombineMode = MaskCombineMode.ADD) =
        maskController.addMaskComponentForActiveTool(combineMode)
    fun generateOrSelectSmartMask(
        nodeId: EditNodeId? = null,
        target: SubjectMaskTarget,
        combineMode: MaskCombineMode = MaskCombineMode.ADD,
        forceNewLayer: Boolean = false,
        forceRecompute: Boolean = false
    ) = maskController.generateOrSelectSmartMask(nodeId, target, combineMode, forceNewLayer, forceRecompute)
    fun setActiveSubjectMaskTarget(target: SubjectMaskTarget) = maskController.setActiveSubjectMaskTarget(target)
    fun regenerateActiveSmartMask() = maskController.regenerateActiveSmartMask()
    fun selectMaskComponent(componentId: String) = maskController.selectMaskComponent(componentId)
    fun selectMaskRefinementParam(index: Int) = maskController.selectMaskRefinementParam(index)
    fun applyActiveMaskRefinementValue(value: Float) = maskController.applyActiveMaskRefinementValue(value)
    fun updateActiveMaskRefinement(transform: (MaskRefinementParams) -> MaskRefinementParams) =
        maskController.updateActiveMaskRefinement(transform)
    fun resetActiveMaskRefinement() = maskController.resetActiveMaskRefinement()
    fun updateActiveRadialMask(transform: (MaskComponent.RadialGradient) -> MaskComponent.RadialGradient) =
        maskController.updateActiveRadialMask(transform)
    fun updateActiveLinearMask(transform: (MaskComponent.LinearGradient) -> MaskComponent.LinearGradient) =
        maskController.updateActiveLinearMask(transform)
    fun updateActiveLuminanceRange(transform: (MaskComponent.LuminanceRange) -> MaskComponent.LuminanceRange) =
        maskController.updateActiveLuminanceRange(transform)
    fun applyLuminanceRangePreset(preset: MaskComponent.LuminanceRange) =
        maskController.applyLuminanceRangePreset(preset)
    fun updateActiveColorRange(transform: (MaskComponent.ColorRange) -> MaskComponent.ColorRange) =
        maskController.updateActiveColorRange(transform)
    fun pickColorRangeSample(u: Float, v: Float) = maskController.pickColorRangeSample(u, v)
    fun addMaskBrushStroke(rawPoints: List<MaskBrushPoint>) = maskController.addMaskBrushStroke(rawPoints)
    fun undoLastMaskBrushStroke() = maskController.undoLastMaskBrushStroke()
    fun setLassoPoints(points: List<MaskBrushPoint>, isPolygonMode: Boolean) =
        maskController.setLassoPoints(points, isPolygonMode)
    fun setLassoPolygonMode(isPolygonMode: Boolean) = maskController.setLassoPolygonMode(isPolygonMode)
    fun updateActiveShapeMask(transform: (MaskComponent.Shape) -> MaskComponent.Shape) =
        maskController.updateActiveShapeMask(transform)
    fun pickMagicWandSeed(u: Float, v: Float) = maskController.pickMagicWandSeed(u, v)
    fun updateMagicWandParams(
        tolerance: Float? = null,
        contiguous: Boolean? = null,
        feather: Float? = null
    ) = maskController.updateMagicWandParams(tolerance, contiguous, feather)
    fun toggleMaskOverlay() = maskController.toggleMaskOverlay()
    fun toggleActiveMaskInvert() = maskController.toggleActiveMaskInvert()
    fun setActiveMaskCombineMode(mode: MaskCombineMode) = maskController.setActiveMaskCombineMode(mode)
    fun adjustActiveMaskFeather(delta: Float) = maskController.adjustActiveMaskFeather(delta)
    fun adjustActiveMaskOpacity(delta: Float) = maskController.adjustActiveMaskOpacity(delta)
    fun adjustMaskBrushSettings(
        sizeDelta: Float = 0f,
        featherDelta: Float = 0f,
        flowDelta: Float = 0f,
        opacityDelta: Float = 0f
    ) = maskController.adjustMaskBrushSettings(sizeDelta, featherDelta, flowDelta, opacityDelta)
    fun toggleMaskComponentEnabled(nodeId: EditNodeId, componentId: String) =
        maskController.toggleMaskComponentEnabled(nodeId, componentId)
    fun toggleMaskComponentInverted(nodeId: EditNodeId, componentId: String) =
        maskController.toggleMaskComponentInverted(nodeId, componentId)
    fun renameMaskComponent(nodeId: EditNodeId, componentId: String, newLabel: String) =
        maskController.renameMaskComponent(nodeId, componentId, newLabel)
    fun setMaskComponentCombineMode(nodeId: EditNodeId, componentId: String, mode: MaskCombineMode) =
        maskController.setMaskComponentCombineMode(nodeId, componentId, mode)
    fun duplicateMaskComponent(nodeId: EditNodeId, componentId: String) =
        maskController.duplicateMaskComponent(nodeId, componentId)
    fun removeMaskComponent(nodeId: EditNodeId, componentId: String) =
        maskController.removeMaskComponent(nodeId, componentId)
    fun toggleGlobalMaskInverted(nodeId: EditNodeId) = maskController.toggleGlobalMaskInverted(nodeId)
    fun adjustGlobalMaskOpacity(nodeId: EditNodeId, delta: Float) =
        maskController.adjustGlobalMaskOpacity(nodeId, delta)
    fun clearNodeMask(nodeId: EditNodeId) = maskController.clearNodeMask(nodeId)
    fun clearActiveNodeMask() = maskController.clearActiveNodeMask()

    // --- Delegated Common Layer Operations ---

    fun selectActiveLayer(layerId: String?) = commonLayerController.selectActiveLayer(layerId)
    fun showNewLayerMenu() = commonLayerController.showNewLayerMenu()
    fun dismissNewLayerMenu() = commonLayerController.dismissNewLayerMenu()
    fun createLayerWithSubjectMask(target: SubjectMaskTarget) = commonLayerController.createLayerWithSubjectMask(target)
    fun createLayerWithToolMask(toolMode: MaskToolMode) = commonLayerController.createLayerWithToolMask(toolMode)
    fun editLayerMask(layerId: String) = commonLayerController.editLayerMask(layerId)
    fun toggleActiveLayerOverlay() = commonLayerController.toggleActiveLayerOverlay()
    fun toggleLayerVisibility(layerId: String) = commonLayerController.toggleLayerVisibility(layerId)
    fun toggleLayerInverted(layerId: String) = commonLayerController.toggleLayerInverted(layerId)
    fun setLayerOpacity(layerId: String, opacity: Float) = commonLayerController.setLayerOpacity(layerId, opacity)
    fun requestRenameLayer(layerId: String) = commonLayerController.requestRenameLayer(layerId)
    fun dismissRenameLayer() = commonLayerController.dismissRenameLayer()
    fun confirmRenameLayer(layerId: String, newName: String) = commonLayerController.confirmRenameLayer(layerId, newName)
    fun requestOpacityDialog(layerId: String) = commonLayerController.requestOpacityDialog(layerId)
    fun dismissOpacityDialog() = commonLayerController.dismissOpacityDialog()
    fun duplicateLayer(layerId: String) = commonLayerController.duplicateLayer(layerId)
    fun requestDeleteLayer(layerId: String) = commonLayerController.requestDeleteLayer(layerId)
    fun dismissDeleteLayer() = commonLayerController.dismissDeleteLayer()
    fun confirmDeleteLayer(layerId: String) = commonLayerController.confirmDeleteLayer(layerId)
    fun reorderLayers(fromIndex: Int, toIndex: Int) = commonLayerController.reorderLayers(fromIndex, toIndex)
    fun notifyGlobalOnlyBlocked() = commonLayerController.notifyGlobalOnlyBlocked()

    // --- Delegated Looks, Film Simulations & Custom Presets ---

    fun toggleLooksMode() = lookPresetController.toggleLooksMode()
    fun enterLooksMode() = lookPresetController.enterLooksMode()
    fun exitLooksMode() = lookPresetController.exitLooksMode()
    fun selectLookPackCategory(category: LookPackCategory) = lookPresetController.selectLookPackCategory(category)
    fun applyStudioLook(
        look: StudioLookPreset,
        strength: Float = StudioLookEngine.DEFAULT_LOOK_STRENGTH
    ) = lookPresetController.applyStudioLook(look, strength)
    fun toggleFavoriteLook(lookId: String) = lookPresetController.toggleFavoriteLook(lookId)
    fun adjustActiveLookStrength(strength: Float) = lookPresetController.adjustActiveLookStrength(strength)
    fun stepLookFromCanvasGesture(menuIndex: Int) = lookPresetController.stepLookFromCanvasGesture(menuIndex)
    fun clearActiveLook(emitMessage: Boolean = true) = lookPresetController.clearActiveLook(emitMessage)
    fun openSavePresetDialog() = lookPresetController.openSavePresetDialog()
    fun dismissSavePresetDialog() = lookPresetController.dismissSavePresetDialog()
    fun saveCurrentAsCustomPreset(name: String, subtitle: String) =
        lookPresetController.saveCurrentAsCustomPreset(name, subtitle)
    fun openManageCustomPreset(preset: StudioLookPreset) = lookPresetController.openManageCustomPreset(preset)
    fun dismissManageCustomPreset() = lookPresetController.dismissManageCustomPreset()
    fun renameCustomPreset(presetId: String, newName: String) = lookPresetController.renameCustomPreset(presetId, newName)
    fun updateCustomPresetFromCurrent(presetId: String) = lookPresetController.updateCustomPresetFromCurrent(presetId)
    fun deleteCustomPreset(presetId: String) = lookPresetController.deleteCustomPreset(presetId)
    fun openPresetPackDialog() = lookPresetController.openPresetPackDialog()
    fun dismissPresetPackDialog() = lookPresetController.dismissPresetPackDialog()
    fun prepareSinglePresetExport(preset: StudioLookPreset) = lookPresetController.prepareSinglePresetExport(preset)
    fun completeSinglePresetExport(destinationUri: Uri) = lookPresetController.completeSinglePresetExport(destinationUri)
    fun exportPresetBackupPack(destinationUri: Uri) = lookPresetController.exportPresetBackupPack(destinationUri)
    fun inspectPresetPackUri(sourceUri: Uri) = lookPresetController.inspectPresetPackUri(sourceUri)
    fun selectPresetImportStrategy(strategy: PresetImportConflictStrategy) =
        lookPresetController.selectPresetImportStrategy(strategy)
    fun confirmPresetImport() = lookPresetController.confirmPresetImport()
    fun dismissPresetImportPreview() = lookPresetController.dismissPresetImportPreview()
    fun importLookFromVerifiedJson(json: String, displayName: String) =
        lookPresetController.importLookFromVerifiedJson(json, displayName)

    // --- Delegated Snapshots, Favorites, .pxe Persistence & Draft Recovery ---

    fun createSnapshot(name: String) = projectController.createSnapshot(name)
    fun renameSnapshot(snapshotId: String, newName: String) = projectController.renameSnapshot(snapshotId, newName)
    fun compareSnapshot(snapshotId: String) = projectController.compareSnapshot(snapshotId)
    fun clearSnapshotComparison() = projectController.clearSnapshotComparison()
    fun restoreSnapshot(snapshotId: String) = projectController.restoreSnapshot(snapshotId)
    fun deleteSnapshot(snapshotId: String) = projectController.deleteSnapshot(snapshotId)
    fun toggleFavorite() = projectController.toggleFavorite()
    fun exportPxeRecipe(destinationUri: Uri) = projectController.exportPxeRecipe(destinationUri)
    fun importPxeRecipe(sourceUri: Uri) = projectController.importPxeRecipe(sourceUri)
    fun dismissRecoveryBanner() = projectController.dismissRecoveryBanner()
    fun revertRecoveredDraftToOriginal() = projectController.revertRecoveredDraftToOriginal()
    fun flushPendingDraftSave() {
        val hState = historyManager.state()
        stateStore.saveGraphAndCompare(hState.currentGraph, hState.showBeforeOriginal)
        projectController.flushPendingDraftSave()
    }
    fun togglePinDraft() = projectController.togglePinDraft()
    fun openExifInspector() = projectController.openExifInspector()

    // --- Overlay Stage: Frames & Borders ---

    fun updateFrameParams(params: FrameBorderParams) {
        val current = historyManager.state().currentGraph
        val existing = current.nodes.firstOrNull { it.kind == EditNodeKind.FRAME_BORDER }
        val node = (existing ?: EditGraph.defaultNodeForKind(EditNodeKind.FRAME_BORDER, EditNodeId("node_frame"))).copy(
            isEnabled = params.enabled,
            parameters = params.toParameters()
        )
        val next = if (existing != null) {
            current.updateNode(node.id) { node }
        } else {
            current.addNode(node)
        }
        historyManager.commit(next, actionLabel = "Frame: ${params.style.displayName}", coalesceSameAction = true)
        syncHistoryToUiState(true)
    }

    fun resetFrameParams() {
        updateFrameParams(FrameBorderParams(enabled = false))
    }

    // --- Overlay Stage: Text Overlays & Saved Text Styles ---

    private fun commitTextItems(items: List<TextOverlayItem>, actionLabel: String, coalesce: Boolean = true) {
        val current = historyManager.state().currentGraph
        val existing = current.nodes.firstOrNull { it.kind == EditNodeKind.TEXT_OVERLAY }
        val sanitized = items.map { it.sanitized() }
        val node = (existing ?: EditGraph.defaultNodeForKind(EditNodeKind.TEXT_OVERLAY, EditNodeId("node_text"))).copy(
            isEnabled = sanitized.isNotEmpty(),
            parameters = TextOverlayCodec.toNodeParameters(sanitized)
        )
        val next = if (existing != null) {
            current.updateNode(node.id) { node }
        } else {
            current.addNode(node)
        }
        historyManager.commit(next, actionLabel = actionLabel, coalesceSameAction = coalesce)
        syncHistoryToUiState(true)
    }

    private fun currentTextItems(): List<TextOverlayItem> {
        val node = historyManager.state().currentGraph.nodes.firstOrNull { it.kind == EditNodeKind.TEXT_OVERLAY }
        return if (node != null) TextOverlayCodec.decodeItems(node.stringParam(EditGraph.PARAM_TEXT_ITEMS_JSON, "[]")) else emptyList()
    }

    fun selectTextItem(itemId: String?) {
        _uiState.update { it.copy(selectedTextItemId = itemId) }
    }

    fun addTextItem(item: TextOverlayItem) {
        val fresh = item.copy(id = "txt_${UUID.randomUUID().toString().take(8)}").sanitized()
        val updated = currentTextItems() + fresh
        commitTextItems(updated, actionLabel = "Add Text", coalesce = false)
        _uiState.update { it.copy(selectedTextItemId = fresh.id) }
    }

    fun updateTextItem(item: TextOverlayItem) {
        val clean = item.sanitized()
        val existing = currentTextItems()
        val updated = if (existing.any { it.id == clean.id }) {
            existing.map { if (it.id == clean.id) clean else it }
        } else {
            existing + clean
        }
        commitTextItems(updated, actionLabel = "Edit Text", coalesce = true)
        _uiState.update { it.copy(selectedTextItemId = clean.id) }
    }

    fun duplicateTextItem(itemId: String) {
        val existing = currentTextItems()
        val source = existing.firstOrNull { it.id == itemId } ?: return
        val copy = source.copy(
            id = "txt_${UUID.randomUUID().toString().take(8)}",
            posX = (source.posX + 0.04f).coerceIn(0.02f, 0.98f),
            posY = (source.posY + 0.04f).coerceIn(0.02f, 0.98f)
        ).sanitized()
        commitTextItems(existing + copy, actionLabel = "Duplicate Text", coalesce = false)
        _uiState.update { it.copy(selectedTextItemId = copy.id) }
    }

    fun deleteTextItem(itemId: String) {
        val remaining = currentTextItems().filterNot { it.id == itemId }
        commitTextItems(remaining, actionLabel = "Delete Text", coalesce = false)
        _uiState.update {
            it.copy(
                selectedTextItemId = remaining.lastOrNull()?.id,
                editingTextItemId = if (it.editingTextItemId == itemId) null else it.editingTextItemId
            )
        }
    }

    fun requestEditTextItem(item: TextOverlayItem) {
        _uiState.update { it.copy(selectedTextItemId = item.id, editingTextItemId = item.id) }
    }

    fun dismissEditTextItem() {
        _uiState.update { it.copy(editingTextItemId = null) }
    }

    fun saveCustomTextStyle(preset: TextStylePreset) {
        viewModelScope.launch {
            settingsRepository.saveCustomTextStyle(preset)
            _effects.tryEmit(EditorEffect.ShowMessage("Saved style \"${preset.name}\""))
        }
    }

    fun deleteCustomTextStyle(presetId: String) {
        viewModelScope.launch {
            settingsRepository.deleteCustomTextStyle(presetId)
        }
    }

    fun setPinnedToolIds(ids: List<StudioToolId>) {
        viewModelScope.launch {
            settingsRepository.setPinnedToolIds(ids)
        }
    }

    fun resetPinnedToolIds() {
        viewModelScope.launch {
            settingsRepository.resetPinnedToolIds()
        }
    }

    // --- Optical Blur Nodes: Lens Blur & Motion Blur ---

    fun updateLensBlurParams(params: com.example.core.imaging.LensBlurParams) {
        val current = historyManager.state().currentGraph
        val existing = current.nodes.firstOrNull { it.kind == EditNodeKind.LENS_BLUR }
        val node = (existing ?: EditGraph.defaultNodeForKind(EditNodeKind.LENS_BLUR, EditNodeId("node_lens_blur"))).copy(
            isEnabled = !params.isNeutral(),
            parameters = params.toParameters()
        )
        val next = if (existing != null) {
            current.updateNode(node.id) { node }
        } else {
            current.addNode(node)
        }
        historyManager.commit(next, actionLabel = "Lens Blur", coalesceSameAction = true)
        syncHistoryToUiState(true)
    }

    fun resetLensBlurParams() {
        updateLensBlurParams(com.example.core.imaging.LensBlurParams())
    }

    fun updateMotionBlurParams(params: com.example.core.imaging.MotionBlurParams) {
        val current = historyManager.state().currentGraph
        val existing = current.nodes.firstOrNull { it.kind == EditNodeKind.MOTION_BLUR }
        val node = (existing ?: EditGraph.defaultNodeForKind(EditNodeKind.MOTION_BLUR, EditNodeId("node_motion_blur"))).copy(
            isEnabled = !params.isNeutral(),
            parameters = params.toParameters()
        )
        val next = if (existing != null) {
            current.updateNode(node.id) { node }
        } else {
            current.addNode(node)
        }
        historyManager.commit(next, actionLabel = "Motion Blur", coalesceSameAction = true)
        syncHistoryToUiState(true)
    }

    fun resetMotionBlurParams() {
        updateMotionBlurParams(com.example.core.imaging.MotionBlurParams())
    }

    // --- Delegated Single/Batch Export & History Operations ---

    fun openExportSheet() = exportController.openExportSheet()
    fun selectExportPreset(preset: ExportPresetProfile) = exportController.selectExportPreset(preset)
    fun updateExportOptions(transform: (ExportOptions) -> ExportOptions) =
        exportController.updateExportOptions(transform)
    fun startMediaStoreExport() = exportController.startMediaStoreExport()
    fun startSafExport(destinationUri: Uri) = exportController.startSafExport(destinationUri)
    fun cancelExport() = exportController.cancelExport()
    fun queueBatchPhotosForCurrentEdit(uris: List<Uri>) = exportController.queueBatchPhotosForCurrentEdit(uris)
    fun startBatchApplyExport() = exportController.startBatchApplyExport()
    fun cancelBatchExport() = exportController.cancelBatchExport()
    fun selectHistoryFilter(filter: ExportHistoryFilter) = exportController.selectHistoryFilter(filter)
    fun deleteExportHistoryEntry(id: Long) = exportController.deleteExportHistoryEntry(id)
    fun clearExportHistory() = exportController.clearExportHistory()

    // --- Delegated AI Restoration Operations ---

    fun selectAiRestoreMode(mode: AiRestoreMode) = aiRestoreController.selectMode(mode)
    fun runAiRestorePass() = aiRestoreController.runRestorationPass()
    fun confirmAiRestoreBenchmarkRun() = aiRestoreController.confirmPendingRestoreRun()
    fun dismissAiRestoreBenchmarkRun() = aiRestoreController.dismissPendingRestoreRun()
    fun cancelAiRestorePass() = aiRestoreController.cancelRunningPass(unloadAfter = false)
    fun toggleAiRestoreBypass() = aiRestoreController.toggleBypass()

    // --- Delegated Optics Operations (Auto CA, Embedded DNG Profile, Distortion, Vignette) ---

    fun toggleAutoChromaticAberration(enabled: Boolean) = opticsController.toggleAutoChromaticAberration(enabled)
    fun setOpticsCaParam(key: String, value: Float) = opticsController.setOpticsCaParam(key, value)
    fun toggleEmbeddedLensProfile(enabled: Boolean) = opticsController.toggleLensProfile(enabled)
    fun refreshLensProfileMatch() = opticsController.refreshLensProfileMatch()
    fun openLensProfilePicker() = opticsController.openLensProfilePicker()
    fun dismissLensProfilePicker() = opticsController.dismissLensProfilePicker()
    fun searchLensProfiles(query: String) = opticsController.searchLensProfiles(query)
    fun selectLensProfile(entry: LensProfileEntry) = opticsController.selectLensProfile(entry)
    fun clearLensProfileSelection() = opticsController.clearLensProfileSelection()
    fun importLensProfileXml(uri: android.net.Uri) = opticsController.importLensProfileXml(uri)
    fun removeImportedLensProfile(fileName: String) = opticsController.removeImportedLensProfile(fileName)
    fun setLensDistortion(value: Float) = opticsController.setLensDistortion(value)
    fun setOpticsVignette(value: Float) = opticsController.setOpticsVignette(value)
    fun resetOptics() = opticsController.resetOptics()

    // --- Copy, Paste & Sync Edits ---

    fun openCopyEditsDialog() {
        _uiState.update { it.copy(isCopyEditsDialogVisible = true) }
    }

    fun dismissCopyEditsDialog() {
        _uiState.update { it.copy(isCopyEditsDialogVisible = false) }
    }

    fun confirmCopyEdits(options: CopyEditsOptions) {
        val currentGraph = historyManager.state().currentGraph
        val sourceLabel = (_uiState.value.canvasState as? EditorCanvasState.Ready)?.displayName
            .orEmpty()
            .ifBlank { photoUriString.substringAfterLast('/').ifBlank { "Photo" } }
        val payload = EditClipboardEngine.copyFromGraph(
            sourceGraph = currentGraph,
            sourceLabel = sourceLabel,
            options = options
        )
        _uiState.update {
            it.copy(
                copyEditsOptions = options,
                isCopyEditsDialogVisible = false
            )
        }
        viewModelScope.launch {
            settingsRepository.setCopyEditsOptionsJson(EditClipboardCodec.encodeOptions(options))
            if (payload.nodeCount > 0) {
                settingsRepository.setEditClipboardJson(EditClipboardCodec.encodePayload(payload))
                _uiState.update { it.copy(editClipboard = payload) }
                _effects.emit(
                    EditorEffect.ShowStringRes(
                        R.string.copy_edits_copied_toast,
                        listOf(payload.sourceLabel, payload.nodeCount)
                    )
                )
            } else {
                _effects.emit(EditorEffect.ShowStringRes(R.string.copy_edits_nothing_selected))
            }
        }
    }

    fun openPasteEditsDialog() {
        if (_uiState.value.editClipboard == null) return
        _uiState.update { it.copy(isPasteEditsDialogVisible = true) }
    }

    fun dismissPasteEditsDialog() {
        _uiState.update { it.copy(isPasteEditsDialogVisible = false) }
    }

    fun confirmPasteEdits(mode: EditPasteMode) {
        val clipboard = _uiState.value.editClipboard ?: return
        val currentGraph = historyManager.state().currentGraph
        val result = EditClipboardEngine.pasteIntoGraph(
            targetGraph = currentGraph,
            payload = clipboard,
            mode = mode
        )
        _uiState.update { it.copy(isPasteEditsDialogVisible = false) }
        historyManager.commit(result.graph, actionLabel = "Paste Edits", coalesceSameAction = false)
        syncHistoryToUiState(scheduleAutoSave = true)
        if (result.autoMasksNeedHydration) {
            maskController.hydratePendingSubjectMasksIfNeeded()
        }
        viewModelScope.launch {
            _effects.emit(
                EditorEffect.ShowStringRes(
                    R.string.paste_edits_result_toast,
                    listOf(result.appliedCount, result.skippedCount)
                )
            )
        }
    }

    fun openSyncEditsDialog() {
        viewModelScope.launch {
            val drafts = projectDraftRepository.getAllDraftsSnapshot()
            _uiState.update {
                it.copy(
                    syncDraftCandidates = drafts,
                    isSyncEditsDialogVisible = true
                )
            }
        }
    }

    fun dismissSyncEditsDialog() {
        _uiState.update { it.copy(isSyncEditsDialogVisible = false) }
    }

    fun syncEditsFromDraft(draft: ProjectDraft) {
        val decoded = PxeIntegrityEngine.decodeWithIntegrityRecovery(draft.graphJson, draft.photoUri).document?.graph
            ?: return
        val currentGraph = historyManager.state().currentGraph
        val result = EditClipboardEngine.pasteGraphIntoTarget(
            targetGraph = currentGraph,
            sourceGraph = decoded,
            mode = EditPasteMode.MERGE,
            options = _uiState.value.copyEditsOptions
        )
        _uiState.update { it.copy(isSyncEditsDialogVisible = false) }
        historyManager.commit(result.graph, actionLabel = "Sync Edits", coalesceSameAction = false)
        syncHistoryToUiState(scheduleAutoSave = true)
        if (result.autoMasksNeedHydration) {
            maskController.hydratePendingSubjectMasksIfNeeded()
        }
        viewModelScope.launch {
            _effects.emit(
                EditorEffect.ShowStringRes(
                    R.string.paste_edits_result_toast,
                    listOf(result.appliedCount, result.skippedCount)
                )
            )
        }
    }

    private fun syncHistoryToUiState(scheduleAutoSave: Boolean) {
        EditorHistorySync.sync(
            historyManager = historyManager,
            stateStore = stateStore,
            uiState = _uiState,
            scheduleAutoSave = scheduleAutoSave,
            onScheduleAutoSave = {
                projectController.scheduleDebouncedDraftSave(historyManager.state().currentGraph)
            }
        )
        commonLayerController.reconcileAfterHistoryChange(historyManager.state().currentGraph)
    }

    override fun onCleared() {
        projectController.flushPendingDraftSave()
        previewLoader.cancelAndInvalidate()
        projectController.cancelJobs()
        toolController.cancelJobs()
        maskController.cancelJobs()
        exportController.cancelAllJobs()
        opticsController.cancelAnalysis()
        aiRestoreController.releaseOnDestroy()
        toolController.clearAllCaches()
        maskController.clearSegmentationCaches()
        projectController.clearExifCache()
        _uiState.update { it.copy(canvasState = EditorCanvasState.Loading, lumaHistogram = emptyList()) }
        proxyBitmapLeases.retireAll()
        super.onCleared()
    }

    companion object {
        fun provideFactory(
            pyramidProxyGenerator: PyramidProxyGenerator,
            fullResExportEngine: FullResExportEngine,
            batchExportEngine: BatchExportEngine,
            mediaRepository: MediaRepository,
            projectDraftRepository: ProjectDraftRepository,
            settingsRepository: SettingsRepository,
            exportHistoryRepository: ExportHistoryRepository,
            customPresetRepository: CustomPresetRepository,
            presetDocumentStorage: PresetDocumentStorage,
            hardwareProfileInspector: HardwareProfileInspector,
            aiRuntimeManager: AiRuntimeManager,
            memoryPressureEvents: SharedFlow<Int>,
            restoreDerivedAssetStore: RestoreDerivedAssetStore? = null,
            lensProfileRepository: LensProfileRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                EditorViewModel(
                    pyramidProxyGenerator = pyramidProxyGenerator,
                    fullResExportEngine = fullResExportEngine,
                    batchExportEngine = batchExportEngine,
                    mediaRepository = mediaRepository,
                    projectDraftRepository = projectDraftRepository,
                    settingsRepository = settingsRepository,
                    exportHistoryRepository = exportHistoryRepository,
                    customPresetRepository = customPresetRepository,
                    presetDocumentStorage = presetDocumentStorage,
                    hardwareProfileInspector = hardwareProfileInspector,
                    aiRuntimeManager = aiRuntimeManager,
                    memoryPressureEvents = memoryPressureEvents,
                    savedStateHandle = extras.createSavedStateHandle(),
                    restoreDerivedAssetStore = restoreDerivedAssetStore,
                    lensProfileRepository = lensProfileRepository
                ) as T
        }
    }
}
