package com.example.ui.exports

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.storage.DeleteMediaResult
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.domain.model.MediaPermissionState
import com.example.domain.model.PhotoAsset
import kotlinx.coroutines.Job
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

class ExportsViewModel(
    private val mediaRepository: MediaRepository,
    private val exportHistoryRepository: ExportHistoryRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val dispatchers: DispatcherProvider
) : ViewModel() {

    private val _uiState = MutableStateFlow(ExportsUiState())
    val uiState: StateFlow<ExportsUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<ExportsEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<ExportsEffect> = _effects.asSharedFlow()

    private var latestHistory: List<ExportHistoryRecord> = emptyList()
    private var latestDraftUris: Set<String> = emptySet()
    private var latestLibraryPhotos: List<PhotoAsset> = emptyList()
    private var latestExportFolderPhotos: List<PhotoAsset> = emptyList()
    private var hasCompletedInitialLoad: Boolean = false
    private var mediaObserverJob: Job? = null
    private var refreshJob: Job? = null

    init {
        viewModelScope.launch {
            combine(
                exportHistoryRepository.observeRecentHistory(limit = 500),
                projectDraftRepository.observeAllDrafts()
            ) { history, drafts ->
                history to drafts.map { it.photoUri }.toSet()
            }.collectLatest { (history, draftUris) ->
                val foldersChanged = ExportedPhotosEngine.buildExportFolderPrefixes(history) !=
                    ExportedPhotosEngine.buildExportFolderPrefixes(latestHistory)
                latestHistory = history
                latestDraftUris = draftUris
                if (foldersChanged && hasMediaAccess()) {
                    refresh()
                } else {
                    recomputeItems()
                }
            }
        }
    }

    private fun hasMediaAccess(): Boolean {
        val state = _uiState.value.permissionState
        return state == MediaPermissionState.GRANTED_FULL ||
            state == MediaPermissionState.GRANTED_PARTIAL
    }

    fun onPermissionStateEvaluated(newState: MediaPermissionState) {
        val previous = _uiState.value.permissionState
        _uiState.update { it.copy(permissionState = newState) }
        val hasAccess = newState == MediaPermissionState.GRANTED_FULL ||
            newState == MediaPermissionState.GRANTED_PARTIAL

        if (hasAccess) {
            startObservingMediaStore()
            if (previous != newState || !hasCompletedInitialLoad) {
                refresh()
            }
        } else {
            hasCompletedInitialLoad = true
            stopObservingMediaStore()
            latestExportFolderPhotos = emptyList()
            latestLibraryPhotos = emptyList()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    items = emptyList(),
                    isSelectionMode = false,
                    selectedUris = emptySet()
                )
            }
        }
    }

    fun refresh() {
        if (!hasMediaAccess()) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = latestExportFolderPhotos.isEmpty() && !hasCompletedInitialLoad,
                    errorMessage = null
                )
            }
            val prefixes = ExportedPhotosEngine.buildExportFolderPrefixes(latestHistory)
            when (val res = mediaRepository.loadAllPhotos()) {
                is AppResult.Success -> {
                    hasCompletedInitialLoad = true
                    latestLibraryPhotos = res.data
                    latestExportFolderPhotos = withContext(dispatchers.default) {
                        res.data.filter { photo ->
                            ExportedPhotosEngine.isInExportFolders(photo.relativePath, prefixes)
                        }
                    }
                    recomputeItems()
                }
                is AppResult.Error -> {
                    hasCompletedInitialLoad = true
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = res.message
                        )
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    private fun recomputeItems() {
        val folderPhotos = latestExportFolderPhotos
        val history = latestHistory
        val draftUris = latestDraftUris
        val libraryUris = latestLibraryPhotos.mapTo(HashSet()) { it.uriString }
        viewModelScope.launch {
            val merged = withContext(dispatchers.default) {
                ExportedPhotosEngine.mergeMediaWithHistory(
                    mediaPhotos = folderPhotos,
                    historyRecords = history,
                    existingDraftUris = draftUris,
                    existingLibraryUris = libraryUris,
                    includeMissingHistoryEntries = false
                )
            }
            _uiState.update { current ->
                val validSelection = current.selectedUris.intersect(merged.mapTo(HashSet()) { it.uriString })
                current.copy(
                    isLoading = if (hasCompletedInitialLoad || merged.isNotEmpty()) false else current.isLoading,
                    items = merged,
                    selectedUris = validSelection,
                    isSelectionMode = current.isSelectionMode && merged.isNotEmpty()
                )
            }
        }
    }

    fun itemByUri(uriString: String): ExportedPhotoItem? =
        _uiState.value.items.firstOrNull { it.uriString == uriString }

    fun toggleSelectionMode() {
        val next = !_uiState.value.isSelectionMode
        _uiState.update {
            it.copy(
                isSelectionMode = next,
                selectedUris = if (next) it.selectedUris else emptySet()
            )
        }
    }

    fun exitSelectionMode() {
        _uiState.update { it.copy(isSelectionMode = false, selectedUris = emptySet()) }
    }

    fun toggleSelection(uriString: String, enterMode: Boolean = false) {
        _uiState.update { current ->
            val updated = current.selectedUris.toMutableSet().apply {
                if (contains(uriString)) remove(uriString) else add(uriString)
            }.toSet()
            current.copy(
                isSelectionMode = if (enterMode) true else current.isSelectionMode,
                selectedUris = updated
            )
        }
    }

    fun selectAll() {
        val all = _uiState.value.items.filterNot { it.isFileMissing }.mapTo(LinkedHashSet()) { it.uriString }
        _uiState.update { it.copy(isSelectionMode = true, selectedUris = all) }
    }

    fun requestDelete(uriStrings: Collection<String>) {
        val uris = uriStrings.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
        if (uris.isEmpty()) return
        viewModelScope.launch {
            when (val result = mediaRepository.deletePhotos(uris)) {
                is DeleteMediaResult.Deleted -> {
                    exitSelectionMode()
                    refresh()
                    _effects.emit(ExportsEffect.Deleted(result.count))
                }
                is DeleteMediaResult.NeedsConfirmation -> {
                    _effects.emit(ExportsEffect.RequestDeleteConfirmation(result.intentSender))
                }
                is DeleteMediaResult.Failed -> {
                    _effects.emit(ExportsEffect.ShowMessage(result.message))
                }
            }
        }
    }

    fun onDeleteConfirmedBySystem() {
        val count = _uiState.value.selectedUris.size.coerceAtLeast(1)
        exitSelectionMode()
        refresh()
        _effects.tryEmit(ExportsEffect.Deleted(count))
    }

    private fun startObservingMediaStore() {
        if (mediaObserverJob?.isActive == true) return
        mediaObserverJob = viewModelScope.launch {
            mediaRepository.observeLibraryChanges().collectLatest {
                refresh()
            }
        }
    }

    private fun stopObservingMediaStore() {
        mediaObserverJob?.cancel()
        mediaObserverJob = null
    }

    override fun onCleared() {
        stopObservingMediaStore()
        refreshJob?.cancel()
        super.onCleared()
    }

    companion object {
        fun provideFactory(
            mediaRepository: MediaRepository,
            exportHistoryRepository: ExportHistoryRepository,
            projectDraftRepository: ProjectDraftRepository,
            dispatchers: DispatcherProvider
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ExportsViewModel(
                    mediaRepository = mediaRepository,
                    exportHistoryRepository = exportHistoryRepository,
                    projectDraftRepository = projectDraftRepository,
                    dispatchers = dispatchers
                ) as T
            }
        }
    }
}
