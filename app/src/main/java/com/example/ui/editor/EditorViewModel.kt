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
import com.example.core.gpu.ImagePyramidPlan
import com.example.core.gpu.TileGridPlan
import com.example.core.gpu.TileMemoryBudget
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditHistoryState
import com.example.core.graph.EditNodeId
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.ColorPipelineTransform
import com.example.core.imaging.ImageMetadataDescriptor
import com.example.core.imaging.PyramidProxyGenerator
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.HardwareProfileInspector
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.domain.model.ExifSummary
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import com.example.ui.gallery.ExifInspectorState
import com.example.ui.navigation.PixelEdgeRoutes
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
        val graph: EditGraph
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
    val showGraphDock: Boolean = false,
    val showSnapshotsSheet: Boolean = false,
    val showGridOverlay: Boolean = false,
    val showTelemetryHud: Boolean = true,
    val isDraftPinned: Boolean = false,
    val exifInspector: ExifInspectorState = ExifInspectorState.Hidden
)

sealed interface EditorEffect {
    data class ShowMessage(val message: String) : EditorEffect
}

class EditorViewModel(
    private val pyramidProxyGenerator: PyramidProxyGenerator,
    private val mediaRepository: MediaRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val hardwareProfileInspector: HardwareProfileInspector,
    val memoryPressureEvents: SharedFlow<Int>,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val photoUriString: String = savedStateHandle
        .get<String>(PixelEdgeRoutes.ARG_PHOTO_URI)
        .orEmpty()

    private val initialGraph: EditGraph = restoreGraphFromSavedState()
        ?: EditGraph.defaultStudioGraph(photoUriString)

    private val historyManager = EditGraphHistoryManager(
        initialGraph = initialGraph,
        initialShowBeforeOriginal = savedStateHandle.get<Boolean>(KEY_BEFORE_AFTER) ?: false
    )

    private val _uiState = MutableStateFlow(
        EditorUiState(
            uriString = photoUriString,
            historyState = historyManager.state(),
            selectedNodeId = initialGraph.nodes.firstOrNull()?.id
        )
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<EditorEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<EditorEffect> = _effects.asSharedFlow()

    private var cachedExif: ExifSummary? = null
    private var activeProxyBitmap: Bitmap? = null
    private var autoSaveJob: Job? = null

    init {
        observeHardwareProfile()
        observeDraftStatus()
        loadFullResolutionPreview()
    }

    private fun restoreGraphFromSavedState(): EditGraph? {
        val raw = savedStateHandle.get<String>(KEY_ACTIVE_PXE_JSON) ?: return null
        return (PxeRecipeCodec.decode(raw) as? AppResult.Success)?.data?.graph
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
            _uiState.update {
                it.copy(canvasState = EditorCanvasState.Error("No image URI was provided."))
            }
            return
        }

        viewModelScope.launch {
            val previousBitmap = activeProxyBitmap
            activeProxyBitmap = null
            _uiState.update { it.copy(canvasState = EditorCanvasState.Loading) }
            recycleBitmapSafely(previousBitmap)

            val hw = hardwareProfileInspector.ensureProbed()
            val uri = Uri.parse(photoUriString)

            // Restore persisted Room draft (if no newer SavedStateHandle edit) & snapshots off main thread
            if (savedStateHandle.get<String>(KEY_ACTIVE_PXE_JSON) == null) {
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
                    _uiState.update {
                        it.copy(canvasState = EditorCanvasState.Error(resolvedMeta.message))
                    }
                    return@launch
                }
                AppResult.Loading -> "Image"
            }

            val budget = TilePyramidScheduler.computeBudget(hw)

            when (val sessionResult = pyramidProxyGenerator.prepareStudioSession(uri, budget)) {
                is AppResult.Success -> {
                    val session = sessionResult.data
                    activeProxyBitmap = session.proxyBitmap
                    val currentGraph = historyManager.state().currentGraph
                    _uiState.update {
                        it.copy(
                            hardwareProfile = hw,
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
                is AppResult.Error -> {
                    _uiState.update {
                        it.copy(canvasState = EditorCanvasState.Error(sessionResult.message))
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun onGpuTelemetryUpdated(telemetry: GpuRenderTelemetry) {
        _uiState.update { it.copy(gpuTelemetry = telemetry) }
    }

    fun toggleGraphDock() {
        _uiState.update { state ->
            val nextOpen = !state.showGraphDock
            val selected = state.selectedNodeId ?: state.historyState.currentGraph.nodes.firstOrNull()?.id
            state.copy(showGraphDock = nextOpen, selectedNodeId = selected)
        }
    }

    fun selectNode(nodeId: EditNodeId) {
        _uiState.update { it.copy(selectedNodeId = nodeId) }
    }

    fun updateNodeFloatParam(
        nodeId: EditNodeId,
        paramKey: String,
        value: Float,
        actionLabel: String
    ) {
        val next = historyManager.state().currentGraph.updateParameter(
            nodeId = nodeId,
            key = paramKey,
            value = NodeParamValue.FloatValue(value)
        )
        historyManager.commit(next, actionLabel = actionLabel, coalesceSameAction = true)
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun toggleNodeEnabled(nodeId: EditNodeId) {
        val current = historyManager.state().currentGraph
        val label = current.findNode(nodeId)?.label ?: "Node"
        historyManager.commit(current.toggleNodeEnabled(nodeId), "Toggle $label")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun setNodeOpacity(nodeId: EditNodeId, opacity: Float) {
        val current = historyManager.state().currentGraph
        val label = current.findNode(nodeId)?.label ?: "Node"
        historyManager.commit(
            current.setNodeOpacity(nodeId, opacity),
            actionLabel = "$label Opacity",
            coalesceSameAction = true
        )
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
        val label = current.nodes[idx].label
        historyManager.commit(current.reorderNode(idx, target), "Reorder $label")
        syncHistoryToUiState(scheduleAutoSave = true)
    }

    fun resetNode(nodeId: EditNodeId) {
        historyManager.resetNode(nodeId)
        syncHistoryToUiState(scheduleAutoSave = true)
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

    fun openSnapshotsSheet() {
        _uiState.update { it.copy(showSnapshotsSheet = true) }
    }

    fun dismissSnapshotsSheet() {
        _uiState.update { it.copy(showSnapshotsSheet = false) }
    }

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
        _uiState.update { it.copy(showSnapshotsSheet = false) }
        viewModelScope.launch { _effects.emit(EditorEffect.ShowMessage("Snapshot restored")) }
    }

    fun deleteSnapshot(snapshotId: String) {
        historyManager.deleteSnapshot(snapshotId)
        syncHistoryToUiState(scheduleAutoSave = false)
        viewModelScope.launch {
            projectDraftRepository.deleteSnapshot(snapshotId)
        }
    }

    fun exportPxeRecipe(destinationUri: Uri) {
        val state = historyManager.state()
        viewModelScope.launch {
            when (val res = projectDraftRepository.exportPxeRecipeToUri(destinationUri, state.currentGraph, state.snapshots)) {
                is AppResult.Success -> _effects.emit(
                    EditorEffect.ShowMessage("Exported .pxe recipe (${res.data} bytes)")
                )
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
                    doc.snapshots.forEach { snap ->
                        projectDraftRepository.saveSnapshot(photoUriString, snap)
                    }
                    syncHistoryToUiState(scheduleAutoSave = true)
                    _effects.emit(
                        EditorEffect.ShowMessage("Imported .pxe recipe (${doc.graph.nodes.size} nodes)")
                    )
                }
                is AppResult.Error -> _effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun toggleGridOverlay() {
        _uiState.update { it.copy(showGridOverlay = !it.showGridOverlay) }
    }

    fun toggleTelemetryHud() {
        _uiState.update { it.copy(showTelemetryHud = !it.showTelemetryHud) }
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

        val existing = cachedExif
        if (existing != null) {
            _uiState.update {
                it.copy(exifInspector = ExifInspectorState.Loaded(syntheticPhoto, existing))
            }
            return
        }

        _uiState.update { it.copy(exifInspector = ExifInspectorState.Loading(syntheticPhoto)) }
        viewModelScope.launch {
            val uri = Uri.parse(photoUriString)
            when (val result = mediaRepository.readExifForUri(uri)) {
                is AppResult.Success -> {
                    cachedExif = result.data
                    _uiState.update {
                        it.copy(exifInspector = ExifInspectorState.Loaded(syntheticPhoto, result.data))
                    }
                }
                is AppResult.Error -> {
                    _uiState.update {
                        it.copy(exifInspector = ExifInspectorState.Error(syntheticPhoto, result.message))
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun dismissExifInspector() {
        _uiState.update { it.copy(exifInspector = ExifInspectorState.Hidden) }
    }

    private fun syncHistoryToUiState(scheduleAutoSave: Boolean) {
        val hState = historyManager.state()
        savedStateHandle[KEY_ACTIVE_PXE_JSON] = hState.currentGraph.toCompactJson()
        savedStateHandle[KEY_BEFORE_AFTER] = hState.showBeforeOriginal

        _uiState.update { state ->
            val updatedCanvas = when (val c = state.canvasState) {
                is EditorCanvasState.Ready -> c.copy(graph = hState.currentGraph)
                else -> c
            }
            val validSelected = state.selectedNodeId?.takeIf { id ->
                hState.currentGraph.findNode(id) != null
            } ?: hState.currentGraph.nodes.firstOrNull()?.id

            state.copy(
                canvasState = updatedCanvas,
                historyState = hState,
                selectedNodeId = validSelected
            )
        }

        if (scheduleAutoSave) {
            scheduleDebouncedDraftSave(hState.currentGraph)
        }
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
        val draft = ProjectDraft(
            photoUri = photoUriString,
            displayName = ready.displayName,
            formatName = ready.descriptor.format.name,
            width = ready.descriptor.width,
            height = ready.descriptor.height,
            graphJson = graph.toCompactJson(),
            updatedAtMillis = System.currentTimeMillis()
        )
        projectDraftRepository.saveDraft(draft)
    }

    override fun onCleared() {
        autoSaveJob?.cancel()
        val bitmapToRelease = activeProxyBitmap
        activeProxyBitmap = null
        _uiState.update { it.copy(canvasState = EditorCanvasState.Loading) }
        recycleBitmapSafely(bitmapToRelease)
        super.onCleared()
    }

    private fun recycleBitmapSafely(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) {
            runCatching { bitmap.recycle() }
        }
    }

    companion object {
        private const val KEY_ACTIVE_PXE_JSON = "editor_active_pxe_json"
        private const val KEY_BEFORE_AFTER = "editor_before_after_original"
        private const val AUTO_SAVE_DEBOUNCE_MS = 600L

        fun provideFactory(
            pyramidProxyGenerator: PyramidProxyGenerator,
            mediaRepository: MediaRepository,
            projectDraftRepository: ProjectDraftRepository,
            hardwareProfileInspector: HardwareProfileInspector,
            memoryPressureEvents: SharedFlow<Int>
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                return EditorViewModel(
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
}
