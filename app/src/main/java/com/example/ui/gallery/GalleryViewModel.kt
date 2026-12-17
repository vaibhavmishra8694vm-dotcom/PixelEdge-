package com.example.ui.gallery

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.core.common.AppConstants
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.common.MonotonicGeneration
import com.example.core.graph.EditGraph
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.BatchExportRecipeMode
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.ml.HardwareProfileInspector
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.GalleryQueryEngine
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.MediaPermissionState
import com.example.domain.model.PhotoAsset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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

class GalleryViewModel(
    private val mediaRepository: MediaRepository,
    private val settingsRepository: SettingsRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val exportHistoryRepository: ExportHistoryRepository,
    private val batchExportEngine: BatchExportEngine,
    private val hardwareProfileInspector: HardwareProfileInspector,
    private val dispatchers: DispatcherProvider,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    private var rawLibrary: List<PhotoAsset> = emptyList()
    private var mediaObserverJob: Job? = null
    private var loadLibraryJob: Job? = null
    private var filterJob: Job? = null
    private var exifJob: Job? = null
    private var batchJob: Job? = null
    private var importPxeJob: Job? = null
    private val filterGen = MonotonicGeneration()
    private val exifGen = MonotonicGeneration()
    private val batchGen = MonotonicGeneration()

    private var batchRecipePxeJson: String? = savedStateHandle[KEY_BATCH_RECIPE_JSON]

    private val _uiState = MutableStateFlow(
        GalleryUiState(
            selectedAlbumId = savedStateHandle[KEY_SELECTED_ALBUM] ?: AppConstants.ALBUM_ALL_ID,
            searchQuery = savedStateHandle[KEY_SEARCH_QUERY] ?: "",
            isSearchActive = savedStateHandle[KEY_SEARCH_ACTIVE] ?: false,
            viewMode = savedStateHandle.get<String>(KEY_VIEW_MODE)
                ?.let { runCatching { GalleryViewMode.valueOf(it) }.getOrNull() }
                ?: GalleryViewMode.GRID,
            savedScrollIndex = savedStateHandle[KEY_SCROLL_INDEX] ?: 0,
            savedScrollOffset = savedStateHandle[KEY_SCROLL_OFFSET] ?: 0,
            isSelectionMode = savedStateHandle[KEY_SELECTION_MODE] ?: false,
            selectedPhotoUris = savedStateHandle.get<ArrayList<String>>(KEY_SELECTED_URIS)?.toSet()
                ?: emptySet(),
            isBatchSheetVisible = savedStateHandle[KEY_BATCH_SHEET_VISIBLE] ?: false,
            isHistorySheetVisible = savedStateHandle[KEY_HISTORY_SHEET_VISIBLE] ?: false,
            historyFilter = savedStateHandle.get<String>(KEY_HISTORY_FILTER)
                ?.let { raw -> runCatching { ExportHistoryFilter.valueOf(raw) }.getOrNull() }
                ?: ExportHistoryFilter.ALL,
            batchRecipeMode = BatchExportRecipeMode.fromStoredName(savedStateHandle[KEY_BATCH_RECIPE_MODE]),
            batchRecipeLabel = savedStateHandle[KEY_BATCH_RECIPE_LABEL]
        )
    )
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<GalleryEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<GalleryEffect> = _effects.asSharedFlow()

    var hasRequestedPermission: Boolean
        get() = savedStateHandle[KEY_HAS_REQUESTED_PERM] ?: false
        set(value) {
            savedStateHandle[KEY_HAS_REQUESTED_PERM] = value
        }

    init {
        observeSettings()
        observeExportPreferences()
        observeHardwareProfile()
        observeExportHistory()
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsRepository.settings.collectLatest { settings ->
                _uiState.update { current ->
                    current.copy(
                        sortOrder = settings.defaultSortOrder,
                        gridColumns = settings.gridColumns
                    )
                }
                recomputeDisplayedPhotos()
            }
        }
    }

    private fun observeExportPreferences() {
        viewModelScope.launch {
            settingsRepository.exportPreferences.collectLatest { prefs ->
                _uiState.update { current ->
                    if (current.batchExportState.isRunning) {
                        current
                    } else {
                        current.copy(
                            activePreset = ExportPresetProfile.fromStoredId(prefs.presetId)
                                ?: ExportPresetProfile.matchBuiltIn(prefs.options),
                            exportOptions = prefs.options
                        )
                    }
                }
            }
        }
    }

    private fun observeHardwareProfile() {
        viewModelScope.launch {
            hardwareProfileInspector.profile.collectLatest { profile ->
                val supports16 = profile?.gpu?.supports16BitPipeline ?: true
                _uiState.update { it.copy(hardwareSupports16Bit = supports16) }
            }
        }
    }

    private fun observeExportHistory() {
        viewModelScope.launch {
            exportHistoryRepository.observeRecentHistory(limit = 80).collectLatest { history ->
                _uiState.update { it.copy(exportHistory = history) }
            }
        }
    }

    fun onPermissionStateEvaluated(newState: MediaPermissionState) {
        val previous = _uiState.value.permissionState
        _uiState.update { it.copy(permissionState = newState) }

        val hasAccess = newState == MediaPermissionState.GRANTED_FULL ||
            newState == MediaPermissionState.GRANTED_PARTIAL

        if (hasAccess) {
            startObservingMediaStore()
            if (previous != newState || rawLibrary.isEmpty()) {
                refreshLibrary()
            }
        } else {
            stopObservingMediaStore()
            rawLibrary = emptyList()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    albums = emptyList(),
                    displayedPhotos = emptyList(),
                    totalLibraryCount = 0,
                    errorMessage = null
                )
            }
        }
    }

    fun refreshLibrary() {
        val perm = _uiState.value.permissionState
        if (perm != MediaPermissionState.GRANTED_FULL && perm != MediaPermissionState.GRANTED_PARTIAL) {
            return
        }

        loadLibraryJob?.cancel()
        loadLibraryJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = rawLibrary.isEmpty(), errorMessage = null, storageUnavailable = false) }
            when (val result = mediaRepository.loadAllPhotos()) {
                is AppResult.Success -> {
                    rawLibrary = result.data
                    recomputeDisplayedPhotos(loading = false)
                }
                is AppResult.Error -> {
                    if (result.reason == ErrorReason.PERMISSION_DENIED) {
                        rawLibrary = emptyList()
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                permissionState = MediaPermissionState.DENIED,
                                albums = emptyList(),
                                displayedPhotos = emptyList(),
                                totalLibraryCount = 0
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                storageUnavailable = result.reason == ErrorReason.STORAGE_UNAVAILABLE,
                                errorMessage = result.message
                            )
                        }
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun selectAlbum(albumId: String) {
        savedStateHandle[KEY_SELECTED_ALBUM] = albumId
        savedStateHandle[KEY_SCROLL_INDEX] = 0
        savedStateHandle[KEY_SCROLL_OFFSET] = 0
        _uiState.update {
            it.copy(
                selectedAlbumId = albumId,
                savedScrollIndex = 0,
                savedScrollOffset = 0
            )
        }
        recomputeDisplayedPhotos()
    }

    fun updateSearchQuery(query: String) {
        savedStateHandle[KEY_SEARCH_QUERY] = query
        _uiState.update { it.copy(searchQuery = query) }
        recomputeDisplayedPhotos()
    }

    fun setSearchActive(active: Boolean) {
        savedStateHandle[KEY_SEARCH_ACTIVE] = active
        if (!active) {
            savedStateHandle[KEY_SEARCH_QUERY] = ""
            _uiState.update { it.copy(isSearchActive = false, searchQuery = "") }
            recomputeDisplayedPhotos()
        } else {
            _uiState.update { it.copy(isSearchActive = true) }
        }
    }

    fun toggleViewMode() {
        val next = if (_uiState.value.viewMode == GalleryViewMode.GRID) {
            GalleryViewMode.LIST
        } else {
            GalleryViewMode.GRID
        }
        savedStateHandle[KEY_VIEW_MODE] = next.name
        _uiState.update { it.copy(viewMode = next) }
    }

    fun updateSortOrder(order: GallerySortOrder) {
        viewModelScope.launch {
            settingsRepository.updateSortOrder(order)
        }
    }

    fun saveScrollPosition(firstVisibleIndex: Int, firstVisibleOffset: Int) {
        savedStateHandle[KEY_SCROLL_INDEX] = firstVisibleIndex
        savedStateHandle[KEY_SCROLL_OFFSET] = firstVisibleOffset
    }

    fun inspectPhotoExif(photo: PhotoAsset) {
        val token = exifGen.advance()
        exifJob?.cancel()
        _uiState.update { it.copy(exifInspector = ExifInspectorState.Loading(photo)) }
        exifJob = viewModelScope.launch {
            val result = withContext(dispatchers.io) {
                mediaRepository.readExif(photo)
            }
            if (!exifGen.isCurrent(token)) return@launch
            when (result) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(exifInspector = ExifInspectorState.Loaded(photo, result.data))
                    }
                }
                is AppResult.Error -> {
                    _uiState.update {
                        it.copy(exifInspector = ExifInspectorState.Error(photo, result.message))
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun dismissExifInspector() {
        exifGen.advance()
        exifJob?.cancel()
        _uiState.update { it.copy(exifInspector = ExifInspectorState.Hidden) }
    }

    fun onPhotoClicked(photo: PhotoAsset) {
        if (_uiState.value.isSelectionMode) {
            togglePhotoSelection(photo)
        } else {
            _effects.tryEmit(GalleryEffect.OpenEditor(photo.uriString))
        }
    }

    fun onPhotoLongClicked(photo: PhotoAsset) {
        if (_uiState.value.isSelectionMode) {
            inspectPhotoExif(photo)
        } else {
            togglePhotoSelection(photo, enterSelectionMode = true)
        }
    }

    fun toggleSelectionMode() {
        val next = !_uiState.value.isSelectionMode
        if (!next) {
            exitSelectionMode()
        } else {
            savedStateHandle[KEY_SELECTION_MODE] = true
            _uiState.update { it.copy(isSelectionMode = true) }
        }
    }

    fun exitSelectionMode() {
        if (_uiState.value.batchExportState.isRunning) return
        savedStateHandle[KEY_SELECTION_MODE] = false
        savedStateHandle[KEY_SELECTED_URIS] = ArrayList<String>()
        savedStateHandle[KEY_BATCH_SHEET_VISIBLE] = false
        _uiState.update {
            it.copy(
                isSelectionMode = false,
                selectedPhotoUris = emptySet(),
                isBatchSheetVisible = false
            )
        }
    }

    fun togglePhotoSelection(photo: PhotoAsset, enterSelectionMode: Boolean = false) {
        if (_uiState.value.batchExportState.isRunning) return
        val next = _uiState.value.selectedPhotoUris.toMutableSet().apply {
            if (contains(photo.uriString)) remove(photo.uriString) else add(photo.uriString)
        }.toSet()
        val keepMode = if (enterSelectionMode) true else _uiState.value.isSelectionMode
        savedStateHandle[KEY_SELECTION_MODE] = keepMode
        savedStateHandle[KEY_SELECTED_URIS] = ArrayList(next)
        _uiState.update {
            it.copy(
                isSelectionMode = keepMode,
                selectedPhotoUris = next
            )
        }
    }

    fun selectAllDisplayed() {
        if (_uiState.value.batchExportState.isRunning) return
        val all = _uiState.value.displayedPhotos.map { it.uriString }.toSet()
        savedStateHandle[KEY_SELECTION_MODE] = true
        savedStateHandle[KEY_SELECTED_URIS] = ArrayList(all)
        _uiState.update { it.copy(isSelectionMode = true, selectedPhotoUris = all) }
    }

    fun clearSelection() {
        if (_uiState.value.batchExportState.isRunning) return
        savedStateHandle[KEY_SELECTED_URIS] = ArrayList<String>()
        _uiState.update { it.copy(selectedPhotoUris = emptySet()) }
    }

    fun openBatchExportSheet() {
        if (_uiState.value.selectedPhotoUris.isEmpty()) {
            _effects.tryEmit(GalleryEffect.ShowMessage("Select 1 or more photos first"))
            return
        }
        savedStateHandle[KEY_BATCH_SHEET_VISIBLE] = true
        _uiState.update { state ->
            val nextBatchState = if (state.batchExportState.isRunning) {
                state.batchExportState
            } else {
                BatchExportProgressState()
            }
            state.copy(isBatchSheetVisible = true, batchExportState = nextBatchState)
        }
    }

    fun dismissBatchExportSheet() {
        if (_uiState.value.batchExportState.isRunning) return
        savedStateHandle[KEY_BATCH_SHEET_VISIBLE] = false
        _uiState.update { it.copy(isBatchSheetVisible = false) }
    }

    fun setBatchRecipeMode(mode: BatchExportRecipeMode) {
        if (_uiState.value.batchExportState.isRunning) return
        val resolvedMode = if (mode == BatchExportRecipeMode.APPLY_SHARED_GRAPH && batchRecipePxeJson.isNullOrBlank()) {
            _effects.tryEmit(GalleryEffect.ShowMessage("Import a .pxe recipe file first"))
            BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT
        } else {
            mode
        }
        savedStateHandle[KEY_BATCH_RECIPE_MODE] = resolvedMode.name
        _uiState.update { it.copy(batchRecipeMode = resolvedMode) }
    }

    fun importPxeRecipeForBatch(uri: Uri?) {
        if (uri == null || _uiState.value.batchExportState.isRunning) return
        importPxeJob?.cancel()
        importPxeJob = viewModelScope.launch {
            when (val res = projectDraftRepository.importPxeRecipeFromUri(uri)) {
                is AppResult.Success -> {
                    val encoded = PxeRecipeCodec.encode(res.data.graph, res.data.snapshots, pretty = false)
                    val label = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "Recipe.pxe" } ?: "Recipe.pxe"
                    batchRecipePxeJson = encoded
                    savedStateHandle[KEY_BATCH_RECIPE_JSON] = encoded
                    savedStateHandle[KEY_BATCH_RECIPE_LABEL] = label
                    savedStateHandle[KEY_BATCH_RECIPE_MODE] = BatchExportRecipeMode.APPLY_SHARED_GRAPH.name
                    _uiState.update {
                        it.copy(
                            batchRecipeMode = BatchExportRecipeMode.APPLY_SHARED_GRAPH,
                            batchRecipeLabel = label
                        )
                    }
                    _effects.emit(GalleryEffect.ShowMessage("Loaded $label (${res.data.graph.nodes.size} nodes) for batch export"))
                }
                is AppResult.Error -> _effects.emit(GalleryEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun clearBatchRecipeOverride() {
        if (_uiState.value.batchExportState.isRunning) return
        batchRecipePxeJson = null
        savedStateHandle[KEY_BATCH_RECIPE_JSON] = null
        savedStateHandle[KEY_BATCH_RECIPE_LABEL] = null
        savedStateHandle[KEY_BATCH_RECIPE_MODE] = BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT.name
        _uiState.update {
            it.copy(
                batchRecipeMode = BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT,
                batchRecipeLabel = null
            )
        }
    }

    fun selectExportPreset(preset: ExportPresetProfile) {
        if (_uiState.value.batchExportState.isRunning) return
        val nextOpts = preset.toExportOptions().copy(namingConfig = _uiState.value.exportOptions.namingConfig)
        _uiState.update { it.copy(activePreset = preset, exportOptions = nextOpts) }
        viewModelScope.launch {
            settingsRepository.saveExportPreferences(preset.id, nextOpts)
        }
    }

    fun updateExportOptions(transform: (ExportOptions) -> ExportOptions) {
        if (_uiState.value.batchExportState.isRunning) return
        val next = _uiState.value.exportOptions.withManualMutation(transform)
        val matched = ExportPresetProfile.matchBuiltIn(next)
        _uiState.update { it.copy(activePreset = matched, exportOptions = next) }
        viewModelScope.launch {
            settingsRepository.saveExportPreferences(matched?.id, next)
        }
    }

    fun startBatchExport() {
        val state = _uiState.value
        if (state.batchExportState.isRunning) return
        val selectedUris = state.selectedPhotoUris
        if (selectedUris.isEmpty()) {
            _effects.tryEmit(GalleryEffect.ShowMessage("Select photos to batch export"))
            return
        }

        val photoMap = (rawLibrary + state.displayedPhotos).associateBy { it.uriString }
        val recipeOverride = if (state.batchRecipeMode == BatchExportRecipeMode.APPLY_SHARED_GRAPH) {
            batchRecipePxeJson
        } else {
            null
        }
        val queuedItems = selectedUris.mapIndexed { idx, uriStr ->
            val asset = photoMap[uriStr]
            BatchExportItemInput(
                itemId = "gal_batch_$idx",
                sourceUriString = uriStr,
                displayName = asset?.displayName ?: "Photo_${idx + 1}.jpg",
                overrideRecipePxeJson = recipeOverride
            )
        }

        val options = state.exportOptions.sanitized()
        val token = batchGen.advance()
        val batchId = "gal_${System.currentTimeMillis() % 1_000_000}_$token"
        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            try {
                val hw = hardwareProfileInspector.ensureProbed()
                if (!batchGen.isCurrent(token)) return@launch

                val summary = batchExportEngine.runBatch(
                    items = queuedItems,
                    options = options,
                    hardwareProfile = hw,
                    batchId = batchId,
                    defaultGraphProvider = { input ->
                        val draft = projectDraftRepository.getDraftByUri(input.sourceUriString)
                        val decoded = draft?.graphJson?.let { raw ->
                            (PxeRecipeCodec.decode(raw) as? AppResult.Success)?.data?.graph
                        }
                        decoded ?: EditGraph.defaultStudioGraph(input.sourceUriString)
                    },
                    onProgress = { progress ->
                        if (batchGen.isCurrent(token)) {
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
                if (batchGen.isCurrent(token)) {
                    _effects.emit(
                        GalleryEffect.ShowMessage(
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
        batchJob?.cancel()
        batchJob = null
        _effects.tryEmit(GalleryEffect.ShowMessage("Batch export cancelled"))
    }

    fun openExportHistorySheet() {
        savedStateHandle[KEY_HISTORY_SHEET_VISIBLE] = true
        _uiState.update { it.copy(isHistorySheetVisible = true) }
    }

    fun dismissExportHistorySheet() {
        savedStateHandle[KEY_HISTORY_SHEET_VISIBLE] = false
        _uiState.update { it.copy(isHistorySheetVisible = false) }
    }

    fun selectHistoryFilter(filter: ExportHistoryFilter) {
        savedStateHandle[KEY_HISTORY_FILTER] = filter.name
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

    fun resolvedQueuedBatchItems(): List<BatchExportItemInput> {
        val state = _uiState.value
        val photoMap = (rawLibrary + state.displayedPhotos).associateBy { it.uriString }
        return state.selectedPhotoUris.mapIndexed { idx, uriStr ->
            val asset = photoMap[uriStr]
            BatchExportItemInput(
                itemId = "gal_batch_$idx",
                sourceUriString = uriStr,
                displayName = asset?.displayName ?: "Photo_${idx + 1}.jpg",
                overrideRecipePxeJson = if (state.batchRecipeMode == BatchExportRecipeMode.APPLY_SHARED_GRAPH) {
                    batchRecipePxeJson
                } else {
                    null
                }
            )
        }
    }

    fun onSafDocumentPicked(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            mediaRepository.persistSafPermission(uri)
            when (val resolved = mediaRepository.resolveExternalUri(uri)) {
                is AppResult.Success -> _effects.emit(GalleryEffect.OpenEditor(resolved.data.uriString))
                is AppResult.Error -> _effects.emit(GalleryEffect.ShowMessage(resolved.message))
                AppResult.Loading -> Unit
            }
        }
    }

    private fun recomputeDisplayedPhotos(loading: Boolean = _uiState.value.isLoading) {
        val token = filterGen.advance()
        filterJob?.cancel()
        val currentState = _uiState.value
        val snapshot = rawLibrary
        filterJob = viewModelScope.launch {
            val computed = withContext(dispatchers.default) {
                val albums = GalleryQueryEngine.buildAlbumFolders(snapshot)
                val validAlbumId = if (albums.any { it.id == currentState.selectedAlbumId }) {
                    currentState.selectedAlbumId
                } else {
                    AppConstants.ALBUM_ALL_ID
                }
                val filtered = GalleryQueryEngine.filterAndSort(
                    photos = snapshot,
                    selectedAlbumId = validAlbumId,
                    searchQuery = currentState.searchQuery,
                    sortOrder = currentState.sortOrder,
                    cameraModelCache = mediaRepository.getCachedCameraModels()
                )
                Triple(albums, validAlbumId, filtered)
            }
            if (!filterGen.isCurrent(token)) return@launch

            _uiState.update {
                it.copy(
                    isLoading = loading,
                    albums = computed.first,
                    selectedAlbumId = computed.second,
                    displayedPhotos = computed.third,
                    totalLibraryCount = snapshot.size
                )
            }
        }
    }

    private fun startObservingMediaStore() {
        if (mediaObserverJob?.isActive == true) return
        mediaObserverJob = viewModelScope.launch {
            mediaRepository.observeLibraryChanges().collect {
                refreshLibrary()
            }
        }
    }

    private fun stopObservingMediaStore() {
        mediaObserverJob?.cancel()
        mediaObserverJob = null
    }

    override fun onCleared() {
        filterGen.advance()
        exifGen.advance()
        batchGen.advance()
        stopObservingMediaStore()
        loadLibraryJob?.cancel()
        filterJob?.cancel()
        exifJob?.cancel()
        batchJob?.cancel()
        importPxeJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val KEY_SELECTED_ALBUM = "gallery_selected_album"
        private const val KEY_SEARCH_QUERY = "gallery_search_query"
        private const val KEY_SEARCH_ACTIVE = "gallery_search_active"
        private const val KEY_VIEW_MODE = "gallery_view_mode"
        private const val KEY_SCROLL_INDEX = "gallery_scroll_index"
        private const val KEY_SCROLL_OFFSET = "gallery_scroll_offset"
        private const val KEY_HAS_REQUESTED_PERM = "gallery_has_requested_permission"
        private const val KEY_SELECTION_MODE = "gallery_selection_mode"
        private const val KEY_SELECTED_URIS = "gallery_selected_uris"
        private const val KEY_BATCH_SHEET_VISIBLE = "gallery_batch_sheet_visible"
        private const val KEY_HISTORY_SHEET_VISIBLE = "gallery_history_sheet_visible"
        private const val KEY_HISTORY_FILTER = "gallery_history_filter"
        private const val KEY_BATCH_RECIPE_MODE = "gallery_batch_recipe_mode"
        private const val KEY_BATCH_RECIPE_LABEL = "gallery_batch_recipe_label"
        private const val KEY_BATCH_RECIPE_JSON = "gallery_batch_recipe_json"

        fun provideFactory(
            mediaRepository: MediaRepository,
            settingsRepository: SettingsRepository,
            projectDraftRepository: ProjectDraftRepository,
            exportHistoryRepository: ExportHistoryRepository,
            batchExportEngine: BatchExportEngine,
            hardwareProfileInspector: HardwareProfileInspector,
            dispatchers: DispatcherProvider
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                return GalleryViewModel(
                    mediaRepository = mediaRepository,
                    settingsRepository = settingsRepository,
                    projectDraftRepository = projectDraftRepository,
                    exportHistoryRepository = exportHistoryRepository,
                    batchExportEngine = batchExportEngine,
                    hardwareProfileInspector = hardwareProfileInspector,
                    dispatchers = dispatchers,
                    savedStateHandle = extras.createSavedStateHandle()
                ) as T
            }
        }
    }
}
