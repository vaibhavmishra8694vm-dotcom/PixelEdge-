package com.example.ui.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.core.common.AppResult
import com.example.core.gpu.GpuRenderTelemetry
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.AutoToneAnalyzer
import com.example.core.imaging.AutoWhiteBalanceSuggestion
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CropAspectRatio
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HslBand
import com.example.core.imaging.LuminanceHistogram
import com.example.core.imaging.NormalizedCropRect
import com.example.core.imaging.PyramidProxyGenerator
import com.example.core.imaging.StudioMaskPreset
import com.example.core.ml.HardwareProfileInspector
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.domain.model.ExifSummary
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import com.example.ui.gallery.ExifInspectorState
import com.example.ui.navigation.PixelEdgeRoutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    private val mediaRepository: MediaRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val hardwareProfileInspector: HardwareProfileInspector,
    val memoryPressureEvents: SharedFlow<Int>,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val stateStore = EditorSavedStateStore(savedStateHandle)
    private val photoUriString: String = savedStateHandle
        .get<String>(PixelEdgeRoutes.ARG_PHOTO_URI)
        .orEmpty()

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
                initialHslBand
            ),
            interactionMode = stateStore.restoreInteractionMode(),
            viewport = stateStore.restoreViewport(),
            activeSheet = stateStore.restoreActiveSheet(),
            showCropFrameOverlay = stateStore.restoreShowCropFrameOverlay()
        )
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<EditorEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<EditorEffect> = _effects.asSharedFlow()

    private var cachedExif: ExifSummary? = null
    private var cachedHistogram: LuminanceHistogram? = null
    private var cachedAutoWb: AutoWhiteBalanceSuggestion? = null
    private var cachedAutoStraightenDeg: Float? = null
    private var activeProxyBitmap: Bitmap? = null
    private var autoSaveJob: Job? = null

    init {
        observeHardwareProfile()
        observeDraftStatus()
        loadFullResolutionPreview()
    }

    private fun observeHardwareProfile() {
        viewModelScope.launch {
            hardwareProfileInspector.profile.collectLatest { profile ->
                _uiState.update { it.copy(hardwareProfile = profile) }
            }
        }
    }

    private fun observeDraftStatus() {
        if (photoUriString.isBlank()) return
        viewModelScope.launch {
            projectDraftRepository.observeDraftByUri(photoUriString).collectLatest { draft ->
                _uiState.update { it.copy(isDraftPinned = draft != null) }
            }
        }
    }

    fun loadFullResolutionPreview() {
        if (photoUriString.isBlank()) {
            _uiState.update { it.copy(canvasState = EditorCanvasState.Error("No image URI was provided.")) }
            return
        }

        viewModelScope.launch {
            val previousBitmap = activeProxyBitmap
            activeProxyBitmap = null
            cachedHistogram = null
            cachedAutoWb = null
            cachedAutoStraightenDeg = null
            _uiState.update { it.copy(canvasState = EditorCanvasState.Loading, lumaHistogram = emptyList()) }
            recycleBitmapSafely(previousBitmap)

            val hw = hardwareProfileInspector.ensureProbed()
            val uri = Uri.parse(photoUriString)

            if (!stateStore.hasSavedGraph()) {
                val persistedDraft = projectDraftRepository.getDraftByUri(photoUriString)
                val restored = persistedDraft?.graphJson?.let { json ->
                    (PxeRecipeCodec.decode(json) as? AppResult.Success)?.data?.graph
                }
                if (restored != null && restored.nodes.isNotEmpty()) {
                    historyManager.commit(restored.copy(sourceUri = photoUriString), "Restored Draft")
                }
            }
            val savedSnapshots = projectDraftRepository.getSnapshotsForPhoto(photoUriString)
            if (savedSnapshots.isNotEmpty()) {
                historyManager.replaceSnapshots(savedSnapshots)
            }
            syncHistoryToUiState(scheduleAutoSave = false)

            val resolvedMeta = mediaRepository.resolveExternalUri(uri)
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
                    activeProxyBitmap = session.proxyBitmap
                    val (histogram, wbSuggestion) = withContext(Dispatchers.Default) {
                        AutoToneAnalyzer.computeHistogramFromBitmap(session.proxyBitmap) to
                            ColorGradingEngine.analyzeAutoWhiteBalance(session.proxyBitmap)
                    }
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
                }
                is AppResult.Error -> _uiState.update {
                    it.copy(canvasState = EditorCanvasState.Error(sessionResult.message))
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
                requestedIndex = currentState.selectedParamIndex
            )
        } else {
            0
        }
        stateStore.saveSelectedNode(nodeId, nextParamIndex)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        _uiState.update { state ->
            state.copy(
                selectedNodeId = nodeId,
                selectedParamIndex = nextParamIndex,
                interactionMode = EditorInteractionMode.TUNE,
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
            hslBand = state.selectedHslBand
        )
        val spec = params.getOrNull(state.selectedParamIndex.coerceIn(0, params.lastIndex)) ?: return
        val nextGraph = EditorGraphMutations.applyParamValue(graph, node, spec, state.selectedCurveChannel, value)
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
            hslBand = state.selectedHslBand
        )
        val spec = params.getOrNull(state.selectedParamIndex.coerceIn(0, params.lastIndex)) ?: return
        val nextGraph = EditorGraphMutations.applyParamValue(
            graph,
            node,
            spec,
            state.selectedCurveChannel,
            spec.defaultValue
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

    fun applyAutoToActiveNode() {
        val bitmap = activeProxyBitmap
        viewModelScope.launch {
            val hist = cachedHistogram ?: if (bitmap != null && !bitmap.isRecycled) {
                withContext(Dispatchers.Default) { AutoToneAnalyzer.computeHistogramFromBitmap(bitmap) }
                    .also { cachedHistogram = it }
            } else {
                null
            }
            val wb = cachedAutoWb ?: if (bitmap != null && !bitmap.isRecycled) {
                withContext(Dispatchers.Default) { ColorGradingEngine.analyzeAutoWhiteBalance(bitmap) }
                    .also { cachedAutoWb = it }
            } else {
                null
            }
            val state = _uiState.value
            val currentGraph = historyManager.state().currentGraph
            val activeNode = currentGraph.findNode(state.selectedNodeId ?: EditNodeId(""))
                ?: currentGraph.nodes.firstOrNull()
                ?: return@launch
            val straightenDeg = if (activeNode.kind == EditNodeKind.CROP_TRANSFORM) {
                cachedAutoStraightenDeg ?: if (bitmap != null && !bitmap.isRecycled) {
                    withContext(Dispatchers.Default) { GeometryTransformEngine.estimateAutoStraightenDegrees(bitmap) }
                        .also { cachedAutoStraightenDeg = it }
                } else {
                    0f
                }
            } else {
                0f
            }
            val (nextGraph, message) = EditorGraphMutations.applyAutoForNode(
                graph = currentGraph,
                node = activeNode,
                histogram = hist,
                wbSuggestion = wb,
                autoStraightenDeg = straightenDeg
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

    fun createSnapshot(name: String) {
        val (snapshot, _) = historyManager.createSnapshot(name)
        syncHistoryToUiState(scheduleAutoSave = true)
        viewModelScope.launch {
            projectDraftRepository.saveSnapshot(photoUriString, snapshot)
            _effects.emit(EditorEffect.ShowMessage("Snapshot '${snapshot.name}' saved"))
        }
    }

    fun restoreSnapshot(snapshotId: String) {
        historyManager.restoreSnapshot(snapshotId)
        syncHistoryToUiState(scheduleAutoSave = true)
        dismissSheet()
        viewModelScope.launch { _effects.emit(EditorEffect.ShowMessage("Snapshot restored")) }
    }

    fun deleteSnapshot(snapshotId: String) {
        historyManager.deleteSnapshot(snapshotId)
        syncHistoryToUiState(scheduleAutoSave = false)
        viewModelScope.launch { projectDraftRepository.deleteSnapshot(snapshotId) }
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

    fun importPxeRecipe(sourceUri: Uri) {
        viewModelScope.launch {
            when (val res = projectDraftRepository.importPxeRecipeFromUri(sourceUri)) {
                is AppResult.Success -> {
                    val doc = res.data
                    historyManager.replaceFromImportedRecipe(doc.graph, doc.snapshots)
                    doc.snapshots.forEach { snap -> projectDraftRepository.saveSnapshot(photoUriString, snap) }
                    syncHistoryToUiState(scheduleAutoSave = true)
                    _effects.emit(EditorEffect.ShowMessage("Imported .pxe recipe (${doc.graph.nodes.size} nodes)"))
                }
                is AppResult.Error -> _effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun togglePinDraft() {
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        viewModelScope.launch {
            if (_uiState.value.isDraftPinned) {
                projectDraftRepository.deleteDraftByUri(photoUriString)
                _effects.emit(EditorEffect.ShowMessage("Draft removed from local library"))
            } else {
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
            val validParamIdx = stateStore.clampParamIndex(
                graph = hState.currentGraph,
                nodeId = validSelected,
                curveChannel = state.selectedCurveChannel,
                wheelZone = state.selectedColorWheelZone,
                hslBand = state.selectedHslBand,
                requestedIndex = state.selectedParamIndex
            )
            stateStore.saveSelectedNode(validSelected, validParamIdx)
            state.copy(
                canvasState = updatedCanvas,
                historyState = hState,
                selectedNodeId = validSelected,
                selectedParamIndex = validParamIdx
            )
        }
        if (scheduleAutoSave) scheduleDebouncedDraftSave(hState.currentGraph)
    }

    private fun scheduleDebouncedDraftSave(graph: EditGraph) {
        autoSaveJob?.cancel()
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        autoSaveJob = viewModelScope.launch {
            delay(AUTO_SAVE_DEBOUNCE_MS)
            persistDraftToRoom(ready, graph)
        }
    }

    private suspend fun persistDraftToRoom(ready: EditorCanvasState.Ready, graph: EditGraph) {
        projectDraftRepository.saveDraft(
            ProjectDraft(
                photoUri = photoUriString,
                displayName = ready.displayName,
                formatName = ready.descriptor.format.name,
                width = ready.descriptor.width,
                height = ready.descriptor.height,
                graphJson = graph.toCompactJson(),
                updatedAtMillis = System.currentTimeMillis()
            )
        )
    }

    override fun onCleared() {
        autoSaveJob?.cancel()
        cachedHistogram = null
        cachedAutoWb = null
        cachedAutoStraightenDeg = null
        val bitmapToRelease = activeProxyBitmap
        activeProxyBitmap = null
        _uiState.update { it.copy(canvasState = EditorCanvasState.Loading, lumaHistogram = emptyList()) }
        recycleBitmapSafely(bitmapToRelease)
        super.onCleared()
    }

    private fun recycleBitmapSafely(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) runCatching { bitmap.recycle() }
    }

    companion object {
        private const val AUTO_SAVE_DEBOUNCE_MS = 600L

        fun provideFactory(
            pyramidProxyGenerator: PyramidProxyGenerator,
            mediaRepository: MediaRepository,
            projectDraftRepository: ProjectDraftRepository,
            hardwareProfileInspector: HardwareProfileInspector,
            memoryPressureEvents: SharedFlow<Int>
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                EditorViewModel(
                    pyramidProxyGenerator = pyramidProxyGenerator,
                    mediaRepository = mediaRepository,
                    projectDraftRepository = projectDraftRepository,
                    hardwareProfileInspector = hardwareProfileInspector,
                    memoryPressureEvents = memoryPressureEvents,
                    savedStateHandle = extras.createSavedStateHandle()
                ) as T
        }
    }
}
