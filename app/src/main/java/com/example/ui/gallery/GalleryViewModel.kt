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
import com.example.core.graph.BulkConflictPolicy
import com.example.core.graph.BulkEditApplyRunner
import com.example.core.graph.EditClipboardCodec
import com.example.core.graph.EditClipboardPayload
import com.example.core.graph.EditGraph
import com.example.core.graph.EditPasteMode
import com.example.core.graph.EditPasteResult
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportRecipeMode
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.StudioLookPreset
import com.example.core.ml.HardwareProfileInspector
import com.example.data.repository.CustomPresetRepository
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.GalleryQueryEngine
import com.example.data.repository.LibraryOrganizationRepository
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.ui.editor.BulkApplyProgressState
import com.example.domain.model.AdvancedGalleryFilters
import com.example.domain.model.GalleryLibraryFilter
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.MediaPermissionState
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PhotoColorLabel
import com.example.domain.model.PhotoFlag
import com.example.domain.model.PhotoLibraryLinkInfo
import com.example.domain.model.PhotoMetadata
import com.example.domain.model.ProjectDraft
import com.example.domain.model.UserAlbum
import com.example.domain.model.UserAlbumSummary
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GalleryViewModel(
    private val mediaRepository: MediaRepository,
    private val settingsRepository: SettingsRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val exportHistoryRepository: ExportHistoryRepository,
    batchExportEngine: BatchExportEngine,
    hardwareProfileInspector: HardwareProfileInspector,
    private val dispatchers: DispatcherProvider,
    private val savedStateHandle: SavedStateHandle,
    private val libraryOrganizationRepository: LibraryOrganizationRepository? = null,
    private val customPresetRepository: CustomPresetRepository? = null
) : ViewModel() {

    private var rawLibrary: List<PhotoAsset> = emptyList()
    private var cachedPhotosRef: List<PhotoAsset>? = null
    private var cachedAlbums: List<com.example.domain.model.AlbumFolder> = emptyList()
    private var cachedDeviceLibraryUris: Set<String> = emptySet()

    private var latestDrafts: List<ProjectDraft> = emptyList()
    private var latestSnapshotCounts: Map<String, Int> = emptyMap()
    private var latestFavoriteUris: Set<String> = emptySet()
    private var latestMetadataByUri: Map<String, PhotoMetadata> = emptyMap()
    private var latestUserAlbums: List<UserAlbum> = emptyList()
    private var latestAlbumPhotoUrisById: Map<String, Set<String>> = emptyMap()
    private var cachedDraftsRef: List<ProjectDraft>? = null
    private var cachedSnapshotCountsRef: Map<String, Int>? = null
    private var cachedFavoritesRef: Set<String>? = null
    private var cachedLinksByUri: Map<String, PhotoLibraryLinkInfo> = emptyMap()
    private var cachedProjectLinkedUris: Set<String> = emptySet()

    private var mediaObserverJob: Job? = null
    private var loadLibraryJob: Job? = null
    private var filterJob: Job? = null
    private var searchDebounceJob: Job? = null
    private var exifJob: Job? = null
    private var bulkApplyJob: Job? = null
    private var hasCompletedInitialLoad: Boolean = false
    private val loadLibraryGen = MonotonicGeneration()
    private val filterGen = MonotonicGeneration()
    private val exifGen = MonotonicGeneration()

    private val _uiState = MutableStateFlow(
        GalleryUiState(
            selectedAlbumId = savedStateHandle[KEY_SELECTED_ALBUM] ?: AppConstants.ALBUM_ALL_ID,
            libraryFilter = GalleryLibraryFilter.fromKey(savedStateHandle[KEY_LIBRARY_FILTER]),
            isProjectsSheetVisible = savedStateHandle[KEY_PROJECTS_SHEET_VISIBLE] ?: false,
            projectSearchQuery = savedStateHandle[KEY_PROJECTS_SEARCH] ?: "",
            projectOnlyFavorites = savedStateHandle[KEY_PROJECTS_ONLY_FAVORITES] ?: false,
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
            isBatchSheetVisible = savedStateHandle[GalleryProjectAndBatchController.KEY_BATCH_SHEET_VISIBLE] ?: false,
            isHistorySheetVisible = savedStateHandle[GalleryProjectAndBatchController.KEY_HISTORY_SHEET_VISIBLE] ?: false,
            historyFilter = savedStateHandle.get<String>(GalleryProjectAndBatchController.KEY_HISTORY_FILTER)
                ?.let { raw -> runCatching { ExportHistoryFilter.valueOf(raw) }.getOrNull() }
                ?: ExportHistoryFilter.ALL,
            batchRecipeMode = BatchExportRecipeMode.fromStoredName(
                savedStateHandle[GalleryProjectAndBatchController.KEY_BATCH_RECIPE_MODE]
            ),
            batchRecipeLabel = savedStateHandle[GalleryProjectAndBatchController.KEY_BATCH_RECIPE_LABEL]
        )
    )
    val uiState: StateFlow<GalleryUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<GalleryEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<GalleryEffect> = _effects.asSharedFlow()

    private val projectAndBatchController = GalleryProjectAndBatchController(
        scope = viewModelScope,
        savedStateHandle = savedStateHandle,
        mediaRepository = mediaRepository,
        settingsRepository = settingsRepository,
        projectDraftRepository = projectDraftRepository,
        exportHistoryRepository = exportHistoryRepository,
        batchExportEngine = batchExportEngine,
        hardwareProfileInspector = hardwareProfileInspector,
        dispatchers = dispatchers,
        uiState = _uiState,
        effects = _effects
    )

    var hasRequestedPermission: Boolean
        get() = savedStateHandle[KEY_HAS_REQUESTED_PERM] ?: false
        set(value) {
            savedStateHandle[KEY_HAS_REQUESTED_PERM] = value
        }

    init {
        observeSettings()
        observeExportPreferences()
        observeHardwareProfile(hardwareProfileInspector)
        observeExportHistory()
        observeLibraryMetadataIndex()
        observeLibraryOrganization()
        observeEditClipboardAndPresets()
        if (_uiState.value.isProjectsSheetVisible) {
            refreshStorageDiagnostics()
            verifyAndRepairProjects(silent = true)
        }
    }

    private fun observeEditClipboardAndPresets() {
        viewModelScope.launch {
            settingsRepository.editClipboardJson.collectLatest { raw ->
                val decoded = EditClipboardCodec.decodePayload(raw)
                _uiState.update { it.copy(editClipboard = decoded) }
            }
        }
        val presetRepo = customPresetRepository ?: return
        viewModelScope.launch {
            presetRepo.observeCustomPresets().collectLatest { presets ->
                _uiState.update { it.copy(customPresets = presets) }
            }
        }
    }

    private fun observeLibraryOrganization() {
        val repo = libraryOrganizationRepository ?: return
        viewModelScope.launch {
            combine(
                repo.observeMetadataByUri(),
                repo.observeAlbums(),
                repo.observeAlbumPhotoUrisMap()
            ) { meta, albums, albumLinks ->
                Triple(meta, albums, albumLinks)
            }.collectLatest { (meta, albums, albumLinks) ->
                latestMetadataByUri = meta
                latestUserAlbums = albums
                latestAlbumPhotoUrisById = albumLinks
                recomputeDisplayedPhotos()
            }
        }
    }

    private fun observeLibraryMetadataIndex() {
        viewModelScope.launch {
            combine(
                projectDraftRepository.observeAllDrafts(),
                projectDraftRepository.observeSnapshotCountsByUri(),
                projectDraftRepository.observeFavoriteUris()
            ) { drafts, snapCounts, favorites ->
                Triple(drafts, snapCounts, favorites)
            }.collectLatest { (drafts, snapCounts, favorites) ->
                latestDrafts = drafts
                latestSnapshotCounts = snapCounts
                latestFavoriteUris = favorites
                recomputeDisplayedPhotos()
            }
        }
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsRepository.settings.collectLatest { settings ->
                val current = _uiState.value
                val changed = current.sortOrder != settings.defaultSortOrder ||
                    current.gridColumns != settings.gridColumns ||
                    current.showGridBadges != settings.showGridBadges ||
                    current.hideRejectedPhotos != settings.hideRejectedPhotos
                _uiState.update { state ->
                    state.copy(
                        sortOrder = settings.defaultSortOrder,
                        gridColumns = settings.gridColumns,
                        showGridBadges = settings.showGridBadges,
                        hideRejectedPhotos = settings.hideRejectedPhotos
                    )
                }
                if (changed && rawLibrary.isNotEmpty()) {
                    recomputeDisplayedPhotos()
                }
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

    private fun observeHardwareProfile(hardwareProfileInspector: HardwareProfileInspector) {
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
            hasCompletedInitialLoad = true
            loadLibraryGen.advance()
            loadLibraryJob?.cancel()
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

        val loadToken = loadLibraryGen.advance()
        loadLibraryJob?.cancel()
        loadLibraryJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = rawLibrary.isEmpty() && !hasCompletedInitialLoad,
                    errorMessage = null,
                    storageUnavailable = false
                )
            }
            val result = mediaRepository.loadAllPhotos()
            if (!loadLibraryGen.isCurrent(loadToken)) return@launch
            when (result) {
                is AppResult.Success -> {
                    hasCompletedInitialLoad = true
                    rawLibrary = result.data
                    recomputeDisplayedPhotos(loading = false)
                    val repo = libraryOrganizationRepository
                    if (repo != null &&
                        result.data.isNotEmpty() &&
                        _uiState.value.permissionState == MediaPermissionState.GRANTED_FULL
                    ) {
                        val existingUris = result.data.asSequence().map { it.uriString }.toSet()
                        viewModelScope.launch {
                            repo.cleanupMissingPhotos(existingUris)
                        }
                    }
                }
                is AppResult.Error -> {
                    hasCompletedInitialLoad = true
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

    fun openRawAlbum() {
        savedStateHandle[KEY_SELECTED_ALBUM] = AppConstants.ALBUM_RAW_ID
        savedStateHandle[KEY_LIBRARY_FILTER] = GalleryLibraryFilter.ALL.key
        savedStateHandle[KEY_SEARCH_QUERY] = ""
        savedStateHandle[KEY_SEARCH_ACTIVE] = false
        savedStateHandle[KEY_SCROLL_INDEX] = 0
        savedStateHandle[KEY_SCROLL_OFFSET] = 0
        _uiState.update {
            it.copy(
                selectedAlbumId = AppConstants.ALBUM_RAW_ID,
                libraryFilter = GalleryLibraryFilter.ALL,
                searchQuery = "",
                isSearchActive = false,
                savedScrollIndex = 0,
                savedScrollOffset = 0
            )
        }
        recomputeDisplayedPhotos()
    }

    fun selectLibraryFilter(filter: GalleryLibraryFilter) {
        savedStateHandle[KEY_LIBRARY_FILTER] = filter.key
        savedStateHandle[KEY_SCROLL_INDEX] = 0
        savedStateHandle[KEY_SCROLL_OFFSET] = 0
        _uiState.update {
            it.copy(
                libraryFilter = filter,
                savedScrollIndex = 0,
                savedScrollOffset = 0
            )
        }
        recomputeDisplayedPhotos()
    }

    fun toggleFavorite(photoUri: String) {
        viewModelScope.launch {
            projectDraftRepository.toggleFavorite(photoUri)
        }
    }

    fun toggleStarRating(photoUri: String, star: Int) {
        val repo = libraryOrganizationRepository ?: return
        viewModelScope.launch { repo.toggleStarRating(photoUri, star) }
    }

    fun setStarRating(photoUris: Collection<String>, rating: Int) {
        val repo = libraryOrganizationRepository ?: return
        if (photoUris.isEmpty()) return
        viewModelScope.launch { repo.setStarRating(photoUris, rating) }
    }

    fun applyRatingToSelected(rating: Int) {
        setStarRating(_uiState.value.selectedPhotoUris, rating)
    }

    fun toggleFlag(photoUri: String, flag: PhotoFlag) {
        val repo = libraryOrganizationRepository ?: return
        viewModelScope.launch { repo.toggleFlag(photoUri, flag) }
    }

    fun setFlag(photoUris: Collection<String>, flag: PhotoFlag) {
        val repo = libraryOrganizationRepository ?: return
        if (photoUris.isEmpty()) return
        viewModelScope.launch { repo.setFlag(photoUris, flag) }
    }

    fun applyFlagToSelected(flag: PhotoFlag) {
        setFlag(_uiState.value.selectedPhotoUris, flag)
    }

    fun setColorLabel(photoUris: Collection<String>, color: PhotoColorLabel) {
        val repo = libraryOrganizationRepository ?: return
        if (photoUris.isEmpty()) return
        viewModelScope.launch { repo.setColorLabel(photoUris, color) }
    }

    fun applyColorLabelToSelected(color: PhotoColorLabel) {
        setColorLabel(_uiState.value.selectedPhotoUris, color)
    }

    fun openFiltersSheet() {
        _uiState.update { it.copy(isFiltersSheetVisible = true) }
    }

    fun dismissFiltersSheet() {
        _uiState.update { it.copy(isFiltersSheetVisible = false) }
    }

    fun updateAdvancedFilters(transform: (AdvancedGalleryFilters) -> AdvancedGalleryFilters) {
        savedStateHandle[KEY_SCROLL_INDEX] = 0
        savedStateHandle[KEY_SCROLL_OFFSET] = 0
        _uiState.update {
            it.copy(
                advancedFilters = transform(it.advancedFilters),
                savedScrollIndex = 0,
                savedScrollOffset = 0
            )
        }
        recomputeDisplayedPhotos()
    }

    fun resetAdvancedFilters() {
        savedStateHandle[KEY_SCROLL_INDEX] = 0
        savedStateHandle[KEY_SCROLL_OFFSET] = 0
        _uiState.update {
            it.copy(
                advancedFilters = AdvancedGalleryFilters(),
                savedScrollIndex = 0,
                savedScrollOffset = 0
            )
        }
        recomputeDisplayedPhotos()
    }

    fun openAlbumsSheet() {
        _uiState.update { it.copy(isAlbumsSheetVisible = true) }
    }

    fun dismissAlbumsSheet() {
        _uiState.update { it.copy(isAlbumsSheetVisible = false) }
    }

    fun openAlbumFilter(albumId: String) {
        savedStateHandle[KEY_SCROLL_INDEX] = 0
        savedStateHandle[KEY_SCROLL_OFFSET] = 0
        _uiState.update {
            it.copy(
                isAlbumsSheetVisible = false,
                selectedAlbumId = AppConstants.ALBUM_ALL_ID,
                libraryFilter = GalleryLibraryFilter.ALL,
                advancedFilters = it.advancedFilters.copy(userAlbumId = albumId),
                savedScrollIndex = 0,
                savedScrollOffset = 0
            )
        }
        savedStateHandle[KEY_SELECTED_ALBUM] = AppConstants.ALBUM_ALL_ID
        savedStateHandle[KEY_LIBRARY_FILTER] = GalleryLibraryFilter.ALL.key
        recomputeDisplayedPhotos()
    }

    fun openAddToAlbumSheet(photoUris: Collection<String>) {
        if (photoUris.isEmpty()) return
        _uiState.update {
            it.copy(
                isAddToAlbumSheetVisible = true,
                albumTargetPhotoUris = photoUris.toSet()
            )
        }
    }

    fun dismissAddToAlbumSheet() {
        _uiState.update {
            it.copy(
                isAddToAlbumSheetVisible = false,
                albumTargetPhotoUris = emptySet()
            )
        }
    }

    fun createAlbum(name: String, addPhotoUris: Collection<String> = emptyList()) {
        val repo = libraryOrganizationRepository ?: return
        viewModelScope.launch {
            val created = repo.createAlbum(name) ?: return@launch
            if (addPhotoUris.isNotEmpty()) {
                repo.addPhotosToAlbum(created.albumId, addPhotoUris)
            }
        }
    }

    fun renameAlbum(albumId: String, newName: String) {
        val repo = libraryOrganizationRepository ?: return
        viewModelScope.launch { repo.renameAlbum(albumId, newName) }
    }

    fun deleteAlbum(albumId: String) {
        val repo = libraryOrganizationRepository ?: return
        viewModelScope.launch {
            repo.deleteAlbum(albumId)
            if (_uiState.value.advancedFilters.userAlbumId == albumId) {
                updateAdvancedFilters { it.copy(userAlbumId = null) }
            }
        }
    }

    fun addPhotosToAlbum(albumId: String, photoUris: Collection<String>) {
        val repo = libraryOrganizationRepository ?: return
        if (photoUris.isEmpty()) return
        viewModelScope.launch { repo.addPhotosToAlbum(albumId, photoUris) }
    }

    fun removePhotosFromAlbum(albumId: String, photoUris: Collection<String>) {
        val repo = libraryOrganizationRepository ?: return
        if (photoUris.isEmpty()) return
        viewModelScope.launch { repo.removePhotosFromAlbum(albumId, photoUris) }
    }

    fun openQuickViewer(photoUri: String) {
        _uiState.update { it.copy(viewerPhotoUri = photoUri) }
    }

    fun dismissQuickViewer() {
        _uiState.update { it.copy(viewerPhotoUri = null) }
    }

    fun openProjectsSheet() {
        savedStateHandle[KEY_PROJECTS_SHEET_VISIBLE] = true
        _uiState.update { it.copy(isProjectsSheetVisible = true) }
        refreshStorageDiagnostics()
        verifyAndRepairProjects(silent = true)
    }

    fun dismissProjectsSheet() {
        savedStateHandle[KEY_PROJECTS_SHEET_VISIBLE] = false
        _uiState.update { it.copy(isProjectsSheetVisible = false) }
    }

    fun refreshStorageDiagnostics() = projectAndBatchController.refreshStorageDiagnostics()

    fun cleanTempCacheFromProjectsSheet() = projectAndBatchController.cleanTempCacheFromProjectsSheet()

    fun updateProjectSearchQuery(query: String) {
        savedStateHandle[KEY_PROJECTS_SEARCH] = query
        _uiState.update { it.copy(projectSearchQuery = query) }
        scheduleDebouncedFilter(immediate = query.isBlank())
    }

    fun toggleProjectOnlyFavorites() {
        val next = !_uiState.value.projectOnlyFavorites
        savedStateHandle[KEY_PROJECTS_ONLY_FAVORITES] = next
        _uiState.update { it.copy(projectOnlyFavorites = next) }
        recomputeDisplayedPhotos()
    }

    fun openPxeProject(photoUri: String) {
        _effects.tryEmit(GalleryEffect.OpenEditor(photoUri))
    }

    fun deletePxeProject(photoUri: String) = projectAndBatchController.deletePxeProject(photoUri)

    fun verifyAndRepairProjects(silent: Boolean = false) =
        projectAndBatchController.verifyAndRepairProjects(
            silent = silent,
            rawLibrary = rawLibrary,
            cachedDeviceLibraryUris = cachedDeviceLibraryUris,
            latestDrafts = latestDrafts
        )

    fun startRelinkProject(oldUri: String) = projectAndBatchController.startRelinkProject(oldUri)

    fun relinkProjectToCandidate(oldUri: String, candidate: PhotoAsset) =
        projectAndBatchController.relinkProjectToCandidate(oldUri, candidate) {
            verifyAndRepairProjects(silent = true)
        }

    fun completeRelinkWithPickedUri(newUri: Uri?) =
        projectAndBatchController.completeRelinkWithPickedUri(newUri) {
            verifyAndRepairProjects(silent = true)
        }

    fun updateSearchQuery(query: String) {
        savedStateHandle[KEY_SEARCH_QUERY] = query
        _uiState.update { it.copy(searchQuery = query) }
        scheduleDebouncedFilter(immediate = query.isBlank())
    }

    fun setSearchActive(active: Boolean) {
        savedStateHandle[KEY_SEARCH_ACTIVE] = active
        if (!active) {
            searchDebounceJob?.cancel()
            savedStateHandle[KEY_SEARCH_QUERY] = ""
            _uiState.update { it.copy(isSearchActive = false, searchQuery = "") }
            recomputeDisplayedPhotos()
        } else {
            _uiState.update { it.copy(isSearchActive = true) }
        }
    }

    private fun scheduleDebouncedFilter(immediate: Boolean) {
        searchDebounceJob?.cancel()
        if (immediate) {
            recomputeDisplayedPhotos()
            return
        }
        searchDebounceJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            recomputeDisplayedPhotos()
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
        savedStateHandle[GalleryProjectAndBatchController.KEY_BATCH_SHEET_VISIBLE] = false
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

    fun openBatchExportSheet() = projectAndBatchController.openBatchExportSheet()
    fun dismissBatchExportSheet() = projectAndBatchController.dismissBatchExportSheet()
    fun setBatchRecipeMode(mode: BatchExportRecipeMode) = projectAndBatchController.setBatchRecipeMode(mode)
    fun importPxeRecipeForBatch(uri: Uri?) = projectAndBatchController.importPxeRecipeForBatch(uri)
    fun clearBatchRecipeOverride() = projectAndBatchController.clearBatchRecipeOverride()
    fun selectExportPreset(preset: ExportPresetProfile) = projectAndBatchController.selectExportPreset(preset)
    fun updateExportOptions(transform: (ExportOptions) -> ExportOptions) =
        projectAndBatchController.updateExportOptions(transform)
    fun startBatchExport() = projectAndBatchController.startBatchExport(rawLibrary)
    fun cancelBatchExport() = projectAndBatchController.cancelBatchExport()
    fun openExportHistorySheet() = projectAndBatchController.openExportHistorySheet()
    fun dismissExportHistorySheet() = projectAndBatchController.dismissExportHistorySheet()
    fun selectHistoryFilter(filter: ExportHistoryFilter) = projectAndBatchController.selectHistoryFilter(filter)
    fun deleteExportHistoryEntry(id: Long) = projectAndBatchController.deleteExportHistoryEntry(id)
    fun clearExportHistory() = projectAndBatchController.clearExportHistory()
    fun resolvedQueuedBatchItems(): List<BatchExportItemInput> =
        projectAndBatchController.resolvedQueuedBatchItems(rawLibrary)

    // --- Bulk Apply Edits (Clipboard or Saved Preset) ---

    fun openBulkApplyDialog() {
        if (_uiState.value.selectedPhotoUris.isEmpty()) return
        _uiState.update { it.copy(isBulkApplyDialogVisible = true) }
    }

    fun dismissBulkApplyDialog() {
        _uiState.update { it.copy(isBulkApplyDialogVisible = false) }
    }

    fun startBulkApplyClipboard(policy: BulkConflictPolicy) {
        val clipboard = _uiState.value.editClipboard ?: return
        startBulkApply(policy, BulkEditApplyRunner.clipboardApplier(clipboard))
    }

    fun startBulkApplyPreset(preset: StudioLookPreset, policy: BulkConflictPolicy) {
        startBulkApply(policy, BulkEditApplyRunner.presetApplier(preset))
    }

    private fun startBulkApply(
        policy: BulkConflictPolicy,
        applier: (EditGraph, EditPasteMode) -> EditPasteResult
    ) {
        if (_uiState.value.bulkApplyProgress.isRunning) return
        val selectedUris = _uiState.value.selectedPhotoUris
        val targets = rawLibrary.filter { it.uriString in selectedUris }
        if (targets.isEmpty()) return
        _uiState.update {
            it.copy(
                isBulkApplyDialogVisible = false,
                bulkApplyProgress = BulkApplyProgressState(
                    isRunning = true,
                    totalCount = targets.size
                )
            )
        }
        bulkApplyJob?.cancel()
        bulkApplyJob = viewModelScope.launch {
            val summary = withContext(dispatchers.io) {
                BulkEditApplyRunner.applyToPhotos(
                    targets = targets,
                    policy = policy,
                    loadExistingDraft = { uri -> projectDraftRepository.getDraftByUri(uri) },
                    saveDraft = { draft -> projectDraftRepository.saveDraft(draft) },
                    applyToGraph = applier,
                    onProgress = { completed, total, applied, skipped, failed ->
                        _uiState.update { state ->
                            state.copy(
                                bulkApplyProgress = BulkApplyProgressState(
                                    isRunning = true,
                                    completedCount = completed,
                                    totalCount = total,
                                    appliedCount = applied,
                                    skippedCount = skipped,
                                    failedCount = failed
                                )
                            )
                        }
                    }
                )
            }
            _uiState.update { state ->
                state.copy(
                    bulkApplyProgress = BulkApplyProgressState(
                        isRunning = false,
                        completedCount = summary.appliedCount + summary.skippedCount + summary.failedCount,
                        totalCount = summary.totalCount,
                        appliedCount = summary.appliedCount,
                        skippedCount = summary.skippedCount,
                        failedCount = summary.failedCount,
                        wasCancelled = summary.wasCancelled,
                        isFinished = true
                    )
                )
            }
        }
    }

    fun cancelBulkApply() {
        bulkApplyJob?.cancel()
    }

    fun dismissBulkApplyProgress() {
        _uiState.update { it.copy(bulkApplyProgress = BulkApplyProgressState()) }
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

    private fun recomputeDisplayedPhotos(loading: Boolean? = null) {
        val token = filterGen.advance()
        filterJob?.cancel()
        val currentState = _uiState.value
        val snapshot = rawLibrary
        val draftsSnapshot = latestDrafts
        val snapCountsSnapshot = latestSnapshotCounts
        val favoritesSnapshot = latestFavoriteUris
        val metadataSnapshot = latestMetadataByUri
        val userAlbumsSnapshot = latestUserAlbums
        val albumLinksSnapshot = latestAlbumPhotoUrisById
        val advancedFiltersSnapshot = currentState.advancedFilters
        val hideRejectedSnapshot = currentState.hideRejectedPhotos
        filterJob = viewModelScope.launch {
            val computed = withContext(dispatchers.default) {
                if (draftsSnapshot != cachedDraftsRef ||
                    snapCountsSnapshot != cachedSnapshotCountsRef ||
                    favoritesSnapshot != cachedFavoritesRef
                ) {
                    val builtLinks = GalleryQueryEngine.buildLibraryLinksByUri(
                        drafts = draftsSnapshot,
                        snapshotCountsByUri = snapCountsSnapshot,
                        favoriteUris = favoritesSnapshot
                    )
                    cachedLinksByUri = builtLinks
                    cachedProjectLinkedUris = builtLinks.values
                        .asSequence()
                        .filter { it.hasProjectLink }
                        .map { it.photoUri }
                        .toSet()
                    cachedDraftsRef = draftsSnapshot
                    cachedSnapshotCountsRef = snapCountsSnapshot
                    cachedFavoritesRef = favoritesSnapshot
                }
                if (snapshot !== cachedPhotosRef) {
                    cachedDeviceLibraryUris = snapshot.asSequence().map { it.uriString }.toSet()
                    cachedAlbums = GalleryQueryEngine.buildAlbumFolders(snapshot)
                    cachedPhotosRef = snapshot
                }

                val linksByUri = cachedLinksByUri
                val projectLinkedUris = cachedProjectLinkedUris
                val deviceLibraryUris = cachedDeviceLibraryUris
                val albums = cachedAlbums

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
                    cameraModelCache = mediaRepository.getCachedCameraModels(),
                    libraryFilter = currentState.libraryFilter,
                    favoriteUris = favoritesSnapshot,
                    projectLinkedUris = projectLinkedUris,
                    metadataByUri = metadataSnapshot,
                    advancedFilters = advancedFiltersSnapshot,
                    albumPhotoUrisById = albumLinksSnapshot,
                    hideRejectedInAll = hideRejectedSnapshot
                )
                val userAlbumSummaries = GalleryQueryEngine.buildUserAlbumSummaries(
                    albums = userAlbumsSnapshot,
                    albumPhotoUrisById = albumLinksSnapshot,
                    libraryUris = deviceLibraryUris
                )
                val projectSummaries = GalleryQueryEngine.buildPxeProjectSummaries(
                    drafts = draftsSnapshot,
                    linksByUri = linksByUri,
                    deviceLibraryUris = deviceLibraryUris,
                    searchQuery = currentState.projectSearchQuery,
                    onlyFavorites = currentState.projectOnlyFavorites
                )
                val unfilteredDraftSummaries = if (currentState.projectSearchQuery.isBlank() && !currentState.projectOnlyFavorites) {
                    projectSummaries
                } else {
                    GalleryQueryEngine.buildPxeProjectSummaries(
                        drafts = draftsSnapshot,
                        linksByUri = linksByUri,
                        deviceLibraryUris = deviceLibraryUris,
                        searchQuery = "",
                        onlyFavorites = false
                    )
                }
                val recentDrafts = com.example.ui.home.HomeDataSelector.selectRecentDrafts(unfilteredDraftSummaries)
                val recentPhotos = com.example.ui.home.HomeDataSelector.selectRecentPhotos(snapshot)
                val libraryCounts = GalleryQueryEngine.computeLibraryCounts(
                    photos = snapshot,
                    favoriteUris = favoritesSnapshot,
                    projectLinkedUris = projectLinkedUris,
                    totalProjectsCount = draftsSnapshot.size
                )
                RecomputeBundle(
                    albums = albums,
                    validAlbumId = validAlbumId,
                    filteredPhotos = filtered,
                    recentPhotos = recentPhotos,
                    recentDrafts = recentDrafts,
                    linksByUri = linksByUri,
                    projectSummaries = projectSummaries,
                    libraryCounts = libraryCounts,
                    favoriteUris = favoritesSnapshot,
                    metadataByUri = metadataSnapshot,
                    userAlbums = userAlbumSummaries,
                    albumPhotoUrisById = albumLinksSnapshot
                )
            }
            if (!filterGen.isCurrent(token)) return@launch

            _uiState.update { current ->
                val resolvedLoading = when {
                    snapshot.isNotEmpty() -> false
                    hasCompletedInitialLoad -> false
                    loading != null -> loading
                    else -> current.isLoading
                }
                current.copy(
                    isLoading = resolvedLoading,
                    albums = computed.albums,
                    selectedAlbumId = computed.validAlbumId,
                    displayedPhotos = computed.filteredPhotos,
                    recentPhotos = computed.recentPhotos,
                    recentDrafts = computed.recentDrafts,
                    totalLibraryCount = snapshot.size,
                    favoriteUris = computed.favoriteUris,
                    metadataByUri = computed.metadataByUri,
                    userAlbums = computed.userAlbums,
                    albumPhotoUrisById = computed.albumPhotoUrisById,
                    projectLinksByUri = computed.linksByUri,
                    projectSummaries = computed.projectSummaries,
                    libraryCounts = computed.libraryCounts
                )
            }
        }
    }

    private data class RecomputeBundle(
        val albums: List<com.example.domain.model.AlbumFolder>,
        val validAlbumId: String,
        val filteredPhotos: List<PhotoAsset>,
        val recentPhotos: List<PhotoAsset>,
        val recentDrafts: List<com.example.domain.model.PxeProjectSummary>,
        val linksByUri: Map<String, PhotoLibraryLinkInfo>,
        val projectSummaries: List<com.example.domain.model.PxeProjectSummary>,
        val libraryCounts: com.example.data.repository.GalleryLibraryCounts,
        val favoriteUris: Set<String>,
        val metadataByUri: Map<String, PhotoMetadata>,
        val userAlbums: List<UserAlbumSummary>,
        val albumPhotoUrisById: Map<String, Set<String>>
    )

    private fun startObservingMediaStore() {
        if (mediaObserverJob?.isActive == true) return
        mediaObserverJob = viewModelScope.launch {
            mediaRepository.observeLibraryChanges().collectLatest {
                refreshLibrary()
            }
        }
    }

    private fun stopObservingMediaStore() {
        mediaObserverJob?.cancel()
        mediaObserverJob = null
    }

    override fun onCleared() {
        loadLibraryGen.advance()
        filterGen.advance()
        exifGen.advance()
        projectAndBatchController.clear()
        stopObservingMediaStore()
        loadLibraryJob?.cancel()
        searchDebounceJob?.cancel()
        filterJob?.cancel()
        exifJob?.cancel()
        bulkApplyJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 140L
        private const val KEY_SELECTED_ALBUM = "gallery_selected_album"
        private const val KEY_LIBRARY_FILTER = "gallery_library_filter"
        private const val KEY_PROJECTS_SHEET_VISIBLE = "gallery_projects_sheet_visible"
        private const val KEY_PROJECTS_SEARCH = "gallery_projects_search"
        private const val KEY_PROJECTS_ONLY_FAVORITES = "gallery_projects_only_favorites"
        private const val KEY_SEARCH_QUERY = "gallery_search_query"
        private const val KEY_SEARCH_ACTIVE = "gallery_search_active"
        private const val KEY_VIEW_MODE = "gallery_view_mode"
        private const val KEY_SCROLL_INDEX = "gallery_scroll_index"
        private const val KEY_SCROLL_OFFSET = "gallery_scroll_offset"
        private const val KEY_HAS_REQUESTED_PERM = "gallery_has_requested_permission"
        private const val KEY_SELECTION_MODE = "gallery_selection_mode"
        private const val KEY_SELECTED_URIS = "gallery_selected_uris"

        fun provideFactory(
            mediaRepository: MediaRepository,
            settingsRepository: SettingsRepository,
            projectDraftRepository: ProjectDraftRepository,
            exportHistoryRepository: ExportHistoryRepository,
            batchExportEngine: BatchExportEngine,
            hardwareProfileInspector: HardwareProfileInspector,
            dispatchers: DispatcherProvider,
            libraryOrganizationRepository: LibraryOrganizationRepository? = null,
            customPresetRepository: CustomPresetRepository? = null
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
                    savedStateHandle = extras.createSavedStateHandle(),
                    libraryOrganizationRepository = libraryOrganizationRepository,
                    customPresetRepository = customPresetRepository
                ) as T
            }
        }
    }
}
