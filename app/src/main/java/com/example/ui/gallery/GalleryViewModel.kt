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
import com.example.core.common.UriFileHelper
import com.example.core.graph.EditGraph
import com.example.core.graph.PxeIntegrityAuditReport
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.graph.PxeProjectHealth
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.BatchExportRecipeMode
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.ml.HardwareProfileInspector
import com.example.core.storage.CacheCleanupScope
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.GalleryQueryEngine
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.GalleryLibraryFilter
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.MediaPermissionState
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PhotoLibraryLinkInfo
import com.example.domain.model.ProjectDraft
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.flow.combine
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
    private var cachedPhotosRef: List<PhotoAsset>? = null
    private var cachedAlbums: List<com.example.domain.model.AlbumFolder> = emptyList()
    private var cachedDeviceLibraryUris: Set<String> = emptySet()

    private var latestDrafts: List<ProjectDraft> = emptyList()
    private var latestSnapshotCounts: Map<String, Int> = emptyMap()
    private var latestFavoriteUris: Set<String> = emptySet()
    private var cachedDraftsRef: List<ProjectDraft>? = null
    private var cachedSnapshotCountsRef: Map<String, Int>? = null
    private var cachedFavoritesRef: Set<String>? = null
    private var cachedLinksByUri: Map<String, PhotoLibraryLinkInfo> = emptyMap()
    private var cachedProjectLinkedUris: Set<String> = emptySet()

    private var mediaObserverJob: Job? = null
    private var loadLibraryJob: Job? = null
    private var filterJob: Job? = null
    private var searchDebounceJob: Job? = null
    private var auditProjectsJob: Job? = null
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
        observeLibraryMetadataIndex()
        if (_uiState.value.isProjectsSheetVisible) {
            refreshStorageDiagnostics()
            verifyAndRepairProjects(silent = true)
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
                    current.gridColumns != settings.gridColumns
                _uiState.update { state ->
                    state.copy(
                        sortOrder = settings.defaultSortOrder,
                        gridColumns = settings.gridColumns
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

    fun refreshStorageDiagnostics() {
        viewModelScope.launch {
            val report = withContext(dispatchers.io) {
                mediaRepository.getStorageCacheReport()
            }
            _uiState.update { it.copy(reclaimableCacheBytes = report.totalReclaimableBytes) }
        }
    }

    fun cleanTempCacheFromProjectsSheet() {
        if (_uiState.value.isCleaningCache) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCleaningCache = true) }
            val now = System.currentTimeMillis()
            val result = withContext(dispatchers.io) {
                mediaRepository.clearStorageCaches(
                    scope = CacheCleanupScope.TEMP_AND_SCRATCH_ONLY,
                    cleanedAtMillis = now
                )
            }
            settingsRepository.updateLastCacheCleanedMillis(now)
            _uiState.update {
                it.copy(
                    isCleaningCache = false,
                    reclaimableCacheBytes = result.reportAfterCleanup.totalReclaimableBytes
                )
            }
            val msg = if (result.removedFileCount > 0) {
                "Cleaned ${result.removedFileCount} temp file(s) • ${UriFileHelper.formatFileSize(result.reclaimedBytes)} freed"
            } else {
                "Temp scratch already clean"
            }
            _effects.emit(GalleryEffect.ShowMessage(msg))
        }
    }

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

    fun deletePxeProject(photoUri: String) {
        viewModelScope.launch {
            projectDraftRepository.deleteProjectAndSnapshots(photoUri)
            _effects.emit(GalleryEffect.ShowMessage("Deleted saved .pxe project"))
        }
    }

    fun verifyAndRepairProjects(silent: Boolean = false) {
        if (_uiState.value.isAuditingProjects && !silent) return
        auditProjectsJob?.cancel()
        auditProjectsJob = viewModelScope.launch {
            _uiState.update { it.copy(isAuditingProjects = true) }
            val librarySnapshot = rawLibrary
            val libraryUris = cachedDeviceLibraryUris.ifEmpty {
                librarySnapshot.asSequence().map { it.uriString }.toSet()
            }
            val (report, healthMap) = projectDraftRepository.auditAndRepairIntegrity(
                knownLibraryUris = libraryUris,
                uriReadableCheck = { uri -> mediaRepository.isUriReadable(uri) }
            )
            val currentDrafts = projectDraftRepository.getAllDraftsSnapshot().ifEmpty { latestDrafts }
            val candidates = withContext(dispatchers.default) {
                buildMap<String, PhotoAsset> {
                    for (draft in currentDrafts) {
                        if (healthMap[draft.photoUri] == PxeProjectHealth.MISSING_SOURCE) {
                            PxeIntegrityEngine.detectMovedPhotoCandidate(draft, librarySnapshot)?.let { match ->
                                put(draft.photoUri, match)
                            }
                        }
                    }
                }
            }
            _uiState.update {
                it.copy(
                    isAuditingProjects = false,
                    integrityAuditReport = report,
                    projectHealthByUri = healthMap,
                    relinkCandidateByUri = candidates
                )
            }
            if (!silent) {
                val msg = buildString {
                    when {
                        report.repairedCount > 0 ->
                            append("Repaired ${report.repairedCount} .pxe issue(s)")
                        report.hasIssues ->
                            append("${report.missingSourceCount} missing, ${report.corruptDraftCount} corrupt")
                        report.totalProjects == 0 ->
                            append("No .pxe projects to verify")
                        else ->
                            append("Verified ${report.totalProjects} .pxe project(s)")
                    }
                    if (report.missingSourceCount > 0 && report.repairedCount > 0) {
                        append(" • ${report.missingSourceCount} missing source")
                    }
                }
                _effects.emit(GalleryEffect.ShowMessage(msg))
            }
        }
    }

    fun startRelinkProject(oldUri: String) {
        savedStateHandle[KEY_PENDING_RELINK_URI] = oldUri
    }

    fun relinkProjectToCandidate(oldUri: String, candidate: PhotoAsset) {
        viewModelScope.launch {
            when (val res = projectDraftRepository.relinkProject(oldUri, candidate)) {
                is AppResult.Success -> {
                    verifyAndRepairProjects(silent = true)
                    _effects.emit(GalleryEffect.ShowMessage("Relinked project to ${candidate.displayName}"))
                }
                is AppResult.Error -> _effects.emit(GalleryEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun completeRelinkWithPickedUri(newUri: Uri?) {
        val oldUri = savedStateHandle.get<String>(KEY_PENDING_RELINK_URI).orEmpty()
        savedStateHandle[KEY_PENDING_RELINK_URI] = null
        if (oldUri.isBlank() || newUri == null) return
        viewModelScope.launch {
            mediaRepository.persistSafPermission(newUri)
            when (val resolved = mediaRepository.resolveExternalUri(newUri)) {
                is AppResult.Error -> _effects.emit(GalleryEffect.ShowMessage(resolved.message))
                AppResult.Loading -> Unit
                is AppResult.Success -> {
                    val target = resolved.data
                    when (val relinked = projectDraftRepository.relinkProject(oldUri, target)) {
                        is AppResult.Success -> {
                            verifyAndRepairProjects(silent = true)
                            _effects.emit(GalleryEffect.ShowMessage("Relinked project to ${target.displayName}"))
                        }
                        is AppResult.Error -> _effects.emit(GalleryEffect.ShowMessage(relinked.message))
                        AppResult.Loading -> Unit
                    }
                }
            }
        }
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
                            PxeIntegrityEngine.decodeWithIntegrityRecovery(raw, input.sourceUriString).document?.graph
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
        val draftsSnapshot = latestDrafts
        val snapCountsSnapshot = latestSnapshotCounts
        val favoritesSnapshot = latestFavoriteUris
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
                    projectLinkedUris = projectLinkedUris
                )
                val projectSummaries = GalleryQueryEngine.buildPxeProjectSummaries(
                    drafts = draftsSnapshot,
                    linksByUri = linksByUri,
                    deviceLibraryUris = deviceLibraryUris,
                    searchQuery = currentState.projectSearchQuery,
                    onlyFavorites = currentState.projectOnlyFavorites
                )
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
                    linksByUri = linksByUri,
                    projectSummaries = projectSummaries,
                    libraryCounts = libraryCounts,
                    favoriteUris = favoritesSnapshot
                )
            }
            if (!filterGen.isCurrent(token)) return@launch

            _uiState.update {
                it.copy(
                    isLoading = loading,
                    albums = computed.albums,
                    selectedAlbumId = computed.validAlbumId,
                    displayedPhotos = computed.filteredPhotos,
                    totalLibraryCount = snapshot.size,
                    favoriteUris = computed.favoriteUris,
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
        val linksByUri: Map<String, PhotoLibraryLinkInfo>,
        val projectSummaries: List<com.example.domain.model.PxeProjectSummary>,
        val libraryCounts: com.example.data.repository.GalleryLibraryCounts,
        val favoriteUris: Set<String>
    )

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
        searchDebounceJob?.cancel()
        auditProjectsJob?.cancel()
        filterJob?.cancel()
        exifJob?.cancel()
        batchJob?.cancel()
        importPxeJob?.cancel()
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
        private const val KEY_BATCH_SHEET_VISIBLE = "gallery_batch_sheet_visible"
        private const val KEY_HISTORY_SHEET_VISIBLE = "gallery_history_sheet_visible"
        private const val KEY_HISTORY_FILTER = "gallery_history_filter"
        private const val KEY_BATCH_RECIPE_MODE = "gallery_batch_recipe_mode"
        private const val KEY_BATCH_RECIPE_LABEL = "gallery_batch_recipe_label"
        private const val KEY_BATCH_RECIPE_JSON = "gallery_batch_recipe_json"
        private const val KEY_PENDING_RELINK_URI = "gallery_pending_relink_uri"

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
