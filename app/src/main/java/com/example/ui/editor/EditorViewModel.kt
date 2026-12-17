package com.example.ui.editor

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.gpu.GpuRenderTelemetry
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.BlendMode
import com.example.core.graph.DraftRecoveryEngine
import com.example.core.graph.DraftRecoverySource
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.AutoToneAnalyzer
import com.example.core.imaging.AutoWhiteBalanceSuggestion
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CropAspectRatio
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPhase
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportProgressState
import com.example.core.imaging.FullResExportEngine
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HealMode
import com.example.core.imaging.HealStroke
import com.example.core.imaging.HealingEngine
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.HslBand
import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.LuminanceHistogram
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskRefinementEngine
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.NormalizedCropRect
import com.example.core.imaging.PyramidProxyGenerator
import com.example.core.imaging.SelectiveControlPoint
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.core.imaging.SkyZoneSegmentationEngine
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SubjectSegmentationEngine
import com.example.core.imaging.SubjectSegmentationResult
import com.example.core.ml.HardwareProfileInspector
import com.example.core.storage.PresetDocumentStorage
import com.example.data.repository.CustomPresetRepository
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.ExifSummary
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import com.example.ui.gallery.ExifInspectorState
import com.example.ui.navigation.PixelEdgeRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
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
            comparingSnapshotId = stateStore.restoreComparingSnapshotId()
        )
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<EditorEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<EditorEffect> = _effects.asSharedFlow()

    private var cachedExif: ExifSummary? = null
    private var cachedHistogram: LuminanceHistogram? = null
    private var cachedAutoWb: AutoWhiteBalanceSuggestion? = null
    private var cachedAutoStraightenDeg: Float? = null
    private var cachedSubjectSegmentation: SubjectSegmentationResult? = null
    private var cachedSkySegmentation: SubjectSegmentationResult? = null
    private var lastAppliedLookPreset: StudioLookPreset? = null
    private var activeProxyBitmap: Bitmap? = null
    private val proxyBitmapLeases = ResourceLeaseManager<Bitmap>(
        isStillValid = { !it.isRecycled && it.width > 0 && it.height > 0 },
        onRetire = { recycleBitmapSafely(it) }
    )
    private val previewLoadGen = MonotonicGeneration()
    private val smartMaskGen = MonotonicGeneration()
    private val hydrateMaskGen = MonotonicGeneration()
    private val autoAnalyzeGen = MonotonicGeneration()
    private val healGen = MonotonicGeneration()
    private val draftSaveGen = MonotonicGeneration()
    private val exportGen = MonotonicGeneration()
    private val batchExportGen = MonotonicGeneration()

    private var loadPreviewJob: Job? = null
    private var draftStatusJob: Job? = null
    private var favoriteStatusJob: Job? = null
    private var autoSaveJob: Job? = null
    @Volatile
    private var hasPendingAutoSave: Boolean = false
    private var smartMaskJob: Job? = null
    private var hydrateMaskJob: Job? = null
    private var autoAnalyzeJob: Job? = null
    private var healJob: Job? = null
    private var importRecipeJob: Job? = null
    private var exportJob: Job? = null
    private var batchExportJob: Job? = null
    private var presetTransferJob: Job? = null

    init {
        observeHardwareProfile()
        observeMemoryPressure()
        observeDraftStatus()
        observeExportPreferencesAndHistory()
        observeCustomPresets()
        loadFullResolutionPreview()
    }

    private fun observeMemoryPressure() {
        viewModelScope.launch {
            memoryPressureEvents.collectLatest { level ->
                val critical = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
                if (critical) {
                    cachedSubjectSegmentation = null
                    cachedSkySegmentation = null
                    cachedAutoStraightenDeg = null
                }
            }
        }
    }

    private fun observeCustomPresets() {
        viewModelScope.launch {
            customPresetRepository.observeCustomPresets().collectLatest { presets ->
                val pendingManageId = stateStore.restoreManagingCustomPresetId()
                val restoredManaged = pendingManageId?.let { targetId ->
                    presets.firstOrNull { it.id == targetId }
                }
                if (pendingManageId != null && restoredManaged == null) {
                    stateStore.saveManagingCustomPresetId(null)
                }
                _uiState.update { state ->
                    state.copy(
                        customPresets = presets,
                        managingCustomPreset = state.managingCustomPreset
                            ?.let { current -> presets.firstOrNull { it.id == current.id } }
                            ?: restoredManaged
                    )
                }
            }
        }
        val pendingJson = stateStore.restorePendingPresetImportJson() ?: return
        viewModelScope.launch {
            when (val preview = customPresetRepository.previewIncomingJson(pendingJson)) {
                is AppResult.Success -> _uiState.update { it.copy(pendingPresetImportPreview = preview.data) }
                is AppResult.Error, AppResult.Loading -> stateStore.savePendingPresetImportJson(null)
            }
        }
    }

    private fun observeExportPreferencesAndHistory() {
        viewModelScope.launch {
            settingsRepository.exportPreferences.collectLatest { prefs ->
                _uiState.update { state ->
                    if (state.exportState.isRunning || state.batchExportState.isRunning) {
                        state
                    } else {
                        stateStore.saveExportOptions(prefs.options)
                        state.copy(
                            activeExportPreset = ExportPresetProfile.fromStoredId(prefs.presetId)
                                ?: ExportPresetProfile.matchBuiltIn(prefs.options),
                            exportOptions = prefs.options
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            exportHistoryRepository.observeRecentHistory(limit = 80).collectLatest { history ->
                _uiState.update { it.copy(exportHistory = history) }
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

    private fun observeDraftStatus() {
        draftStatusJob?.cancel()
        favoriteStatusJob?.cancel()
        if (photoUriString.isBlank()) return
        draftStatusJob = viewModelScope.launch {
            projectDraftRepository.observeDraftByUri(photoUriString).collectLatest { draft ->
                _uiState.update { it.copy(isDraftPinned = draft != null) }
            }
        }
        favoriteStatusJob = viewModelScope.launch {
            projectDraftRepository.observeIsFavorite(photoUriString).collectLatest { fav ->
                _uiState.update { it.copy(isFavorite = fav) }
            }
        }
    }

    fun relinkCurrentProjectUri(newUri: Uri) {
        val oldUri = photoUriString
        viewModelScope.launch {
            mediaRepository.persistSafPermission(newUri)
            when (val resolved = mediaRepository.resolveExternalUri(newUri)) {
                is AppResult.Error -> _effects.emit(EditorEffect.ShowMessage(resolved.message))
                AppResult.Loading -> Unit
                is AppResult.Success -> {
                    val targetPhoto = resolved.data
                    val newUriString = targetPhoto.uriString
                    if (oldUri.isNotBlank() && oldUri != newUriString) {
                        when (val relinkRes = projectDraftRepository.relinkProject(oldUri, targetPhoto)) {
                            is AppResult.Error -> {
                                _effects.emit(EditorEffect.ShowMessage(relinkRes.message))
                                return@launch
                            }
                            is AppResult.Success, AppResult.Loading -> Unit
                        }
                    }
                    photoUriString = newUriString
                    savedStateHandle[PixelEdgeRoutes.ARG_PHOTO_URI] = newUriString
                    val migratedGraph = historyManager.state().currentGraph.copy(sourceUri = newUriString)
                    historyManager.replaceBaselineFromRecovery(migratedGraph, actionLabel = "Relinked Photo")
                    _uiState.update { it.copy(uriString = newUriString) }
                    syncHistoryToUiState(scheduleAutoSave = false)
                    observeDraftStatus()
                    loadFullResolutionPreview()
                    _effects.emit(EditorEffect.ShowMessage("Relinked project to ${targetPhoto.displayName}"))
                }
            }
        }
    }

    fun loadFullResolutionPreview() {
        if (photoUriString.isBlank()) {
            _uiState.update { it.copy(canvasState = EditorCanvasState.Error("No image URI was provided.")) }
            return
        }

        val loadToken = previewLoadGen.advance()
        loadPreviewJob?.cancel()
        smartMaskJob?.cancel()
        hydrateMaskJob?.cancel()
        autoAnalyzeJob?.cancel()
        healJob?.cancel()
        exportJob?.cancel()
        smartMaskGen.advance()
        hydrateMaskGen.advance()
        autoAnalyzeGen.advance()
        healGen.advance()
        exportGen.advance()

        loadPreviewJob = viewModelScope.launch {
            activeProxyBitmap = null
            proxyBitmapLeases.retireAll()
            cachedHistogram = null
            cachedAutoWb = null
            cachedAutoStraightenDeg = null
            cachedSubjectSegmentation = null
            cachedSkySegmentation = null
            _uiState.update {
                it.copy(
                    canvasState = EditorCanvasState.Loading,
                    lumaHistogram = emptyList(),
                    isGeneratingSmartMask = false
                )
            }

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
                    activeProxyBitmap = session.proxyBitmap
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
                    cachedHistogram = histogram
                    cachedAutoWb = wbSuggestion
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
                        hasPendingAutoSave = true
                        flushPendingDraftSave()
                    }
                    hydratePendingSubjectMasksIfNeeded()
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

    fun toggleCurveMiniGraph() = _uiState.update { it.copy(showCurveMiniGraph = !it.showCurveMiniGraph) }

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

    fun upsertActiveCurvePoint(x: Float, y: Float) {
        val state = _uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.CURVE }
            ?: graph.nodes.firstOrNull { it.kind == EditNodeKind.CURVE }
            ?: return
        val (nextGraph, activeIdx) = EditorGraphMutations.upsertCurvePoint(
            graph = graph,
            node = node,
            channel = state.selectedCurveChannel,
            x = x,
            y = y
        )
        stateStore.saveSelectedParamIndex(activeIdx)
        historyManager.commit(
            nextGraph,
            actionLabel = "Curve ${state.selectedCurveChannel.displayName}",
            coalesceSameAction = true
        )
        _uiState.update {
            it.copy(
                selectedParamIndex = activeIdx,
                gestureOverlay = it.gestureOverlay.copy(showParamHud = true, hasInteractedWithGesture = true)
            )
        }
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun removeActiveCurvePoint(index: Int) {
        val state = _uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.CURVE }
            ?: return
        val nextGraph = EditorGraphMutations.removeCurvePoint(graph, node, state.selectedCurveChannel, index)
        historyManager.commit(nextGraph, actionLabel = "Remove Curve Knot")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun resetActiveCurveChannel() {
        val state = _uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.CURVE }
            ?: return
        val nextGraph = EditorGraphMutations.resetCurveChannel(graph, node.id, state.selectedCurveChannel)
        historyManager.commit(nextGraph, actionLabel = "Reset ${state.selectedCurveChannel.displayName} Curve")
        syncHistoryToUiState(scheduleAutoSave = true)
        _uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
    }

    fun updateCropRect(rect: NormalizedCropRect) {
        mutateActiveGeometry(actionLabel = "Crop Frame", coalesce = true) { current ->
            current.copy(cropRect = rect.sanitized())
        }
    }

    fun selectCropAspectRatio(ratio: CropAspectRatio) {
        val (srcW, srcH) = currentSourceDimensions()
        mutateActiveGeometry(actionLabel = "Aspect ${ratio.displayName}", coalesce = false) { current ->
            val orientedAsp = GeometryTransformEngine.computeOrientedAspect(srcW, srcH, current.rotationQuarterTurns)
            val nextSwapped = if (ratio == CropAspectRatio.FREE || ratio == CropAspectRatio.SQUARE_1_1) {
                false
            } else {
                current.aspectSwapped
            }
            val fitted = GeometryTransformEngine.fitCropToAspectRatio(
                current = current.cropRect,
                aspectRatio = ratio,
                swapped = nextSwapped,
                orientedAspect = orientedAsp
            )
            current.copy(cropRect = fitted, aspectRatio = ratio, aspectSwapped = nextSwapped)
        }
    }

    fun swapCropAspectOrientation() {
        val (srcW, srcH) = currentSourceDimensions()
        mutateActiveGeometry(actionLabel = "Swap Crop Orientation", coalesce = false) { current ->
            if (current.aspectRatio == CropAspectRatio.FREE || current.aspectRatio == CropAspectRatio.SQUARE_1_1) {
                current
            } else {
                val nextSwapped = !current.aspectSwapped
                val orientedAsp = GeometryTransformEngine.computeOrientedAspect(srcW, srcH, current.rotationQuarterTurns)
                val fitted = GeometryTransformEngine.fitCropToAspectRatio(
                    current = current.cropRect,
                    aspectRatio = current.aspectRatio,
                    swapped = nextSwapped,
                    orientedAspect = orientedAsp
                )
                current.copy(cropRect = fitted, aspectSwapped = nextSwapped)
            }
        }
    }

    fun rotateGeometry90() {
        val (srcW, srcH) = currentSourceDimensions()
        mutateActiveGeometry(actionLabel = "Rotate 90°", coalesce = false) { current ->
            val nextTurns = (current.rotationQuarterTurns + 1) % 4
            val orientedAsp = GeometryTransformEngine.computeOrientedAspect(srcW, srcH, nextTurns)
            val nextRect = if (current.aspectRatio == CropAspectRatio.FREE) {
                current.cropRect
            } else {
                GeometryTransformEngine.fitCropToAspectRatio(
                    current = current.cropRect,
                    aspectRatio = current.aspectRatio,
                    swapped = current.aspectSwapped,
                    orientedAspect = orientedAsp
                )
            }
            current.copy(rotationQuarterTurns = nextTurns, cropRect = nextRect)
        }
    }

    fun toggleFlipHorizontal() = mutateActiveGeometry("Flip Horizontal", coalesce = false) {
        it.copy(flipHorizontal = !it.flipHorizontal)
    }

    fun toggleFlipVertical() = mutateActiveGeometry("Flip Vertical", coalesce = false) {
        it.copy(flipVertical = !it.flipVertical)
    }

    fun toggleAutoCropFraming() = mutateActiveGeometry("Toggle Auto-Fit", coalesce = false) {
        it.copy(autoCropFraming = !it.autoCropFraming)
    }

    fun toggleCropFrameOverlay() {
        val next = !_uiState.value.showCropFrameOverlay
        stateStore.saveShowCropFrameOverlay(next)
        _uiState.update { it.copy(showCropFrameOverlay = next) }
    }

    private fun currentSourceDimensions(): Pair<Int, Int> {
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready
        val w = ready?.descriptor?.width?.takeIf { it > 0 } ?: ready?.bitmap?.width ?: 1000
        val h = ready?.descriptor?.height?.takeIf { it > 0 } ?: ready?.bitmap?.height ?: 1000
        return w to h
    }

    private fun mutateActiveGeometry(
        actionLabel: String,
        coalesce: Boolean,
        transform: (GeometryTransformParams) -> GeometryTransformParams
    ) {
        val state = _uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.CROP_TRANSFORM }
            ?: graph.nodes.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM }
            ?: return
        val nextGraph = EditorGraphMutations.updateGeometryParams(graph, node.id, transform)
        if (nextGraph != graph) {
            historyManager.commit(nextGraph, actionLabel = actionLabel, coalesceSameAction = coalesce)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun addHealStroke(startU: Float, startV: Float, endU: Float, endV: Float) {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val brush = HealingNodeParams.fromNode(healNode).brush
        val healToken = healGen.advance()
        healJob?.cancel()
        healJob = viewModelScope.launch {
            val (ox, oy) = withContext(Dispatchers.Default) {
                proxyBitmapLeases.withLease { bmp, _ ->
                    HealingEngine.findBestSourceOffset(
                        targetX = startU,
                        targetY = startV,
                        endX = endU,
                        endY = endV,
                        radius = brush.radius,
                        bitmap = bmp
                    )
                } ?: HealingEngine.findBestSourceOffset(
                    targetX = startU,
                    targetY = startV,
                    endX = endU,
                    endY = endV,
                    radius = brush.radius,
                    bitmap = null
                )
            }
            if (!healGen.isCurrent(healToken)) return@launch
            val latestGraph = historyManager.state().currentGraph
            val latestHealNode = activeHealNode(latestGraph) ?: return@launch
            val stroke = HealStroke(
                targetX = startU,
                targetY = startV,
                endX = endU,
                endY = endV,
                sourceOffsetX = ox,
                sourceOffsetY = oy,
                radius = brush.radius,
                feather = brush.feather,
                opacity = brush.opacity,
                mode = brush.mode,
                isManualSource = false
            ).sanitized()
            val (nextGraph, newIdx) = EditorGraphMutations.addHealStroke(latestGraph, latestHealNode.id, stroke)
            historyManager.commit(nextGraph, actionLabel = "${brush.mode.displayName} Spot")
            stateStore.saveSelectedHealStrokeIndex(newIdx)
            _uiState.update {
                it.copy(
                    selectedHealStrokeIndex = newIdx,
                    gestureOverlay = it.gestureOverlay.copy(hasInteractedWithGesture = true)
                )
            }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun updateHealStrokeSource(strokeIndex: Int, sourceU: Float, sourceV: Float) {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.updateHealStroke(currentGraph, healNode.id, strokeIndex) { stroke ->
            stroke.withSourceCenter(sourceU, sourceV)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Heal Source", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun selectHealStroke(index: Int) {
        stateStore.saveSelectedHealStrokeIndex(index)
        _uiState.update { it.copy(selectedHealStrokeIndex = index) }
    }

    fun deleteSelectedHealStroke() {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val targetIndex = _uiState.value.selectedHealStrokeIndex.takeIf { it >= 0 }
        val (nextGraph, nextSelected) = EditorGraphMutations.removeHealStroke(currentGraph, healNode.id, targetIndex)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Remove Heal Spot")
            stateStore.saveSelectedHealStrokeIndex(nextSelected)
            _uiState.update { it.copy(selectedHealStrokeIndex = nextSelected) }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun setHealMode(mode: HealMode) {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.updateHealBrushSettings(currentGraph, healNode.id) {
            it.copy(mode = mode)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Retouch Mode: ${mode.displayName}")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun adjustHealBrush(
        radiusDelta: Float = 0f,
        featherDelta: Float = 0f,
        opacityDelta: Float = 0f
    ) {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.updateHealBrushSettings(currentGraph, healNode.id) { brush ->
            brush.copy(
                radius = brush.radius + radiusDelta,
                feather = brush.feather + featherDelta,
                opacity = brush.opacity + opacityDelta
            )
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Heal Brush", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun toggleHealPinsOverlay() {
        val next = !_uiState.value.showHealPinsOverlay
        stateStore.saveShowHealPinsOverlay(next)
        _uiState.update { it.copy(showHealPinsOverlay = next) }
    }

    private fun activeHealNode(graph: EditGraph) =
        graph.findNode(_uiState.value.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.HEAL_RETOUCH }
            ?: graph.nodes.firstOrNull { it.kind == EditNodeKind.HEAL_RETOUCH }

    private fun activeSelectiveNode(graph: EditGraph) =
        graph.findNode(_uiState.value.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.SELECTIVE_POINTS }
            ?: graph.nodes.firstOrNull { it.kind == EditNodeKind.SELECTIVE_POINTS }

    /**
     * Samples the average linear working-space RGB at displayed canvas UV `(u, v)`, automatically
     * inverting any active enabled CROP_TRANSFORM geometry (crop window, rotation, flip, straighten,
     * lens distortion) so eyedropper and U-Point color affinity match the GPU scene shader 1:1.
     */
    fun sampleLinearColorAtCanvasUv(u: Float, v: Float): Triple<Float, Float, Float> {
        return proxyBitmapLeases.withLease { bitmap, _ ->
            val graph = historyManager.state().currentGraph
            val cropNode = graph.nodes.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM && it.isEnabled }
            val (srcU, srcV) = if (cropNode != null) {
                val g = GeometryTransformParams.fromNode(cropNode)
                if (g.isNeutral(ignoreCropWindow = false)) {
                    u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f)
                } else {
                    val payload = GeometryTransformEngine.compileForGpu(
                        params = g,
                        inputWidth = bitmap.width,
                        inputHeight = bitmap.height,
                        applyCropWindow = true
                    )
                    GeometryTransformEngine.mapOutputUvToInputUv(u.coerceIn(0f, 1f), v.coerceIn(0f, 1f), payload)
                        ?: (u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f))
                }
            } else {
                u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f)
            }
            val (lr, lg, lb) = MaskEngine.sampleAverageLinearRgbFromBitmap(bitmap, srcU, srcV)
            val mat = (_uiState.value.canvasState as? EditorCanvasState.Ready)
                ?.colorTransform
                ?.inputToWorkingMatrix3x3
            if (mat != null && mat.size == 9) {
                val wr = (mat[0] * lr + mat[3] * lg + mat[6] * lb).coerceAtLeast(0f)
                val wg = (mat[1] * lr + mat[4] * lg + mat[7] * lb).coerceAtLeast(0f)
                val wb = (mat[2] * lr + mat[5] * lg + mat[8] * lb).coerceAtLeast(0f)
                Triple(wr, wg, wb)
            } else {
                Triple(lr, lg, lb)
            }
        } ?: Triple(0.18f, 0.18f, 0.18f)
    }

    fun addSelectivePointAt(u: Float, v: Float) {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val (sr, sg, sb) = sampleLinearColorAtCanvasUv(u, v)
        val point = SelectiveControlPoint(
            centerX = u.coerceIn(0f, 1f),
            centerY = v.coerceIn(0f, 1f),
            sampleR = sr,
            sampleG = sg,
            sampleB = sb
        )
        val (nextGraph, newIdx) = EditorGraphMutations.addSelectivePoint(currentGraph, selNode.id, point)
        if (newIdx >= 0) {
            historyManager.commit(nextGraph, actionLabel = "Add U-Point P${newIdx + 1}")
            stateStore.saveSelectedSelectivePointIndex(newIdx)
            _uiState.update {
                it.copy(
                    selectedSelectivePointIndex = newIdx,
                    gestureOverlay = it.gestureOverlay.copy(
                        showParamHud = true,
                        hasInteractedWithGesture = true
                    )
                )
            }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun moveSelectivePoint(index: Int, u: Float, v: Float, resampleColor: Boolean = true) {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val sampled = if (resampleColor) sampleLinearColorAtCanvasUv(u, v) else null
        val nextGraph = EditorGraphMutations.updateSelectivePoint(currentGraph, selNode.id, index) { pt ->
            if (sampled != null) {
                pt.copy(
                    centerX = u.coerceIn(0f, 1f),
                    centerY = v.coerceIn(0f, 1f),
                    sampleR = sampled.first,
                    sampleG = sampled.second,
                    sampleB = sampled.third
                )
            } else {
                pt.copy(centerX = u.coerceIn(0f, 1f), centerY = v.coerceIn(0f, 1f))
            }
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Move U-Point P${index + 1}", coalesceSameAction = true)
            stateStore.saveSelectedSelectivePointIndex(index)
            _uiState.update { it.copy(selectedSelectivePointIndex = index) }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun resizeSelectivePoint(index: Int, radius: Float) {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.updateSelectivePoint(currentGraph, selNode.id, index) { pt ->
            pt.copy(radius = radius.coerceIn(SelectiveControlPoint.MIN_RADIUS, SelectiveControlPoint.MAX_RADIUS))
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Resize U-Point P${index + 1}", coalesceSameAction = true)
            stateStore.saveSelectedSelectivePointIndex(index)
            _uiState.update { it.copy(selectedSelectivePointIndex = index) }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun selectSelectivePoint(index: Int) {
        stateStore.saveSelectedSelectivePointIndex(index)
        _uiState.update {
            it.copy(
                selectedSelectivePointIndex = index,
                gestureOverlay = it.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun toggleSelectivePointEnabled(index: Int) {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.toggleSelectivePointEnabled(currentGraph, selNode.id, index)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Toggle U-Point P${index + 1}")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun duplicateSelectedSelectivePoint() {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val targetIdx = _uiState.value.selectedSelectivePointIndex
        if (targetIdx < 0) return
        val (nextGraph, dupIdx) = EditorGraphMutations.duplicateSelectivePoint(currentGraph, selNode.id, targetIdx)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Duplicate U-Point")
            stateStore.saveSelectedSelectivePointIndex(dupIdx)
            _uiState.update { it.copy(selectedSelectivePointIndex = dupIdx) }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun removeSelectedSelectivePoint() {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val targetIdx = _uiState.value.selectedSelectivePointIndex.takeIf { it >= 0 }
        val (nextGraph, nextSelected) = EditorGraphMutations.removeSelectivePoint(currentGraph, selNode.id, targetIdx)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Delete U-Point")
            stateStore.saveSelectedSelectivePointIndex(nextSelected)
            _uiState.update { it.copy(selectedSelectivePointIndex = nextSelected) }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun toggleSelectivePinsOverlay() {
        val next = !_uiState.value.showSelectivePinsOverlay
        stateStore.saveShowSelectivePinsOverlay(next)
        _uiState.update { it.copy(showSelectivePinsOverlay = next) }
    }

    fun applyAutoToActiveNode() {
        val autoToken = autoAnalyzeGen.advance()
        autoAnalyzeJob?.cancel()
        autoAnalyzeJob = viewModelScope.launch {
            val analysisResult = withContext(Dispatchers.Default) {
                proxyBitmapLeases.withLease { bitmap, leaseGen ->
                    val hist = cachedHistogram ?: AutoToneAnalyzer.computeHistogramFromBitmap(bitmap)
                    val wb = cachedAutoWb ?: ColorGradingEngine.analyzeAutoWhiteBalance(bitmap)
                    val nodeKind = historyManager.state().currentGraph
                        .findNode(_uiState.value.selectedNodeId ?: EditNodeId(""))
                        ?.kind
                    val straightenDeg = if (nodeKind == EditNodeKind.CROP_TRANSFORM) {
                        cachedAutoStraightenDeg ?: GeometryTransformEngine.estimateAutoStraightenDegrees(bitmap)
                    } else {
                        null
                    }
                    val autoHealSpots = if (nodeKind == EditNodeKind.HEAL_RETOUCH) {
                        HealingEngine.detectAutoDustSpots(bitmap)
                    } else {
                        emptyList()
                    }
                    Triple(leaseGen, Triple(hist, wb, straightenDeg), autoHealSpots)
                }
            }
            if (!autoAnalyzeGen.isCurrent(autoToken)) return@launch

            val currentBmpGen = proxyBitmapLeases.currentGeneration()
            val hist = if (analysisResult != null && analysisResult.first == currentBmpGen) {
                analysisResult.second.first.also { cachedHistogram = it }
            } else {
                cachedHistogram
            }
            val wb = if (analysisResult != null && analysisResult.first == currentBmpGen) {
                analysisResult.second.second.also { cachedAutoWb = it }
            } else {
                cachedAutoWb
            }
            val straightenDeg = if (analysisResult != null && analysisResult.first == currentBmpGen) {
                analysisResult.second.third?.also { cachedAutoStraightenDeg = it } ?: 0f
            } else {
                0f
            }
            val autoHealSpots = if (analysisResult != null && analysisResult.first == currentBmpGen) {
                analysisResult.third
            } else {
                emptyList()
            }

            val state = _uiState.value
            val currentGraph = historyManager.state().currentGraph
            val activeNode = currentGraph.findNode(state.selectedNodeId ?: EditNodeId(""))
                ?: currentGraph.nodes.firstOrNull()
                ?: return@launch
            val selectiveRgb = if (activeNode.kind == EditNodeKind.SELECTIVE_POINTS) {
                sampleLinearColorAtCanvasUv(0.5f, 0.5f)
            } else {
                Triple(0.18f, 0.18f, 0.18f)
            }
            val (nextGraph, message) = EditorGraphMutations.applyAutoForNode(
                graph = currentGraph,
                node = activeNode,
                histogram = hist,
                wbSuggestion = wb,
                autoStraightenDeg = straightenDeg,
                autoHealSpots = autoHealSpots,
                defaultSelectiveCenterRgb = selectiveRgb
            )
            if (nextGraph != currentGraph) {
                historyManager.commit(nextGraph, actionLabel = "Auto ${activeNode.label}")
                syncHistoryToUiState(scheduleAutoSave = true)
                _uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
            }
            _effects.emit(EditorEffect.ShowMessage(message))
        }
    }

    fun updateNodeMask(
        nodeId: EditNodeId,
        preset: StudioMaskPreset,
        inverted: Boolean,
        feather: Float
    ) {
        val current = historyManager.state().currentGraph
        val next = EditorGraphMutations.setNodeMask(current, nodeId, preset, inverted, feather)
        val label = current.findNode(nodeId)?.label ?: "Node"
        historyManager.commit(next, actionLabel = "$label Mask: ${preset.displayName}", coalesceSameAction = true)
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun enterMaskMode(nodeId: EditNodeId? = null, initialComponentId: String? = null) {
        val currentGraph = historyManager.state().currentGraph
        val targetNode = (nodeId?.let { currentGraph.findNode(it) })
            ?: currentGraph.findNode(_uiState.value.selectedNodeId ?: EditNodeId(""))
            ?: currentGraph.nodes.firstOrNull()
            ?: return
        if (targetNode.kind == EditNodeKind.CROP_TRANSFORM) {
            viewModelScope.launch {
                _effects.emit(EditorEffect.ShowMessage("Select a tone, color, detail, or effect layer to mask"))
            }
            return
        }

        val existingStack = targetNode.effectiveMaskStack()
        val targetComp = existingStack?.findComponent(initialComponentId)
            ?: existingStack?.components?.lastOrNull()

        var nextGraph = currentGraph
        val chosenCompId: String?
        val chosenTool: MaskToolMode

        if (targetComp != null) {
            if (targetNode.maskStack == null && targetNode.maskRef != null) {
                nextGraph = currentGraph.setNodeMaskStack(targetNode.id, existingStack)
            }
            chosenCompId = targetComp.id
            chosenTool = EditorMaskMutations.toolModeForComponent(targetComp)
        } else {
            val defaultTool = _uiState.value.activeMaskTool.let {
                when (it) {
                    MaskToolMode.ERASER, MaskToolMode.REFINE -> MaskToolMode.BRUSH
                    else -> it
                }
            }
            val smartDefaultTarget = smartTargetForTool(defaultTool)
            if (smartDefaultTarget != null) {
                generateOrSelectSmartMask(nodeId = targetNode.id, target = smartDefaultTarget)
                return
            }
            val (addedGraph, newId) = EditorMaskMutations.addMaskComponent(currentGraph, targetNode.id, defaultTool)
            nextGraph = addedGraph
            chosenCompId = newId
            chosenTool = defaultTool
        }

        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "${targetNode.label}: Add ${chosenTool.displayName} Mask")
            syncHistoryToUiState(scheduleAutoSave = true)
        }

        stateStore.saveSelectedNode(targetNode.id, _uiState.value.selectedParamIndex)
        stateStore.saveIsMaskEditingMode(true)
        stateStore.saveIsLooksMode(false)
        stateStore.saveActiveMaskTool(chosenTool)
        stateStore.saveSelectedMaskComponentId(chosenCompId)
        stateStore.saveActiveSheet(EditorActiveSheet.NONE)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        val smartTarget = (targetComp as? MaskComponent.SubjectSegmentation)?.target
        if (smartTarget != null) {
            stateStore.saveActiveSmartMaskTarget(smartTarget)
        }
        _uiState.update { state ->
            state.copy(
                selectedNodeId = targetNode.id,
                isMaskEditingMode = true,
                isLooksMode = false,
                activeMaskTool = chosenTool,
                selectedMaskComponentId = chosenCompId,
                activeSmartMaskTarget = smartTarget ?: state.activeSmartMaskTarget,
                activeSheet = EditorActiveSheet.NONE,
                interactionMode = EditorInteractionMode.TUNE
            )
        }
    }

    fun enterMaskRefineMode(nodeId: EditNodeId? = null) {
        enterMaskMode(nodeId = nodeId, initialComponentId = null)
        selectMaskTool(MaskToolMode.REFINE)
    }

    fun exitMaskMode() {
        if (!_uiState.value.isMaskEditingMode) return
        stateStore.saveIsMaskEditingMode(false)
        _uiState.update { it.copy(isMaskEditingMode = false) }
    }

    fun selectMaskTool(tool: MaskToolMode) {
        val currentGraph = historyManager.state().currentGraph
        val node = currentGraph.findNode(_uiState.value.selectedNodeId ?: EditNodeId("")) ?: return
        val smartTarget = smartTargetForTool(tool)
        if (smartTarget != null) {
            generateOrSelectSmartMask(nodeId = node.id, target = smartTarget)
            return
        }
        val (nextGraph, compId) = EditorMaskMutations.ensureOrSelectToolComponent(
            graph = currentGraph,
            nodeId = node.id,
            toolMode = tool,
            preferredComponentId = _uiState.value.selectedMaskComponentId
        )
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "${node.label}: Add ${tool.displayName} Mask")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
        stateStore.saveActiveMaskTool(tool)
        stateStore.saveSelectedMaskComponentId(compId)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        _uiState.update {
            it.copy(
                activeMaskTool = tool,
                selectedMaskComponentId = compId,
                interactionMode = EditorInteractionMode.TUNE
            )
        }
    }

    fun addMaskComponentForActiveTool(combineMode: MaskCombineMode = MaskCombineMode.ADD) {
        val currentGraph = historyManager.state().currentGraph
        val node = currentGraph.findNode(_uiState.value.selectedNodeId ?: EditNodeId("")) ?: return
        val tool = _uiState.value.activeMaskTool.let {
            if (it == MaskToolMode.ERASER || it == MaskToolMode.REFINE) MaskToolMode.BRUSH else it
        }
        val smartTarget = smartTargetForTool(tool)
        if (smartTarget != null) {
            generateOrSelectSmartMask(
                nodeId = node.id,
                target = smartTarget,
                combineMode = combineMode,
                forceNewLayer = true
            )
            return
        }
        val (nextGraph, newId) = EditorMaskMutations.addMaskComponent(currentGraph, node.id, tool, combineMode)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "${node.label}: Add ${tool.displayName} Mask")
            stateStore.saveSelectedMaskComponentId(newId)
            _uiState.update { it.copy(selectedMaskComponentId = newId) }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun generateOrSelectSmartMask(
        nodeId: EditNodeId? = null,
        target: SubjectMaskTarget,
        combineMode: MaskCombineMode = MaskCombineMode.ADD,
        forceNewLayer: Boolean = false,
        forceRecompute: Boolean = false
    ) {
        val currentGraph = historyManager.state().currentGraph
        val targetNode = (nodeId?.let { currentGraph.findNode(it) })
            ?: currentGraph.findNode(_uiState.value.selectedNodeId ?: EditNodeId(""))
            ?: currentGraph.nodes.firstOrNull()
            ?: return
        if (targetNode.kind == EditNodeKind.CROP_TRANSFORM) {
            viewModelScope.launch {
                _effects.emit(EditorEffect.ShowMessage("Select a tone, color, detail, or effect layer to mask"))
            }
            return
        }

        val toolForTarget = maskToolForSmartTarget(target)
        stateStore.saveActiveSmartMaskTarget(target)

        if (!forceNewLayer && !forceRecompute) {
            val stack = targetNode.effectiveMaskStack()
            val preferredSameFamily = (stack?.findComponent(_uiState.value.selectedMaskComponentId) as? MaskComponent.SubjectSegmentation)
                ?.takeIf { it.target.usesForegroundSubjectMatte() == target.usesForegroundSubjectMatte() }
            val sameFamilyMatch = stack?.components?.filterIsInstance<MaskComponent.SubjectSegmentation>()
                ?.lastOrNull { it.target.usesForegroundSubjectMatte() == target.usesForegroundSubjectMatte() }
            val existing = preferredSameFamily ?: sameFamilyMatch
            if (existing != null &&
                !existing.needsGeneration &&
                existing.target.usesForegroundSubjectMatte() == target.usesForegroundSubjectMatte()
            ) {
                val updatedGraph = if (existing.target != target) {
                    EditorMaskMutations.setSubjectMaskTarget(currentGraph, targetNode.id, existing.id, target)
                } else {
                    currentGraph
                }
                if (updatedGraph != currentGraph) {
                    historyManager.commit(updatedGraph, actionLabel = "${targetNode.label}: ${target.displayName} Mask")
                    syncHistoryToUiState(scheduleAutoSave = true)
                }
                activateSmartMaskUiState(targetNode.id, existing.id, toolForTarget, target)
                return
            }
        }

        val cached = if (!forceRecompute) {
            if (target.usesForegroundSubjectMatte()) cachedSubjectSegmentation else cachedSkySegmentation
        } else {
            null
        }
        if (cached != null) {
            commitSmartSegmentationResult(
                nodeId = targetNode.id,
                target = target,
                result = cached,
                combineMode = combineMode,
                forceNewLayer = forceNewLayer
            )
            return
        }

        val maskToken = smartMaskGen.advance()
        smartMaskJob?.cancel()
        if (proxyBitmapLeases.currentGeneration() <= 0L || activeProxyBitmap?.isRecycled != false) {
            val fallback = if (target == SubjectMaskTarget.SKY) {
                SkyZoneSegmentationEngine.buildSkyFallbackResult()
            } else {
                SubjectSegmentationEngine.buildFallbackResult()
            }
            commitSmartSegmentationResult(
                nodeId = targetNode.id,
                target = target,
                result = fallback,
                combineMode = combineMode,
                forceNewLayer = forceNewLayer
            )
            viewModelScope.launch {
                val msg = if (target == SubjectMaskTarget.SKY) {
                    "Using upper-horizon fallback mask"
                } else {
                    "Using soft center fallback mask"
                }
                _effects.emit(EditorEffect.ShowMessage(msg))
            }
            return
        }

        _uiState.update {
            it.copy(
                selectedNodeId = targetNode.id,
                isMaskEditingMode = true,
                activeMaskTool = toolForTarget,
                activeSmartMaskTarget = target,
                showMaskOverlay = true,
                activeSheet = EditorActiveSheet.NONE,
                isGeneratingSmartMask = true
            )
        }

        smartMaskJob = viewModelScope.launch {
            val segmented = withContext(Dispatchers.Default) {
                proxyBitmapLeases.withLease { bmp, leaseGen ->
                    val segResult = if (target == SubjectMaskTarget.SKY) {
                        SkyZoneSegmentationEngine.segmentSkyBitmap(bmp)
                    } else {
                        SubjectSegmentationEngine.segmentBitmap(bmp)
                    }
                    leaseGen to segResult
                }
            }
            if (!smartMaskGen.isCurrent(maskToken)) return@launch
            val (leaseGen, result) = segmented ?: run {
                _uiState.update { it.copy(isGeneratingSmartMask = false) }
                return@launch
            }
            if (leaseGen != proxyBitmapLeases.currentGeneration()) {
                _uiState.update { it.copy(isGeneratingSmartMask = false) }
                return@launch
            }
            if (!forceRecompute) {
                if (target.usesForegroundSubjectMatte()) {
                    cachedSubjectSegmentation = result
                } else {
                    cachedSkySegmentation = result
                }
            }
            _uiState.update { it.copy(isGeneratingSmartMask = false) }
            commitSmartSegmentationResult(
                nodeId = targetNode.id,
                target = target,
                result = result,
                combineMode = combineMode,
                forceNewLayer = forceNewLayer
            )
            if (result.isFallback) {
                val msg = if (target == SubjectMaskTarget.SKY) {
                    "No clear sky detected: applied upper-horizon fallback mask"
                } else {
                    "Low contrast scene: applied soft center fallback mask"
                }
                _effects.emit(EditorEffect.ShowMessage(msg))
            }
        }
    }

    fun setActiveSubjectMaskTarget(target: SubjectMaskTarget) {
        val state = _uiState.value
        val nodeId = state.selectedNodeId ?: return
        generateOrSelectSmartMask(nodeId = nodeId, target = target, forceNewLayer = false, forceRecompute = false)
    }

    fun regenerateActiveSmartMask() {
        val state = _uiState.value
        val nodeId = state.selectedNodeId ?: return
        generateOrSelectSmartMask(
            nodeId = nodeId,
            target = state.activeSmartMaskTarget,
            forceNewLayer = false,
            forceRecompute = true
        )
    }

    private fun commitSmartSegmentationResult(
        nodeId: EditNodeId,
        target: SubjectMaskTarget,
        result: SubjectSegmentationResult,
        combineMode: MaskCombineMode,
        forceNewLayer: Boolean
    ) {
        val currentGraph = historyManager.state().currentGraph
        val node = currentGraph.findNode(nodeId) ?: return
        val (nextGraph, compId) = EditorMaskMutations.upsertSubjectSegmentationMask(
            graph = currentGraph,
            nodeId = nodeId,
            target = target,
            result = result,
            preferredComponentId = if (forceNewLayer) null else _uiState.value.selectedMaskComponentId,
            combineMode = combineMode,
            forceNewLayer = forceNewLayer
        )
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "${node.label}: ${target.displayName} Mask")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
        activateSmartMaskUiState(nodeId, compId, maskToolForSmartTarget(target), target)
    }

    private fun activateSmartMaskUiState(
        nodeId: EditNodeId,
        compId: String?,
        tool: MaskToolMode,
        target: SubjectMaskTarget
    ) {
        stateStore.saveSelectedNode(nodeId, _uiState.value.selectedParamIndex)
        stateStore.saveIsMaskEditingMode(true)
        stateStore.saveActiveMaskTool(tool)
        stateStore.saveSelectedMaskComponentId(compId)
        stateStore.saveShowMaskOverlay(true)
        stateStore.saveActiveSmartMaskTarget(target)
        stateStore.saveActiveSheet(EditorActiveSheet.NONE)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        _uiState.update { state ->
            state.copy(
                selectedNodeId = nodeId,
                isMaskEditingMode = true,
                activeMaskTool = tool,
                selectedMaskComponentId = compId,
                showMaskOverlay = true,
                activeSmartMaskTarget = target,
                activeSheet = EditorActiveSheet.NONE,
                interactionMode = EditorInteractionMode.TUNE,
                isGeneratingSmartMask = false
            )
        }
    }

    private fun hydratePendingSubjectMasksIfNeeded() {
        val graph = historyManager.state().currentGraph
        var needSubject = false
        var needSky = false
        for (node in graph.nodes) {
            node.effectiveMaskStack()?.components?.forEach { comp ->
                if (comp is MaskComponent.SubjectSegmentation && comp.needsGeneration) {
                    if (comp.target.usesForegroundSubjectMatte()) needSubject = true else needSky = true
                }
            }
        }
        if (!needSubject && !needSky) return

        val hydrateToken = hydrateMaskGen.advance()
        hydrateMaskJob?.cancel()
        hydrateMaskJob = viewModelScope.launch {
            val computed = withContext(Dispatchers.Default) {
                proxyBitmapLeases.withLease { bmp, leaseGen ->
                    val subjRes = if (needSubject) {
                        cachedSubjectSegmentation ?: SubjectSegmentationEngine.segmentBitmap(bmp)
                    } else null
                    val skyRes = if (needSky) {
                        cachedSkySegmentation ?: SkyZoneSegmentationEngine.segmentSkyBitmap(bmp)
                    } else null
                    Triple(leaseGen, subjRes, skyRes)
                }
            } ?: return@launch
            if (!hydrateMaskGen.isCurrent(hydrateToken)) return@launch
            val (leaseGen, subjRes, skyRes) = computed
            if (leaseGen != proxyBitmapLeases.currentGeneration()) return@launch
            if (subjRes != null) cachedSubjectSegmentation = subjRes
            if (skyRes != null) cachedSkySegmentation = skyRes

            val latest = historyManager.state().currentGraph
            var updated = latest
            for (node in latest.nodes) {
                val stack = node.effectiveMaskStack() ?: continue
                if (stack.components.none { it is MaskComponent.SubjectSegmentation && it.needsGeneration }) continue
                val nextStack = stack.copy(
                    components = stack.components.map { comp ->
                        if (comp is MaskComponent.SubjectSegmentation && comp.needsGeneration) {
                            val res = if (comp.target.usesForegroundSubjectMatte()) subjRes else skyRes
                            if (res != null) {
                                comp.copy(
                                    maskWidth = res.width,
                                    maskHeight = res.height,
                                    alphaB64 = res.alphaB64,
                                    confidence = res.confidence,
                                    isFallback = res.isFallback
                                ).sanitized()
                            } else comp
                        } else {
                            comp
                        }
                    }
                )
                updated = updated.setNodeMaskStack(node.id, nextStack)
            }
            if (updated != latest) {
                historyManager.commit(updated, actionLabel = "Re-evaluate Smart Mask")
                syncHistoryToUiState(scheduleAutoSave = true)
            }
        }
    }

    fun selectMaskComponent(componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val node = currentGraph.findNode(_uiState.value.selectedNodeId ?: EditNodeId("")) ?: return
        val comp = node.effectiveMaskStack()?.findComponent(componentId) ?: return
        val tool = EditorMaskMutations.toolModeForComponent(comp)
        val target = (comp as? MaskComponent.SubjectSegmentation)?.target
        stateStore.saveSelectedMaskComponentId(componentId)
        stateStore.saveActiveMaskTool(tool)
        if (target != null) {
            stateStore.saveActiveSmartMaskTarget(target)
        }
        _uiState.update {
            it.copy(
                selectedMaskComponentId = componentId,
                activeMaskTool = tool,
                activeSmartMaskTarget = target ?: it.activeSmartMaskTarget
            )
        }
    }

    private fun smartTargetForTool(tool: MaskToolMode): SubjectMaskTarget? = when (tool) {
        MaskToolMode.SUBJECT -> SubjectMaskTarget.SUBJECT
        MaskToolMode.BACKGROUND -> SubjectMaskTarget.BACKGROUND
        MaskToolMode.SKY -> SubjectMaskTarget.SKY
        else -> null
    }

    private fun maskToolForSmartTarget(target: SubjectMaskTarget): MaskToolMode = when (target) {
        SubjectMaskTarget.SUBJECT -> MaskToolMode.SUBJECT
        SubjectMaskTarget.BACKGROUND -> MaskToolMode.BACKGROUND
        SubjectMaskTarget.SKY -> MaskToolMode.SKY
    }

    fun selectMaskRefinementParam(index: Int) {
        val clamped = index.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)
        stateStore.saveMaskRefinementParamIndex(clamped)
        _uiState.update {
            it.copy(
                activeMaskRefinementParamIndex = clamped,
                gestureOverlay = it.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun applyActiveMaskRefinementValue(value: Float) {
        val idx = _uiState.value.activeMaskRefinementParamIndex.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)
        updateActiveMaskRefinement { cur ->
            MaskRefinementEngine.withParamValue(cur, idx, value)
        }
    }

    fun updateActiveMaskRefinement(transform: (MaskRefinementParams) -> MaskRefinementParams) {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.updateMaskRefinement(currentGraph, nodeId, transform)
        if (nextGraph != currentGraph) {
            val label = MaskRefinementEngine.paramLabel(_uiState.value.activeMaskRefinementParamIndex)
            historyManager.commit(nextGraph, actionLabel = "Mask Refine: $label", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun resetActiveMaskRefinement() {
        val nodeId = _uiState.value.selectedNodeId ?: return
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.resetMaskRefinement(currentGraph, nodeId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Reset Mask Refine")
            syncHistoryToUiState(scheduleAutoSave = true)
            _uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
        }
    }

    fun updateActiveRadialMask(transform: (MaskComponent.RadialGradient) -> MaskComponent.RadialGradient) {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = EditorMaskMutations.updateRadialComponent(currentGraph, nodeId, compId, transform)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Radial Mask", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun updateActiveLinearMask(transform: (MaskComponent.LinearGradient) -> MaskComponent.LinearGradient) {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = EditorMaskMutations.updateLinearComponent(currentGraph, nodeId, compId, transform)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Linear Mask", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun updateActiveLuminanceRange(transform: (MaskComponent.LuminanceRange) -> MaskComponent.LuminanceRange) {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = EditorMaskMutations.updateLuminanceRangeComponent(currentGraph, nodeId, compId, transform)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Luminance Range", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun applyLuminanceRangePreset(preset: MaskComponent.LuminanceRange) {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = EditorMaskMutations.updateLuminanceRangeComponent(currentGraph, nodeId, compId) { cur ->
            preset.copy(
                id = cur.id,
                isEnabled = true,
                combineMode = cur.combineMode,
                inverted = cur.inverted,
                opacity = cur.opacity
            ).sanitized()
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Luminance Preset: ${preset.label}")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun updateActiveColorRange(transform: (MaskComponent.ColorRange) -> MaskComponent.ColorRange) {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = EditorMaskMutations.updateColorRangeComponent(currentGraph, nodeId, compId, transform)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Color Range", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun pickColorRangeSample(u: Float, v: Float) {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val (sr, sg, sb) = sampleLinearColorAtCanvasUv(u, v)
        val (nextGraph, compId) = EditorMaskMutations.upsertColorRangeSample(
            graph = currentGraph,
            nodeId = nodeId,
            preferredComponentId = state.selectedMaskComponentId,
            sampleX = u.coerceIn(0f, 1f),
            sampleY = v.coerceIn(0f, 1f),
            targetR = sr,
            targetG = sg,
            targetB = sb
        )
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Sample Color Range", coalesceSameAction = true)
            stateStore.saveSelectedMaskComponentId(compId)
            _uiState.update {
                it.copy(
                    selectedMaskComponentId = compId,
                    gestureOverlay = it.gestureOverlay.copy(hasInteractedWithGesture = true)
                )
            }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun addMaskBrushStroke(rawPoints: List<MaskBrushPoint>) {
        if (rawPoints.isEmpty()) return
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val node = currentGraph.findNode(state.selectedNodeId ?: EditNodeId("")) ?: return
        val brush = state.maskBrushSettings.sanitized()
        val simplified = MaskEngine.simplifyStrokePoints(
            rawPoints = rawPoints,
            minSpacingUv = (brush.size * 0.16f).coerceIn(0.0025f, 0.014f)
        )
        if (simplified.isEmpty()) return
        val isEraser = state.activeMaskTool == MaskToolMode.ERASER
        val stroke = MaskBrushStroke(
            points = simplified,
            size = brush.size,
            feather = brush.feather,
            flow = brush.flow,
            opacity = brush.opacity,
            isEraser = isEraser
        ).sanitized()
        val (nextGraph, layerId) = EditorMaskMutations.appendBrushStroke(
            graph = currentGraph,
            nodeId = node.id,
            preferredComponentId = state.selectedMaskComponentId,
            stroke = stroke
        )
        if (nextGraph != currentGraph) {
            val action = if (isEraser) "${node.label}: Erase Mask" else "${node.label}: Paint Mask"
            historyManager.commit(nextGraph, actionLabel = action)
            stateStore.saveSelectedMaskComponentId(layerId)
            _uiState.update {
                it.copy(
                    selectedMaskComponentId = layerId,
                    gestureOverlay = it.gestureOverlay.copy(hasInteractedWithGesture = true)
                )
            }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun undoLastMaskBrushStroke() {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val nextGraph = EditorMaskMutations.undoLastBrushStroke(currentGraph, nodeId, state.selectedMaskComponentId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Undo Mask Stroke")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun toggleMaskOverlay() {
        val next = !_uiState.value.showMaskOverlay
        stateStore.saveShowMaskOverlay(next)
        _uiState.update { it.copy(showMaskOverlay = next) }
    }

    fun toggleActiveMaskInvert() {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val compId = state.selectedMaskComponentId
        val nextGraph = if (compId != null) {
            EditorMaskMutations.toggleComponentInverted(currentGraph, nodeId, compId)
        } else {
            EditorMaskMutations.toggleGlobalMaskInverted(currentGraph, nodeId)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Invert Mask")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun setActiveMaskCombineMode(mode: MaskCombineMode) {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = EditorMaskMutations.setComponentCombineMode(currentGraph, nodeId, compId, mode)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Mask Combine: ${mode.displayName}")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun adjustActiveMaskFeather(delta: Float) {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = EditorMaskMutations.adjustComponentFeather(currentGraph, nodeId, compId, delta)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Mask Feather", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun adjustActiveMaskOpacity(delta: Float) {
        val state = _uiState.value
        val currentGraph = historyManager.state().currentGraph
        val nodeId = state.selectedNodeId ?: return
        val compId = state.selectedMaskComponentId
        val nextGraph = if (compId != null) {
            EditorMaskMutations.adjustComponentOpacity(currentGraph, nodeId, compId, delta)
        } else {
            EditorMaskMutations.adjustGlobalMaskOpacity(currentGraph, nodeId, delta)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Mask Opacity", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun adjustMaskBrushSettings(
        sizeDelta: Float = 0f,
        featherDelta: Float = 0f,
        flowDelta: Float = 0f,
        opacityDelta: Float = 0f
    ) {
        val cur = _uiState.value.maskBrushSettings
        val next = cur.copy(
            size = cur.size + sizeDelta,
            feather = cur.feather + featherDelta,
            flow = cur.flow + flowDelta,
            opacity = cur.opacity + opacityDelta
        ).sanitized()
        stateStore.saveMaskBrushSettings(next)
        _uiState.update { it.copy(maskBrushSettings = next) }
    }

    fun toggleMaskComponentEnabled(nodeId: EditNodeId, componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.toggleComponentEnabled(currentGraph, nodeId, componentId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Toggle Mask Component")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun toggleMaskComponentInverted(nodeId: EditNodeId, componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.toggleComponentInverted(currentGraph, nodeId, componentId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Invert Mask Component")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun setMaskComponentCombineMode(nodeId: EditNodeId, componentId: String, mode: MaskCombineMode) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.setComponentCombineMode(currentGraph, nodeId, componentId, mode)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Mask Mode: ${mode.displayName}")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun duplicateMaskComponent(nodeId: EditNodeId, componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val (nextGraph, dupId) = EditorMaskMutations.duplicateComponent(currentGraph, nodeId, componentId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Duplicate Mask Component")
            if (dupId != null) {
                stateStore.saveSelectedMaskComponentId(dupId)
                _uiState.update { it.copy(selectedMaskComponentId = dupId) }
            }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun removeMaskComponent(nodeId: EditNodeId, componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val (nextGraph, nextSelected) = EditorMaskMutations.removeComponent(currentGraph, nodeId, componentId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Remove Mask Component")
            stateStore.saveSelectedMaskComponentId(nextSelected)
            _uiState.update { it.copy(selectedMaskComponentId = nextSelected) }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun toggleGlobalMaskInverted(nodeId: EditNodeId) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.toggleGlobalMaskInverted(currentGraph, nodeId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Invert Node Mask")
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun adjustGlobalMaskOpacity(nodeId: EditNodeId, delta: Float) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.adjustGlobalMaskOpacity(currentGraph, nodeId, delta)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Node Mask Opacity", coalesceSameAction = true)
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun clearNodeMask(nodeId: EditNodeId) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.clearNodeMask(currentGraph, nodeId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Clear Mask")
            stateStore.saveSelectedMaskComponentId(null)
            _uiState.update { it.copy(selectedMaskComponentId = null) }
            syncHistoryToUiState(scheduleAutoSave = true)
        }
    }

    fun clearActiveNodeMask() {
        val nodeId = _uiState.value.selectedNodeId ?: return
        clearNodeMask(nodeId)
    }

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
    fun toggleGridOverlay() = _uiState.update { it.copy(showGridOverlay = !it.showGridOverlay) }
    fun toggleTelemetryHud() = _uiState.update { it.copy(showTelemetryHud = !it.showTelemetryHud) }
    fun dismissExifInspector() = _uiState.update { it.copy(exifInspector = ExifInspectorState.Hidden) }

    // --- Step P7S1: Looks, Film Simulations & Custom Presets ---

    fun toggleLooksMode() {
        if (_uiState.value.isLooksMode) exitLooksMode() else enterLooksMode()
    }

    fun enterLooksMode() {
        stateStore.saveIsMaskEditingMode(false)
        stateStore.saveIsLooksMode(true)
        stateStore.saveActiveSheet(EditorActiveSheet.NONE)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        _uiState.update { state ->
            state.copy(
                isMaskEditingMode = false,
                isLooksMode = true,
                activeSheet = EditorActiveSheet.NONE,
                interactionMode = EditorInteractionMode.TUNE,
                gestureOverlay = state.gestureOverlay.copy(
                    isDragging = false,
                    axisLock = GestureAxisLock.NONE,
                    showParamHud = state.historyState.currentGraph.activeLook != null
                )
            )
        }
    }

    fun exitLooksMode() {
        if (!_uiState.value.isLooksMode) return
        stateStore.saveIsLooksMode(false)
        _uiState.update { state ->
            state.copy(
                isLooksMode = false,
                gestureOverlay = state.gestureOverlay.copy(
                    isDragging = false,
                    axisLock = GestureAxisLock.NONE
                )
            )
        }
    }

    fun selectLookPackCategory(category: LookPackCategory) {
        stateStore.saveSelectedLookCategory(category)
        _uiState.update { it.copy(selectedLookCategory = category) }
    }

    private fun resolveLookPreset(lookId: String): StudioLookPreset? =
        StudioLookCatalog.findBuiltIn(lookId)
            ?: _uiState.value.customPresets.firstOrNull { it.id == lookId }
            ?: lastAppliedLookPreset?.takeIf { it.id == lookId }

    fun applyStudioLook(
        look: StudioLookPreset,
        strength: Float = StudioLookEngine.DEFAULT_LOOK_STRENGTH
    ) {
        lastAppliedLookPreset = look
        val current = historyManager.state().currentGraph
        val next = StudioLookEngine.applyLook(current, look, strength)
        historyManager.commit(next, actionLabel = "Look: ${look.name}")
        syncHistoryToUiState(scheduleAutoSave = true)
        _uiState.update {
            it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true))
        }
    }

    fun adjustActiveLookStrength(strength: Float) {
        val current = historyManager.state().currentGraph
        val activeMeta = current.activeLook
        val resolvedLook = activeMeta?.let { resolveLookPreset(it.lookId) }
            ?: StudioLookCatalog.filterLooks(
                category = _uiState.value.selectedLookCategory,
                customPresets = _uiState.value.customPresets
            ).firstOrNull()
            ?: StudioLookCatalog.builtInLooks.firstOrNull()
            ?: return

        lastAppliedLookPreset = resolvedLook
        val cleanStrength = StudioLookEngine.clampLookStrength(strength)
        val next = StudioLookEngine.applyLook(current, resolvedLook, cleanStrength)
        historyManager.commit(
            next,
            actionLabel = "Look Strength: ${resolvedLook.name}",
            coalesceSameAction = true
        )
        syncHistoryToUiState(scheduleAutoSave = true)
        _uiState.update {
            it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true))
        }
    }

    fun stepLookFromCanvasGesture(menuIndex: Int) {
        if (menuIndex <= 0) {
            clearActiveLook(emitMessage = false)
            return
        }
        val visibleLooks = StudioLookCatalog.filterLooks(
            category = _uiState.value.selectedLookCategory,
            customPresets = _uiState.value.customPresets
        )
        val target = visibleLooks.getOrNull(menuIndex - 1) ?: return
        applyStudioLook(target)
    }

    fun clearActiveLook(emitMessage: Boolean = true) {
        lastAppliedLookPreset = null
        val current = historyManager.state().currentGraph
        val next = StudioLookEngine.clearLook(current)
        if (next != current) {
            historyManager.commit(next, actionLabel = "Clear Look")
            syncHistoryToUiState(scheduleAutoSave = true)
            if (emitMessage) {
                viewModelScope.launch { _effects.emit(EditorEffect.ShowMessage("Look reset to neutral")) }
            }
        }
    }

    fun openSavePresetDialog() {
        stateStore.saveIsSavePresetDialogVisible(true)
        _uiState.update { it.copy(isSavePresetDialogVisible = true) }
    }

    fun dismissSavePresetDialog() {
        stateStore.saveIsSavePresetDialogVisible(false)
        _uiState.update { it.copy(isSavePresetDialogVisible = false) }
    }

    fun saveCurrentAsCustomPreset(name: String, subtitle: String) {
        val current = historyManager.state().currentGraph
        viewModelScope.launch {
            when (val res = customPresetRepository.createFromGraph(current, name, subtitle)) {
                is AppResult.Success -> {
                    val created = res.data
                    lastAppliedLookPreset = created
                    val latest = historyManager.state().currentGraph
                    val attributed = latest.withActiveLook(
                        ActiveLookMetadata(
                            lookId = created.id,
                            lookName = created.name,
                            strength = 1.0f
                        )
                    )
                    historyManager.commit(attributed, actionLabel = "Save Preset: ${created.name}")
                    syncHistoryToUiState(scheduleAutoSave = true)
                    stateStore.saveIsSavePresetDialogVisible(false)
                    stateStore.saveSelectedLookCategory(LookPackCategory.CUSTOM)
                    _uiState.update {
                        it.copy(
                            isSavePresetDialogVisible = false,
                            selectedLookCategory = LookPackCategory.CUSTOM
                        )
                    }
                    _effects.emit(EditorEffect.ShowMessage("Saved custom preset \"${created.name}\""))
                }
                is AppResult.Error -> {
                    _effects.emit(EditorEffect.ShowMessage(res.message))
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun openManageCustomPreset(preset: StudioLookPreset) {
        if (preset.isBuiltIn) return
        stateStore.saveManagingCustomPresetId(preset.id)
        _uiState.update { it.copy(managingCustomPreset = preset) }
    }

    fun dismissManageCustomPreset() {
        stateStore.saveManagingCustomPresetId(null)
        _uiState.update { it.copy(managingCustomPreset = null) }
    }

    fun renameCustomPreset(presetId: String, newName: String) {
        viewModelScope.launch {
            when (val res = customPresetRepository.renamePreset(presetId, newName)) {
                is AppResult.Success -> {
                    val renamed = res.data
                    if (lastAppliedLookPreset?.id == presetId) {
                        lastAppliedLookPreset = renamed
                    }
                    val current = historyManager.state().currentGraph
                    if (current.activeLook?.lookId == presetId) {
                        historyManager.commit(
                            current.withActiveLook(
                                current.activeLook.copy(lookName = renamed.name)
                            ),
                            actionLabel = "Rename Preset"
                        )
                        syncHistoryToUiState(scheduleAutoSave = true)
                    }
                    stateStore.saveManagingCustomPresetId(null)
                    _uiState.update { it.copy(managingCustomPreset = null) }
                    _effects.emit(EditorEffect.ShowMessage("Renamed preset to \"${renamed.name}\""))
                }
                is AppResult.Error -> _effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun updateCustomPresetFromCurrent(presetId: String) {
        val current = historyManager.state().currentGraph
        viewModelScope.launch {
            when (val res = customPresetRepository.updateFromGraph(presetId, current)) {
                is AppResult.Success -> {
                    val updated = res.data
                    lastAppliedLookPreset = updated
                    val latest = historyManager.state().currentGraph
                    historyManager.commit(
                        latest.withActiveLook(
                            ActiveLookMetadata(
                                lookId = updated.id,
                                lookName = updated.name,
                                strength = 1.0f
                            )
                        ),
                        actionLabel = "Update Preset: ${updated.name}"
                    )
                    syncHistoryToUiState(scheduleAutoSave = true)
                    stateStore.saveManagingCustomPresetId(null)
                    _uiState.update { it.copy(managingCustomPreset = null) }
                    _effects.emit(EditorEffect.ShowMessage("Updated custom preset \"${updated.name}\""))
                }
                is AppResult.Error -> _effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun deleteCustomPreset(presetId: String) {
        val targetName = _uiState.value.customPresets.firstOrNull { it.id == presetId }?.name ?: "Preset"
        viewModelScope.launch {
            customPresetRepository.deletePreset(presetId)
            if (lastAppliedLookPreset?.id == presetId) {
                lastAppliedLookPreset = null
            }
            if (stateStore.restorePendingExportPresetId() == presetId) {
                stateStore.savePendingExportPresetId(null)
            }
            if (stateStore.restoreManagingCustomPresetId() == presetId) {
                stateStore.saveManagingCustomPresetId(null)
            }
            val current = historyManager.state().currentGraph
            if (current.activeLook?.lookId == presetId) {
                historyManager.commit(current.withActiveLook(null), actionLabel = "Unlink Deleted Preset")
                syncHistoryToUiState(scheduleAutoSave = true)
            }
            _uiState.update { it.copy(managingCustomPreset = null) }
            _effects.emit(EditorEffect.ShowMessage("Deleted custom preset \"$targetName\""))
        }
    }

    fun openPresetPackDialog() {
        stateStore.saveIsPresetPackDialogVisible(true)
        _uiState.update { it.copy(isPresetPackDialogVisible = true) }
    }

    fun dismissPresetPackDialog() {
        stateStore.saveIsPresetPackDialogVisible(false)
        _uiState.update { it.copy(isPresetPackDialogVisible = false) }
    }

    fun prepareSinglePresetExport(preset: StudioLookPreset) {
        stateStore.savePendingExportPresetId(preset.id)
    }

    fun completeSinglePresetExport(destinationUri: Uri) {
        val presetId = stateStore.restorePendingExportPresetId() ?: return
        stateStore.savePendingExportPresetId(null)
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringPresets = true) }
            when (val res = customPresetRepository.exportSinglePresetJson(presetId)) {
                is AppResult.Error -> {
                    _uiState.update { it.copy(isTransferringPresets = false) }
                    _effects.emit(EditorEffect.ShowMessage(res.message))
                }
                is AppResult.Success -> {
                    val (fileName, json) = res.data
                    when (val write = presetDocumentStorage.writeUtf8Text(destinationUri, json)) {
                        is AppResult.Success -> {
                            _uiState.update { it.copy(isTransferringPresets = false, managingCustomPreset = null) }
                            _effects.emit(EditorEffect.ShowMessage("Exported $fileName (${write.data} bytes)"))
                        }
                        is AppResult.Error -> {
                            _uiState.update { it.copy(isTransferringPresets = false) }
                            _effects.emit(EditorEffect.ShowMessage(write.message))
                        }
                        AppResult.Loading -> Unit
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun exportPresetBackupPack(destinationUri: Uri) {
        if (_uiState.value.isTransferringPresets) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringPresets = true) }
            when (val packRes = customPresetRepository.exportBackupPackJson()) {
                is AppResult.Error -> {
                    _uiState.update { it.copy(isTransferringPresets = false) }
                    _effects.emit(EditorEffect.ShowMessage(packRes.message))
                }
                is AppResult.Success -> {
                    val (fileName, json) = packRes.data
                    when (val write = presetDocumentStorage.writeUtf8Text(destinationUri, json)) {
                        is AppResult.Success -> {
                            stateStore.saveIsPresetPackDialogVisible(false)
                            _uiState.update {
                                it.copy(
                                    isTransferringPresets = false,
                                    isPresetPackDialogVisible = false
                                )
                            }
                            _effects.emit(
                                EditorEffect.ShowMessage(
                                    "Backed up ${_uiState.value.customPresets.size} preset(s) to $fileName"
                                )
                            )
                        }
                        is AppResult.Error -> {
                            _uiState.update { it.copy(isTransferringPresets = false) }
                            _effects.emit(EditorEffect.ShowMessage(write.message))
                        }
                        AppResult.Loading -> Unit
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun inspectPresetPackUri(sourceUri: Uri) {
        if (_uiState.value.isTransferringPresets) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringPresets = true) }
            when (val readRes = presetDocumentStorage.readUtf8Text(sourceUri)) {
                is AppResult.Error -> {
                    _uiState.update { it.copy(isTransferringPresets = false) }
                    _effects.emit(EditorEffect.ShowMessage(readRes.message))
                }
                is AppResult.Success -> {
                    val json = readRes.data
                    when (val previewRes = customPresetRepository.previewIncomingJson(json)) {
                        is AppResult.Success -> {
                            stateStore.savePendingPresetImportJson(json)
                            stateStore.saveIsPresetPackDialogVisible(false)
                            _uiState.update {
                                it.copy(
                                    isTransferringPresets = false,
                                    isPresetPackDialogVisible = false,
                                    pendingPresetImportPreview = previewRes.data
                                )
                            }
                        }
                        is AppResult.Error -> {
                            _uiState.update { it.copy(isTransferringPresets = false) }
                            _effects.emit(EditorEffect.ShowMessage(previewRes.message))
                        }
                        AppResult.Loading -> Unit
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun selectPresetImportStrategy(strategy: PresetImportConflictStrategy) {
        stateStore.savePresetImportStrategy(strategy)
        _uiState.update { it.copy(selectedPresetImportStrategy = strategy) }
    }

    fun confirmPresetImport() {
        val json = stateStore.restorePendingPresetImportJson() ?: return
        val strategy = _uiState.value.selectedPresetImportStrategy
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringPresets = true) }
            when (val res = customPresetRepository.importFromJson(json, strategy)) {
                is AppResult.Success -> {
                    val plan = res.data
                    stateStore.savePendingPresetImportJson(null)
                    stateStore.saveSelectedLookCategory(LookPackCategory.CUSTOM)
                    // Refresh cached active preset attribution if an active custom preset was overwritten
                    val current = historyManager.state().currentGraph
                    val updatedMatch = current.activeLook?.let { active ->
                        plan.toUpsert.firstOrNull { it.id == active.lookId }
                    }
                    if (updatedMatch != null) {
                        lastAppliedLookPreset = updatedMatch
                        historyManager.commit(
                            StudioLookEngine.applyLook(current, updatedMatch, current.activeLook?.strength ?: 1f),
                            actionLabel = "Refresh Updated Preset: ${updatedMatch.name}"
                        )
                        syncHistoryToUiState(scheduleAutoSave = true)
                    }
                    _uiState.update {
                        it.copy(
                            isTransferringPresets = false,
                            pendingPresetImportPreview = null,
                            selectedLookCategory = LookPackCategory.CUSTOM
                        )
                    }
                    _effects.emit(
                        EditorEffect.ShowMessage(
                            buildString {
                                append("Imported ${plan.importedCount} preset(s)")
                                if (plan.updatedCount > 0) append(", updated ${plan.updatedCount}")
                                if (plan.renamedCount > 0) append(", renamed ${plan.renamedCount}")
                                if (plan.skippedCount > 0) append(", skipped ${plan.skippedCount} duplicate(s)")
                            }
                        )
                    )
                }
                is AppResult.Error -> {
                    _uiState.update { it.copy(isTransferringPresets = false) }
                    _effects.emit(EditorEffect.ShowMessage(res.message))
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun dismissPresetImportPreview() {
        stateStore.savePendingPresetImportJson(null)
        _uiState.update { it.copy(pendingPresetImportPreview = null) }
    }

    fun createSnapshot(name: String) {
        val (snapshot, _) = historyManager.createSnapshot(name)
        stateStore.saveComparingSnapshotId(null)
        _uiState.update { it.copy(comparingSnapshotId = null, comparingSnapshotName = null) }
        syncHistoryToUiState(scheduleAutoSave = true)
        viewModelScope.launch {
            projectDraftRepository.saveSnapshot(photoUriString, snapshot)
            _effects.emit(EditorEffect.ShowMessage("Snapshot '${snapshot.name}' saved"))
        }
    }

    fun renameSnapshot(snapshotId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val (updated, _) = historyManager.renameSnapshot(snapshotId, trimmed)
        if (updated == null) return
        syncHistoryToUiState(scheduleAutoSave = false)
        viewModelScope.launch {
            projectDraftRepository.renameSnapshot(snapshotId, updated.name)
            _effects.emit(EditorEffect.ShowMessage("Renamed snapshot to '${updated.name}'"))
        }
    }

    fun compareSnapshot(snapshotId: String) {
        val currentComparing = _uiState.value.comparingSnapshotId
        if (currentComparing == snapshotId) {
            clearSnapshotComparison()
            return
        }
        val snap = historyManager.findSnapshot(snapshotId) ?: return
        stateStore.saveComparingSnapshotId(snap.id)
        if (historyManager.state().showBeforeOriginal) {
            historyManager.setBeforeAfter(false)
            syncHistoryToUiState(scheduleAutoSave = false)
        }
        _uiState.update {
            it.copy(
                comparingSnapshotId = snap.id,
                comparingSnapshotName = snap.name,
                activeSheet = EditorActiveSheet.NONE
            )
        }
        stateStore.saveActiveSheet(EditorActiveSheet.NONE)
    }

    fun clearSnapshotComparison() {
        if (_uiState.value.comparingSnapshotId == null) return
        stateStore.saveComparingSnapshotId(null)
        _uiState.update { it.copy(comparingSnapshotId = null, comparingSnapshotName = null) }
    }

    fun restoreSnapshot(snapshotId: String) {
        stateStore.saveComparingSnapshotId(null)
        _uiState.update { it.copy(comparingSnapshotId = null, comparingSnapshotName = null) }
        historyManager.restoreSnapshot(snapshotId)
        syncHistoryToUiState(scheduleAutoSave = true)
        hydratePendingSubjectMasksIfNeeded()
        dismissSheet()
        viewModelScope.launch { _effects.emit(EditorEffect.ShowMessage("Snapshot restored")) }
    }

    fun deleteSnapshot(snapshotId: String) {
        if (_uiState.value.comparingSnapshotId == snapshotId) {
            stateStore.saveComparingSnapshotId(null)
            _uiState.update { it.copy(comparingSnapshotId = null, comparingSnapshotName = null) }
        }
        historyManager.deleteSnapshot(snapshotId)
        syncHistoryToUiState(scheduleAutoSave = false)
        viewModelScope.launch { projectDraftRepository.deleteSnapshot(snapshotId) }
    }

    fun toggleFavorite() {
        if (photoUriString.isBlank()) return
        viewModelScope.launch {
            projectDraftRepository.toggleFavorite(photoUriString)
        }
    }

    fun exportPxeRecipe(destinationUri: Uri) {
        val state = historyManager.state()
        viewModelScope.launch {
            when (val res = projectDraftRepository.exportPxeRecipeToUri(destinationUri, state.currentGraph, state.snapshots)) {
                is AppResult.Success -> _effects.emit(EditorEffect.ShowMessage("Exported .pxe recipe (${res.data} bytes)"))
                is AppResult.Error -> _effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun openExportSheet() {
        flushPendingDraftSave()
        val currentExport = _uiState.value.exportState
        if (!currentExport.isRunning) {
            _uiState.update { it.copy(exportState = ExportProgressState()) }
        }
        openSheet(EditorActiveSheet.EXPORT)
    }

    fun selectExportPreset(preset: ExportPresetProfile) {
        if (_uiState.value.exportState.isRunning || _uiState.value.batchExportState.isRunning) return
        val next = preset.toExportOptions().copy(namingConfig = _uiState.value.exportOptions.namingConfig)
        stateStore.saveExportOptions(next)
        viewModelScope.launch {
            settingsRepository.saveExportPreferences(preset.id, next)
        }
        _uiState.update { state ->
            val resetStatus = if (state.exportState.phase == ExportPhase.COMPLETE ||
                state.exportState.phase == ExportPhase.ERROR ||
                state.exportState.phase == ExportPhase.CANCELLED
            ) {
                ExportProgressState()
            } else {
                state.exportState
            }
            state.copy(
                activeExportPreset = preset,
                exportOptions = next,
                exportState = resetStatus
            )
        }
    }

    fun updateExportOptions(transform: (ExportOptions) -> ExportOptions) {
        if (_uiState.value.exportState.isRunning || _uiState.value.batchExportState.isRunning) return
        val next = _uiState.value.exportOptions.withManualMutation(transform)
        val matched = ExportPresetProfile.matchBuiltIn(next)
        stateStore.saveExportOptions(next)
        viewModelScope.launch {
            settingsRepository.saveExportPreferences(matched?.id, next)
        }
        _uiState.update { state ->
            val resetStatus = if (state.exportState.phase == ExportPhase.COMPLETE ||
                state.exportState.phase == ExportPhase.ERROR ||
                state.exportState.phase == ExportPhase.CANCELLED
            ) {
                ExportProgressState()
            } else {
                state.exportState
            }
            state.copy(
                activeExportPreset = matched,
                exportOptions = next,
                exportState = resetStatus
            )
        }
    }

    fun startMediaStoreExport() {
        runFullResExport(safDestinationUri = null)
    }

    fun startSafExport(destinationUri: Uri) {
        runFullResExport(safDestinationUri = destinationUri)
    }

    fun cancelExport() {
        exportGen.advance()
        exportJob?.cancel()
        exportJob = null
        _uiState.update {
            it.copy(
                exportState = ExportProgressState(
                    phase = ExportPhase.CANCELLED,
                    statusMessage = "Export cancelled."
                )
            )
        }
    }

    fun queueBatchPhotosForCurrentEdit(uris: List<Uri>) {
        if (uris.isEmpty() || _uiState.value.batchExportState.isRunning) return
        viewModelScope.launch {
            val resolvedItems = uris.distinct().mapIndexed { idx, uri ->
                val resolvedName = when (val assetRes = mediaRepository.resolveExternalUri(uri)) {
                    is AppResult.Success -> assetRes.data.displayName
                    else -> uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "Photo_${idx + 1}.jpg" }
                        ?: "Photo_${idx + 1}.jpg"
                }
                BatchExportItemInput(
                    itemId = "ed_batch_$idx",
                    sourceUriString = uri.toString(),
                    displayName = resolvedName
                )
            }
            stateStore.saveBatchQueuedItems(resolvedItems)
            _uiState.update {
                it.copy(
                    batchQueuedItems = resolvedItems,
                    batchExportState = BatchExportProgressState()
                )
            }
            openSheet(EditorActiveSheet.BATCH_EXPORT)
        }
    }

    fun startBatchApplyExport() {
        val state = _uiState.value
        if (state.batchExportState.isRunning || state.batchQueuedItems.isEmpty()) return
        val currentGraph = historyManager.state().currentGraph
        val itemsWithRecipe = state.batchQueuedItems.map { item ->
            item.copy(overrideGraph = currentGraph.copy(sourceUri = item.sourceUriString))
        }
        val options = state.exportOptions.sanitized()
        val token = batchExportGen.advance()
        val batchId = "ed_${System.currentTimeMillis() % 1_000_000}_$token"
        batchExportJob?.cancel()
        batchExportJob = viewModelScope.launch {
            try {
                val hw = _uiState.value.hardwareProfile ?: hardwareProfileInspector.ensureProbed()
                if (!batchExportGen.isCurrent(token)) return@launch

                val summary = batchExportEngine.runBatch(
                    items = itemsWithRecipe,
                    options = options,
                    hardwareProfile = hw,
                    batchId = batchId,
                    onProgress = { progress ->
                        if (batchExportGen.isCurrent(token)) {
                            _uiState.update { it.copy(batchExportState = progress) }
                        }
                    },
                    onItemCompleted = { itemResult ->
                        withContext(NonCancellable) {
                            exportHistoryRepository.recordBatchItem(
                                batchId = batchId,
                                options = options,
                                item = itemResult
                            )
                        }
                    }
                )
                if (batchExportGen.isCurrent(token)) {
                    _effects.emit(
                        EditorEffect.ShowMessage(
                            "Batch complete: ${summary.succeededCount} saved" +
                                if (summary.failedCount > 0) ", ${summary.failedCount} failed" else ""
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    fun cancelBatchExport() {
        if (!_uiState.value.batchExportState.isRunning) return
        batchExportJob?.cancel()
        batchExportJob = null
        _effects.tryEmit(EditorEffect.ShowMessage("Batch export cancelled"))
    }

    fun selectHistoryFilter(filter: ExportHistoryFilter) {
        stateStore.saveHistoryFilter(filter)
        _uiState.update { it.copy(historyFilter = filter) }
    }

    fun deleteExportHistoryEntry(id: Long) {
        viewModelScope.launch {
            exportHistoryRepository.deleteEntry(id)
        }
    }

    fun clearExportHistory() {
        viewModelScope.launch {
            exportHistoryRepository.clearHistory()
        }
    }

    private fun runFullResExport(safDestinationUri: Uri?) {
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        val options = _uiState.value.exportOptions.sanitized()
        val graph = historyManager.state().currentGraph
        val token = exportGen.advance()
        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            try {
                val hw = _uiState.value.hardwareProfile ?: hardwareProfileInspector.ensureProbed()
                if (!exportGen.isCurrent(token)) return@launch
                val uri = Uri.parse(photoUriString)
                val progressCallback: (ExportProgressState) -> Unit = { progress ->
                    if (exportGen.isCurrent(token)) {
                        _uiState.update { it.copy(exportState = progress) }
                    }
                }
                val result = if (safDestinationUri != null) {
                    fullResExportEngine.exportToSafUri(
                        sourceUri = uri,
                        sourceDisplayName = ready.displayName,
                        destinationUri = safDestinationUri,
                        graph = graph,
                        options = options,
                        hardwareProfile = hw,
                        onProgress = progressCallback
                    )
                } else {
                    fullResExportEngine.exportToMediaStore(
                        sourceUri = uri,
                        sourceDisplayName = ready.displayName,
                        graph = graph,
                        options = options,
                        hardwareProfile = hw,
                        onProgress = progressCallback
                    )
                }
                if (!exportGen.isCurrent(token)) return@launch
                when (result) {
                    is AppResult.Success -> {
                        val exported = result.data
                        exportHistoryRepository.recordSingleSuccess(
                            sourceUri = photoUriString,
                            sourceDisplayName = ready.displayName,
                            options = options,
                            result = exported
                        )
                        _uiState.update {
                            it.copy(
                                exportState = ExportProgressState(
                                    phase = ExportPhase.COMPLETE,
                                    completedTiles = it.exportState.totalTiles,
                                    totalTiles = it.exportState.totalTiles,
                                    statusMessage = "Saved ${exported.displayName}",
                                    lastResult = exported
                                )
                            )
                        }
                        _effects.emit(
                            EditorEffect.ShowMessage(
                                "Exported ${exported.displayName} (${exported.outputWidth}×${exported.outputHeight})"
                            )
                        )
                    }
                    is AppResult.Error -> {
                        exportHistoryRepository.recordSingleFailure(
                            sourceUri = photoUriString,
                            sourceDisplayName = ready.displayName,
                            options = options,
                            errorMessage = result.message
                        )
                        _uiState.update {
                            it.copy(
                                exportState = ExportProgressState(
                                    phase = ExportPhase.ERROR,
                                    statusMessage = result.message,
                                    errorMessage = result.message
                                )
                            )
                        }
                        _effects.emit(EditorEffect.ShowMessage(result.message))
                    }
                    AppResult.Loading -> Unit
                }
            } catch (ce: CancellationException) {
                if (exportGen.isCurrent(token)) {
                    _uiState.update {
                        it.copy(
                            exportState = ExportProgressState(
                                phase = ExportPhase.CANCELLED,
                                statusMessage = "Export cancelled."
                            )
                        )
                    }
                }
                throw ce
            }
        }
    }

    fun importPxeRecipe(sourceUri: Uri) {
        importRecipeJob?.cancel()
        importRecipeJob = viewModelScope.launch {
            when (val res = projectDraftRepository.importPxeRecipeFromUri(sourceUri)) {
                is AppResult.Success -> {
                    val doc = res.data
                    historyManager.replaceFromImportedRecipe(doc.graph, doc.snapshots)
                    doc.snapshots.forEach { snap -> projectDraftRepository.saveSnapshot(photoUriString, snap) }
                    syncHistoryToUiState(scheduleAutoSave = true)
                    hydratePendingSubjectMasksIfNeeded()
                    _effects.emit(EditorEffect.ShowMessage("Imported .pxe recipe (${doc.graph.nodes.size} nodes)"))
                }
                is AppResult.Error -> _effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun dismissRecoveryBanner() {
        stateStore.saveRecoveryBannerDismissed(true)
        _uiState.update { it.copy(recoveryBanner = it.recoveryBanner.copy(visible = false)) }
    }

    fun revertRecoveredDraftToOriginal() {
        stateStore.saveRecoveryBannerDismissed(true)
        historyManager.resetAll()
        _uiState.update { it.copy(recoveryBanner = it.recoveryBanner.copy(visible = false)) }
        syncHistoryToUiState(scheduleAutoSave = true)
        _effects.tryEmit(EditorEffect.ShowMessage("Reverted to original (Undo available)"))
    }

    fun flushPendingDraftSave() {
        if (!hasPendingAutoSave) return
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        val currentGraph = historyManager.state().currentGraph
        if (!DraftRecoveryEngine.hasMeaningfulEdits(currentGraph) && !_uiState.value.isDraftPinned) {
            hasPendingAutoSave = false
            return
        }
        autoSaveJob?.cancel()
        autoSaveJob = null
        hasPendingAutoSave = false
        val saveToken = draftSaveGen.advance()
        val now = System.currentTimeMillis()
        projectDraftRepository.flushDraftAsync(
            draft = ProjectDraft(
                photoUri = photoUriString,
                displayName = ready.displayName,
                formatName = ready.descriptor.format.name,
                width = ready.descriptor.width,
                height = ready.descriptor.height,
                graphJson = currentGraph.toCompactJson(),
                updatedAtMillis = now
            ),
            generation = saveToken,
            isCurrentGeneration = { draftSaveGen.isCurrent(it) }
        )
        _uiState.update {
            it.copy(
                draftSaveStatus = DraftAutoSaveStatus.SAVED,
                lastSavedDraftAtMillis = now
            )
        }
    }

    fun togglePinDraft() {
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        viewModelScope.launch {
            if (_uiState.value.isDraftPinned) {
                hasPendingAutoSave = false
                autoSaveJob?.cancel()
                projectDraftRepository.deleteDraftByUri(photoUriString)
                _uiState.update { it.copy(draftSaveStatus = DraftAutoSaveStatus.IDLE) }
                _effects.emit(EditorEffect.ShowMessage("Draft removed from local library"))
            } else {
                hasPendingAutoSave = false
                autoSaveJob?.cancel()
                persistDraftToRoom(ready, historyManager.state().currentGraph)
                _effects.emit(EditorEffect.ShowMessage("Draft registered locally"))
            }
        }
    }

    fun openExifInspector() {
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready
        val syntheticPhoto = PhotoAsset(
            id = photoUriString.hashCode().toLong(),
            uriString = photoUriString,
            displayName = ready?.displayName ?: "Image",
            mimeType = ready?.descriptor?.format?.canonicalMimeType.orEmpty(),
            format = ready?.descriptor?.format ?: ImageFormat.UNKNOWN,
            sizeBytes = 0L,
            width = ready?.descriptor?.width ?: 0,
            height = ready?.descriptor?.height ?: 0,
            dateModifiedSeconds = System.currentTimeMillis() / 1000L,
            dateTakenMillis = null,
            bucketId = "editor",
            bucketDisplayName = "Studio",
            relativePath = null
        )
        cachedExif?.let { existing ->
            _uiState.update { it.copy(exifInspector = ExifInspectorState.Loaded(syntheticPhoto, existing)) }
            return
        }
        _uiState.update { it.copy(exifInspector = ExifInspectorState.Loading(syntheticPhoto)) }
        viewModelScope.launch {
            when (val result = mediaRepository.readExifForUri(Uri.parse(photoUriString))) {
                is AppResult.Success -> {
                    cachedExif = result.data
                    _uiState.update { it.copy(exifInspector = ExifInspectorState.Loaded(syntheticPhoto, result.data)) }
                }
                is AppResult.Error -> _uiState.update {
                    it.copy(exifInspector = ExifInspectorState.Error(syntheticPhoto, result.message))
                }
                AppResult.Loading -> Unit
            }
        }
    }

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
            scheduleDebouncedDraftSave(hState.currentGraph)
        }
    }

    private fun scheduleDebouncedDraftSave(graph: EditGraph) {
        autoSaveJob?.cancel()
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        hasPendingAutoSave = true
        _uiState.update { it.copy(draftSaveStatus = DraftAutoSaveStatus.PENDING) }
        val saveToken = draftSaveGen.advance()
        autoSaveJob = viewModelScope.launch {
            delay(AUTO_SAVE_DEBOUNCE_MS)
            if (!draftSaveGen.isCurrent(saveToken)) return@launch
            persistDraftToRoom(ready, graph, saveToken)
        }
    }

    private suspend fun persistDraftToRoom(
        ready: EditorCanvasState.Ready,
        graph: EditGraph,
        saveToken: Long = draftSaveGen.advance()
    ) {
        val now = System.currentTimeMillis()
        projectDraftRepository.saveDraftIfLatest(
            draft = ProjectDraft(
                photoUri = photoUriString,
                displayName = ready.displayName,
                formatName = ready.descriptor.format.name,
                width = ready.descriptor.width,
                height = ready.descriptor.height,
                graphJson = graph.toCompactJson(),
                updatedAtMillis = now
            ),
            generation = saveToken,
            isCurrentGeneration = { draftSaveGen.isCurrent(it) }
        )
        if (draftSaveGen.isCurrent(saveToken)) {
            hasPendingAutoSave = false
            _uiState.update {
                it.copy(
                    draftSaveStatus = DraftAutoSaveStatus.SAVED,
                    lastSavedDraftAtMillis = now
                )
            }
        }
    }

    override fun onCleared() {
        flushPendingDraftSave()
        previewLoadGen.advance()
        smartMaskGen.advance()
        hydrateMaskGen.advance()
        autoAnalyzeGen.advance()
        healGen.advance()
        exportGen.advance()
        batchExportGen.advance()
        loadPreviewJob?.cancel()
        draftStatusJob?.cancel()
        favoriteStatusJob?.cancel()
        autoSaveJob?.cancel()
        smartMaskJob?.cancel()
        hydrateMaskJob?.cancel()
        autoAnalyzeJob?.cancel()
        healJob?.cancel()
        importRecipeJob?.cancel()
        exportJob?.cancel()
        batchExportJob?.cancel()
        presetTransferJob?.cancel()
        cachedHistogram = null
        cachedAutoWb = null
        cachedAutoStraightenDeg = null
        cachedSubjectSegmentation = null
        cachedSkySegmentation = null
        activeProxyBitmap = null
        _uiState.update { it.copy(canvasState = EditorCanvasState.Loading, lumaHistogram = emptyList()) }
        proxyBitmapLeases.retireAll()
        super.onCleared()
    }

    private fun recycleBitmapSafely(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) runCatching { bitmap.recycle() }
    }

    companion object {
        private const val AUTO_SAVE_DEBOUNCE_MS = 600L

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
                    memoryPressureEvents = memoryPressureEvents,
                    savedStateHandle = extras.createSavedStateHandle()
                ) as T
        }
    }
}
