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
import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.gpu.GpuRenderTelemetry
import com.example.core.gpu.MemoryPressureTier
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.BlendMode
import com.example.core.graph.DraftRecoveryEngine
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.imaging.AutoToneAnalyzer
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CropAspectRatio
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.FullResExportEngine
import com.example.core.imaging.HealMode
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.HslBand
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.NormalizedCropRect
import com.example.core.imaging.PyramidProxyGenerator
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.ml.HardwareProfileInspector
import com.example.core.storage.PresetDocumentStorage
import com.example.data.repository.CustomPresetRepository
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.ui.gallery.ExifInspectorState
import com.example.ui.navigation.PixelEdgeRoutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EditorViewModel(
    private val pyramidProxyGenerator: PyramidProxyGenerator,
    private val fullResExportEngine: FullResExportEngine,
    private val batchExportEngine: BatchExportEngine,
    private val mediaRepository: MediaRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val settingsRepository: SettingsRepository,
    private val exportHistoryRepository: ExportHistoryRepository,
    private val customPresetRepository: CustomPresetRepository,
    private val presetDocumentStorage: PresetDocumentStorage,
    private val hardwareProfileInspector: HardwareProfileInspector,
    private val aiRuntimeManager: AiRuntimeManager,
    val memoryPressureEvents: SharedFlow<Int>,
    private val savedStateHandle: SavedStateHandle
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
    private val initialCurveChannel: CurveChannel = stateStore.restoreCurveChannel()
    private val initialWheelZone: ColorWheelZone = stateStore.restoreColorWheelZone()
    private val initialHslBand: HslBand = stateStore.restoreHslBand()
    private val initialSelectiveIdx: Int = stateStore.restoreSelectedSelectivePointIndex()

    private val _uiState = MutableStateFlow(
        EditorUiState(
            uriString = photoUriString,
            historyState = historyManager.state(),
            selectedNodeId = initialSelectedNodeId,
            selectedCurveChannel = initialCurveChannel,
            selectedColorWheelZone = initialWheelZone,
            selectedHslBand = initialHslBand,
            selectedParamIndex = stateStore.restoreSelectedParamIndex(
                initialGraph,
                initialSelectedNodeId,
                initialCurveChannel,
                initialWheelZone,
                initialHslBand,
                initialSelectiveIdx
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
                activeDelegateBadge = stateStore.restoreAiRestoreEngineBadge(),
                budgetLabel = aiRuntimeManager.budgetTracker.snapshot().compactLabel(),
                activeModelSlotLabel = aiRuntimeManager.budgetTracker.snapshot().activeSlotLabel(),
                activeScaleFactor = stateStore.restoreAiRestoreScaleFactor()
            )
        )
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<EditorEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<EditorEffect> = _effects.asSharedFlow()

    private val proxyBitmapLeases = ResourceLeaseManager<Bitmap>(
        isStillValid = { !it.isRecycled && it.width > 0 && it.height > 0 },
        onRetire = { recycleBitmapSafely(it) }
    )
    private val previewLoadGen = MonotonicGeneration()
    private var loadPreviewJob: Job? = null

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
        syncHistoryToUiState = ::syncHistoryToUiState
    )

    init {
        observeHardwareProfile()
        observeMemoryPressure()
        projectController.observeDraftStatus()
        exportController.startObserving()
        lookPresetController.startObserving()
        aiRestoreController.startObserving()
        loadFullResolutionPreview()
    }

    private fun observeMemoryPressure() {
        viewModelScope.launch {
            memoryPressureEvents.collectLatest { level ->
                val tier = MemoryPressureTier.fromTrimLevel(level)
                if (tier >= MemoryPressureTier.LOW_MEMORY) {
                    maskController.clearSegmentationCaches()
                    toolController.clearLowMemoryCaches(includeCritical = tier == MemoryPressureTier.CRITICAL)
                    aiRestoreController.clearLowMemoryCaches()
                }
                if (tier == MemoryPressureTier.CRITICAL) {
                    projectController.clearExifCache()
                }
                val profile = hardwareProfileInspector.refreshMemorySnapshot()
                val updatedBudget = TilePyramidScheduler.computeBudget(profile, tier)
                _uiState.update { state ->
                    val nextCanvas = when (val c = state.canvasState) {
                        is EditorCanvasState.Ready -> c.copy(budget = updatedBudget)
                        else -> c
                    }
                    state.copy(
                        hardwareProfile = profile,
                        canvasState = nextCanvas
                    )
                }
            }
        }
    }

    private fun observeHardwareProfile() {
        viewModelScope.launch {
            hardwareProfileInspector.profile.collectLatest { profile ->
                _uiState.update { it.copy(hardwareProfile = profile) }
            }
        }
    }

    fun relinkCurrentProjectUri(newUri: Uri) = projectController.relinkCurrentProjectUri(newUri)

    fun loadFullResolutionPreview() {
        if (photoUriString.isBlank()) {
            _uiState.update { it.copy(canvasState = EditorCanvasState.Error("No image URI was provided.")) }
            return
        }

        val loadToken = previewLoadGen.advance()
        loadPreviewJob?.cancel()
        maskController.cancelJobs()
        toolController.cancelJobs()
        exportController.cancelSingleExportJob()

        loadPreviewJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    canvasState = EditorCanvasState.Loading,
                    lumaHistogram = emptyList(),
                    isGeneratingSmartMask = false
                )
            }
            toolController.clearAllCaches()
            maskController.clearSegmentationCaches()
            projectController.clearExifCache()
            proxyBitmapLeases.retireAll()

            val hw = hardwareProfileInspector.ensureProbed()
            if (!previewLoadGen.isCurrent(loadToken)) return@launch
            val uri = Uri.parse(photoUriString)

            val persistedDraft = projectDraftRepository.getDraftByUri(photoUriString)
            if (!previewLoadGen.isCurrent(loadToken)) return@launch
            val recoveryResolution = DraftRecoveryEngine.resolveInitialDraft(
                photoUri = photoUriString,
                savedStateGraph = if (hadSavedGraphOnInit) historyManager.state().currentGraph else null,
                hadSavedGraphOnInit = hadSavedGraphOnInit,
                persistedDraft = persistedDraft
            )
            if (recoveryResolution.shouldReplaceHistoryBaseline) {
                historyManager.replaceBaselineFromRecovery(
                    recoveredGraph = recoveryResolution.resolvedGraph,
                    actionLabel = "Recovered Draft"
                )
            }
            val savedSnapshots = projectDraftRepository.getSnapshotsForPhoto(photoUriString)
            if (!previewLoadGen.isCurrent(loadToken)) return@launch
            if (savedSnapshots.isNotEmpty()) {
                historyManager.replaceSnapshots(savedSnapshots)
            }
            val bannerDismissed = stateStore.restoreRecoveryBannerDismissed()
            if (recoveryResolution.shouldNotifyRecoveryBanner && !bannerDismissed) {
                _uiState.update {
                    it.copy(
                        draftSaveStatus = DraftAutoSaveStatus.RESTORED,
                        lastSavedDraftAtMillis = recoveryResolution.recoveredTimestampMillis,
                        recoveryBanner = DraftRecoveryBannerState(
                            visible = true,
                            source = recoveryResolution.source,
                            recoveredAtMillis = recoveryResolution.recoveredTimestampMillis,
                            editedNodeCount = recoveryResolution.editedNodeCount
                        )
                    )
                }
            }
            _uiState.update { it.copy(isDraftPinned = persistedDraft != null) }
            syncHistoryToUiState(scheduleAutoSave = false)

            val resolvedMeta = mediaRepository.resolveExternalUri(uri)
            if (!previewLoadGen.isCurrent(loadToken)) return@launch
            val displayName = when (resolvedMeta) {
                is AppResult.Success -> resolvedMeta.data.displayName
                is AppResult.Error -> {
                    _uiState.update { it.copy(canvasState = EditorCanvasState.Error(resolvedMeta.message)) }
                    return@launch
                }
                AppResult.Loading -> "Image"
            }

            val budget = TilePyramidScheduler.computeBudget(hw)
            when (val sessionResult = pyramidProxyGenerator.prepareStudioSession(uri, budget)) {
                is AppResult.Success -> {
                    val session = sessionResult.data
                    if (!previewLoadGen.isCurrent(loadToken)) {
                        recycleBitmapSafely(session.proxyBitmap)
                        return@launch
                    }
                    val bmpGen = proxyBitmapLeases.replace(session.proxyBitmap)
                    val analysis = withContext(Dispatchers.Default) {
                        proxyBitmapLeases.withLease { bmp, leaseGen ->
                            if (leaseGen != bmpGen || !previewLoadGen.isCurrent(loadToken)) {
                                null
                            } else {
                                AutoToneAnalyzer.computeHistogramFromBitmap(bmp) to
                                    ColorGradingEngine.analyzeAutoWhiteBalance(bmp)
                            }
                        }
                    } ?: return@launch
                    if (!previewLoadGen.isCurrent(loadToken)) return@launch
                    val (histogram, wbSuggestion) = analysis
                    toolController.updateBaselineAnalysis(histogram, wbSuggestion)
                    val normalizedBins = histogram.normalizedBins(64).toList()
                    val currentGraph = historyManager.state().currentGraph
                    _uiState.update {
                        it.copy(
                            hardwareProfile = hw,
                            lumaHistogram = normalizedBins,
                            canvasState = EditorCanvasState.Ready(
                                bitmap = session.proxyBitmap,
                                descriptor = session.descriptor,
                                colorTransform = session.colorTransform,
                                pyramidPlan = session.pyramidPlan,
                                tileGridPlan = session.tileGridPlan,
                                budget = session.budget,
                                displayName = displayName,
                                graph = currentGraph
                            )
                        )
                    }
                    if (recoveryResolution.shouldFlushToRoomImmediately) {
                        projectController.markPendingAutoSave()
                        projectController.flushPendingDraftSave()
                    }
                    maskController.hydratePendingSubjectMasksIfNeeded()
                }
                is AppResult.Error -> {
                    if (previewLoadGen.isCurrent(loadToken)) {
                        _uiState.update { it.copy(canvasState = EditorCanvasState.Error(sessionResult.message)) }
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun onGpuTelemetryUpdated(telemetry: GpuRenderTelemetry) {
        _uiState.update { it.copy(gpuTelemetry = telemetry) }
    }

    fun selectNode(nodeId: EditNodeId) {
        val currentState = _uiState.value
        val nextParamIndex = if (currentState.selectedNodeId == nodeId) {
            stateStore.clampParamIndex(
                graph = currentState.historyState.currentGraph,
                nodeId = nodeId,
                curveChannel = currentState.selectedCurveChannel,
                wheelZone = currentState.selectedColorWheelZone,
                hslBand = currentState.selectedHslBand,
                selectivePointIndex = currentState.selectedSelectivePointIndex,
                requestedIndex = currentState.selectedParamIndex
            )
        } else {
            0
        }
        stateStore.saveSelectedNode(nodeId, nextParamIndex)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        val node = currentState.historyState.currentGraph.findNode(nodeId)
        val exitMask = node?.kind == EditNodeKind.CROP_TRANSFORM
        val nextMaskCompId = if (exitMask) null else node?.effectiveMaskStack()?.components?.lastOrNull()?.id
        if (exitMask) stateStore.saveIsMaskEditingMode(false)
        stateStore.saveSelectedMaskComponentId(nextMaskCompId)
        val prevNodeKind = currentState.selectedNodeId?.let { currentState.historyState.currentGraph.findNode(it)?.kind }
        val nextNodeKind = node?.kind
        if (nextNodeKind == EditNodeKind.AI_RESTORE && prevNodeKind != EditNodeKind.AI_RESTORE) {
            aiRestoreController.onAiRestoreToolEntered()
        } else if (prevNodeKind == EditNodeKind.AI_RESTORE && nextNodeKind != EditNodeKind.AI_RESTORE) {
            aiRestoreController.onAiRestoreToolExited()
        }
        _uiState.update { state ->
            state.copy(
                selectedNodeId = nodeId,
                selectedParamIndex = nextParamIndex,
                interactionMode = EditorInteractionMode.TUNE,
                isMaskEditingMode = if (exitMask) false else state.isMaskEditingMode,
                selectedMaskComponentId = nextMaskCompId,
                gestureOverlay = state.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun selectToolFromHub(kind: EditNodeKind) {
        val currentGraph = historyManager.state().currentGraph
        val (nextGraph, targetId) = EditorGraphMutations.selectOrInsertToolNode(currentGraph, kind)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Add ${kind.displayName}")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
        exitLooksMode()
        exitMaskMode()
        selectNode(targetId)
        openSheet(EditorActiveSheet.NONE)
    }

    fun selectParameterIndex(index: Int) {
        val state = _uiState.value
        val clamped = stateStore.clampParamIndex(
            graph = state.historyState.currentGraph,
            nodeId = state.selectedNodeId,
            curveChannel = state.selectedCurveChannel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex,
            requestedIndex = index
        )
        stateStore.saveSelectedParamIndex(clamped)
        _uiState.update { current ->
            current.copy(
                selectedParamIndex = clamped,
                gestureOverlay = current.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun selectCurveChannel(channel: CurveChannel) {
        stateStore.saveCurveChannel(channel)
        val state = _uiState.value
        val clamped = stateStore.clampParamIndex(
            graph = state.historyState.currentGraph,
            nodeId = state.selectedNodeId,
            curveChannel = channel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex,
            requestedIndex = state.selectedParamIndex
        )
        stateStore.saveSelectedParamIndex(clamped)
        _uiState.update { current ->
            current.copy(
                selectedCurveChannel = channel,
                selectedParamIndex = clamped,
                gestureOverlay = current.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun selectColorWheelZone(zone: ColorWheelZone) {
        stateStore.saveColorWheelZone(zone)
        val state = _uiState.value
        val clamped = stateStore.clampParamIndex(
            graph = state.historyState.currentGraph,
            nodeId = state.selectedNodeId,
            curveChannel = state.selectedCurveChannel,
            wheelZone = zone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex,
            requestedIndex = state.selectedParamIndex
        )
        stateStore.saveSelectedParamIndex(clamped)
        _uiState.update { current ->
            current.copy(
                selectedColorWheelZone = zone,
                selectedParamIndex = clamped,
                gestureOverlay = current.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun selectHslBand(band: HslBand) {
        stateStore.saveHslBand(band)
        val state = _uiState.value
        val clamped = stateStore.clampParamIndex(
            graph = state.historyState.currentGraph,
            nodeId = state.selectedNodeId,
            curveChannel = state.selectedCurveChannel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = band,
            selectivePointIndex = state.selectedSelectivePointIndex,
            requestedIndex = state.selectedParamIndex
        )
        stateStore.saveSelectedParamIndex(clamped)
        _uiState.update { current ->
            current.copy(
                selectedHslBand = band,
                selectedParamIndex = clamped,
                gestureOverlay = current.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun toggleCurveMiniGraph() {
        val next = !_uiState.value.showCurveMiniGraph
        stateStore.saveShowCurveMiniGraph(next)
        _uiState.update { it.copy(showCurveMiniGraph = next) }
    }

    fun applyActiveParameterValue(value: Float) {
        val state = _uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId("")) ?: graph.nodes.firstOrNull() ?: return
        val params = EditorGestureEngine.paramsForNode(
            node = node,
            curveChannel = state.selectedCurveChannel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex
        )
        val spec = params.getOrNull(state.selectedParamIndex.coerceIn(0, params.lastIndex)) ?: return
        val nextGraph = EditorGraphMutations.applyParamValue(
            graph = graph,
            node = node,
            spec = spec,
            curveChannel = state.selectedCurveChannel,
            value = value,
            selectivePointIndex = state.selectedSelectivePointIndex
        )
        historyManager.commit(nextGraph, actionLabel = "${node.label}: ${spec.label}", coalesceSameAction = true)
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun resetActiveParameter() {
        val state = _uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId("")) ?: graph.nodes.firstOrNull() ?: return
        val params = EditorGestureEngine.paramsForNode(
            node = node,
            curveChannel = state.selectedCurveChannel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex
        )
        val spec = params.getOrNull(state.selectedParamIndex.coerceIn(0, params.lastIndex)) ?: return
        val nextGraph = EditorGraphMutations.applyParamValue(
            graph = graph,
            node = node,
            spec = spec,
            curveChannel = state.selectedCurveChannel,
            value = spec.defaultValue,
            selectivePointIndex = state.selectedSelectivePointIndex
        )
        historyManager.commit(nextGraph, actionLabel = "Reset ${spec.label}")
        syncHistoryToUiState(scheduleAutoSave = true)
        _uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
    }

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

    // --- Gesture, Viewport, Layer Stack & History Operations ---

    fun onGestureStarted(axisLock: GestureAxisLock) {
        _uiState.update { state ->
            state.copy(
                gestureOverlay = state.gestureOverlay.copy(
                    isDragging = true,
                    axisLock = axisLock,
                    showParamHud = true,
                    hasInteractedWithGesture = true
                )
            )
        }
    }

    fun onGestureEnded() = _uiState.update {
        it.copy(gestureOverlay = it.gestureOverlay.copy(isDragging = false, axisLock = GestureAxisLock.NONE))
    }

    fun hideParamHud() = _uiState.update { state ->
        if (state.gestureOverlay.isDragging) state
        else state.copy(gestureOverlay = state.gestureOverlay.copy(showParamHud = false))
    }

    fun toggleInteractionMode() {
        val nextMode = if (_uiState.value.interactionMode == EditorInteractionMode.TUNE) {
            EditorInteractionMode.INSPECT
        } else {
            EditorInteractionMode.TUNE
        }
        stateStore.saveInteractionMode(nextMode)
        _uiState.update { state ->
            state.copy(
                interactionMode = nextMode,
                gestureOverlay = state.gestureOverlay.copy(
                    isDragging = false,
                    axisLock = GestureAxisLock.NONE,
                    showParamHud = nextMode == EditorInteractionMode.TUNE
                )
            )
        }
    }

    fun updateViewport(viewport: CanvasViewportState) {
        stateStore.saveViewport(viewport)
        _uiState.update { it.copy(viewport = viewport) }
    }

    fun resetViewport() = updateViewport(CanvasViewportState())

    fun toggleNodeEnabled(nodeId: EditNodeId) {
        val current = historyManager.state().currentGraph
        val label = current.findNode(nodeId)?.label ?: "Node"
        historyManager.commit(current.toggleNodeEnabled(nodeId), "Toggle $label")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun adjustNodeOpacity(nodeId: EditNodeId, delta: Float) {
        val current = historyManager.state().currentGraph
        val node = current.findNode(nodeId) ?: return
        val nextOpacity = (node.clampedOpacity + delta).coerceIn(0f, 1f)
        val nextGraph = current.setNodeOpacity(nodeId, nextOpacity)
        if (nextGraph != current) {
            historyManager.commit(nextGraph, "${node.label} Opacity", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun removeLayerNode(nodeId: EditNodeId) {
        val current = historyManager.state().currentGraph
        if (current.nodes.size <= 1) return
        val idx = current.indexOfNode(nodeId)
        if (idx < 0) return
        val label = current.nodes[idx].label
        val nextGraph = current.removeNode(nodeId)
        if (nextGraph == current || nextGraph.nodes.isEmpty()) return
        val nextSelected = nextGraph.nodes.getOrNull((idx - 1).coerceAtLeast(0))?.id
            ?: nextGraph.nodes.first().id
        val nextExitMask = nextGraph.findNode(nextSelected)?.kind == EditNodeKind.CROP_TRANSFORM
        stateStore.saveSelectedNode(nextSelected, 0)
        if (nextExitMask || _uiState.value.selectedNodeId == nodeId) {
            stateStore.saveIsMaskEditingMode(false)
        }
        _uiState.update { state ->
            state.copy(
                selectedNodeId = nextSelected,
                selectedParamIndex = 0,
                isMaskEditingMode = if (nextExitMask || state.selectedNodeId == nodeId) false else state.isMaskEditingMode
            )
        }
        historyManager.commit(nextGraph, "Remove $label")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun setNodeBlendMode(nodeId: EditNodeId, blendMode: BlendMode) {
        val current = historyManager.state().currentGraph
        val label = current.findNode(nodeId)?.label ?: "Node"
        historyManager.commit(current.setNodeBlendMode(nodeId, blendMode), "$label Blend: ${blendMode.displayName}")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun moveNode(nodeId: EditNodeId, delta: Int) {
        val current = historyManager.state().currentGraph
        val idx = current.indexOfNode(nodeId)
        val target = idx + delta
        if (idx < 0 || target !in current.nodes.indices) return
        historyManager.commit(current.reorderNode(idx, target), "Reorder ${current.nodes[idx].label}")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun resetNode(nodeId: EditNodeId) {
        historyManager.resetNode(nodeId)
        syncHistoryToUiState(scheduleAutoSave = true)
        _uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
    }

    fun resetAllNodes() {
        historyManager.resetAll()
        syncHistoryToUiState(scheduleAutoSave = true)
        viewModelScope.launch { _effects.emit(EditorEffect.ShowMessage("All edits reset")) }
    }

    fun undo() {
        historyManager.undo()
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun redo() {
        historyManager.redo()
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun toggleBeforeAfter() {
        historyManager.toggleBeforeAfter()
        syncHistoryToUiState(scheduleAutoSave = false)
    }

    fun setHoldBeforeAfter(holding: Boolean) {
        if (historyManager.state().showBeforeOriginal == holding) return
        historyManager.setBeforeAfter(holding)
        syncHistoryToUiState(scheduleAutoSave = false)
    }

    fun openSheet(sheet: EditorActiveSheet) {
        stateStore.saveActiveSheet(sheet)
        _uiState.update { it.copy(activeSheet = sheet) }
    }

    fun dismissSheet() = openSheet(EditorActiveSheet.NONE)

    fun toggleGridOverlay() {
        val next = !_uiState.value.showGridOverlay
        stateStore.saveShowGridOverlay(next)
        _uiState.update { it.copy(showGridOverlay = next) }
    }

    fun toggleTelemetryHud() {
        val next = !_uiState.value.showTelemetryHud
        stateStore.saveShowTelemetryHud(next)
        _uiState.update { it.copy(showTelemetryHud = next) }
    }

    fun dismissExifInspector() = _uiState.update { it.copy(exifInspector = ExifInspectorState.Hidden) }

    // --- Delegated Looks, Film Simulations & Custom Presets ---

    fun toggleLooksMode() = lookPresetController.toggleLooksMode()
    fun enterLooksMode() = lookPresetController.enterLooksMode()
    fun exitLooksMode() = lookPresetController.exitLooksMode()
    fun selectLookPackCategory(category: LookPackCategory) = lookPresetController.selectLookPackCategory(category)
    fun applyStudioLook(
        look: StudioLookPreset,
        strength: Float = StudioLookEngine.DEFAULT_LOOK_STRENGTH
    ) = lookPresetController.applyStudioLook(look, strength)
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

    // --- Delegated Snapshots, Favorites & .pxe Persistence ---

    fun createSnapshot(name: String) = projectController.createSnapshot(name)
    fun renameSnapshot(snapshotId: String, newName: String) = projectController.renameSnapshot(snapshotId, newName)
    fun compareSnapshot(snapshotId: String) = projectController.compareSnapshot(snapshotId)
    fun clearSnapshotComparison() = projectController.clearSnapshotComparison()
    fun restoreSnapshot(snapshotId: String) = projectController.restoreSnapshot(snapshotId)
    fun deleteSnapshot(snapshotId: String) = projectController.deleteSnapshot(snapshotId)
    fun toggleFavorite() = projectController.toggleFavorite()
    fun exportPxeRecipe(destinationUri: Uri) = projectController.exportPxeRecipe(destinationUri)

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

    fun selectAiRestoreMode(mode: AiRestoreMode) = aiRestoreController.selectMode(mode)
    fun runAiRestorePass() = aiRestoreController.runRestorationPass()
    fun cancelAiRestorePass() = aiRestoreController.cancelRunningPass(unloadAfter = false)
    fun toggleAiRestoreBypass() = aiRestoreController.toggleBypass()

    fun importPxeRecipe(sourceUri: Uri) = projectController.importPxeRecipe(sourceUri)
    fun dismissRecoveryBanner() = projectController.dismissRecoveryBanner()
    fun revertRecoveredDraftToOriginal() = projectController.revertRecoveredDraftToOriginal()
    fun flushPendingDraftSave() = projectController.flushPendingDraftSave()
    fun togglePinDraft() = projectController.togglePinDraft()
    fun openExifInspector() = projectController.openExifInspector()

    private fun syncHistoryToUiState(scheduleAutoSave: Boolean) {
        val hState = historyManager.state()
        stateStore.saveGraphAndCompare(hState.currentGraph, hState.showBeforeOriginal)
        _uiState.update { state ->
            val updatedCanvas = when (val c = state.canvasState) {
                is EditorCanvasState.Ready -> c.copy(graph = hState.currentGraph)
                else -> c
            }
            val validSelected = state.selectedNodeId?.takeIf { hState.currentGraph.findNode(it) != null }
                ?: hState.currentGraph.nodes.firstOrNull()?.id
            val selectiveCount = hState.currentGraph.nodes
                .firstOrNull { it.kind == EditNodeKind.SELECTIVE_POINTS }
                ?.let { SelectivePointsNodeParams.fromNode(it).points.size }
                ?: 0
            val validSelectiveIdx = when {
                selectiveCount <= 0 -> -1
                state.selectedSelectivePointIndex in 0 until selectiveCount -> state.selectedSelectivePointIndex
                else -> selectiveCount - 1
            }
            val validParamIdx = stateStore.clampParamIndex(
                graph = hState.currentGraph,
                nodeId = validSelected,
                curveChannel = state.selectedCurveChannel,
                wheelZone = state.selectedColorWheelZone,
                hslBand = state.selectedHslBand,
                selectivePointIndex = validSelectiveIdx,
                requestedIndex = state.selectedParamIndex
            )
            val healStrokeCount = hState.currentGraph.nodes
                .firstOrNull { it.kind == EditNodeKind.HEAL_RETOUCH }
                ?.let { HealingNodeParams.fromNode(it).strokes.size }
                ?: 0
            val validHealIdx = when {
                healStrokeCount <= 0 -> -1
                state.selectedHealStrokeIndex in 0 until healStrokeCount -> state.selectedHealStrokeIndex
                else -> healStrokeCount - 1
            }
            val selectedNodeMaskStack = validSelected
                ?.let { hState.currentGraph.findNode(it) }
                ?.effectiveMaskStack()
            val selectedKind = validSelected?.let { hState.currentGraph.findNode(it)?.kind }
            val nextMaskMode = state.isMaskEditingMode && selectedKind != EditNodeKind.CROP_TRANSFORM
            if (state.isMaskEditingMode && !nextMaskMode) {
                stateStore.saveIsMaskEditingMode(false)
            }
            val validMaskCompId = when {
                selectedNodeMaskStack == null || selectedNodeMaskStack.isEmpty -> null
                selectedNodeMaskStack.findComponent(state.selectedMaskComponentId) != null -> state.selectedMaskComponentId
                else -> selectedNodeMaskStack.components.lastOrNull()?.id
            }
            val validComparingSnap = state.comparingSnapshotId?.let { targetId ->
                hState.snapshots.firstOrNull { it.id == targetId }
            }
            if (state.comparingSnapshotId != null && validComparingSnap == null) {
                stateStore.saveComparingSnapshotId(null)
            }
            stateStore.saveSelectedNode(validSelected, validParamIdx)
            stateStore.saveSelectedHealStrokeIndex(validHealIdx)
            stateStore.saveSelectedSelectivePointIndex(validSelectiveIdx)
            stateStore.saveSelectedMaskComponentId(validMaskCompId)
            state.copy(
                canvasState = updatedCanvas,
                historyState = hState,
                selectedNodeId = validSelected,
                selectedParamIndex = validParamIdx,
                selectedHealStrokeIndex = validHealIdx,
                selectedSelectivePointIndex = validSelectiveIdx,
                isMaskEditingMode = nextMaskMode,
                selectedMaskComponentId = validMaskCompId,
                comparingSnapshotId = validComparingSnap?.id,
                comparingSnapshotName = validComparingSnap?.name
            )
        }
        if (scheduleAutoSave) {
            if (_uiState.value.recoveryBanner.visible) {
                stateStore.saveRecoveryBannerDismissed(true)
                _uiState.update { it.copy(recoveryBanner = it.recoveryBanner.copy(visible = false)) }
            }
            projectController.scheduleDebouncedDraftSave(hState.currentGraph)
        }
    }

    override fun onCleared() {
        projectController.flushPendingDraftSave()
        previewLoadGen.advance()
        loadPreviewJob?.cancel()
        projectController.cancelJobs()
        toolController.cancelJobs()
        maskController.cancelJobs()
        exportController.cancelAllJobs()
        aiRestoreController.releaseOnDestroy()
        toolController.clearAllCaches()
        maskController.clearSegmentationCaches()
        projectController.clearExifCache()
        _uiState.update { it.copy(canvasState = EditorCanvasState.Loading, lumaHistogram = emptyList()) }
        proxyBitmapLeases.retireAll()
        super.onCleared()
    }

    private fun recycleBitmapSafely(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) runCatching { bitmap.recycle() }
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
            memoryPressureEvents: SharedFlow<Int>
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
                    savedStateHandle = extras.createSavedStateHandle()
                ) as T
        }
    }
}
