package com.example.ui.editor

import android.net.Uri
import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.graph.DraftRecoveryEngine
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.domain.model.ExifSummary
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import com.example.ui.gallery.ExifInspectorState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates Room draft auto-save/recovery, snapshot management, `.pxe` recipe import/export,
 * project URI relinking, favorite status observation, and EXIF inspection for [EditorViewModel].
 */
internal class EditorProjectController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val mediaRepository: MediaRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val photoUriProvider: () -> String,
    private val onPhotoUriRelinked: (newUriString: String) -> Unit,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit,
    private val hydrateSmartMasks: () -> Unit,
    private val dismissSheet: () -> Unit
) {
    private val draftSaveGen = MonotonicGeneration()
    private val relinkGen = MonotonicGeneration()
    private val importGen = MonotonicGeneration()
    private val exifGen = MonotonicGeneration()

    private var cachedExif: ExifSummary? = null
    private var draftStatusJob: Job? = null
    private var favoriteStatusJob: Job? = null
    private var autoSaveJob: Job? = null
    private var importRecipeJob: Job? = null
    private var relinkJob: Job? = null
    private var exifJob: Job? = null

    @Volatile
    private var hasPendingAutoSave: Boolean = false

    fun clearExifCache() {
        cachedExif = null
    }

    fun markPendingAutoSave() {
        hasPendingAutoSave = true
    }

    fun observeDraftStatus() {
        draftStatusJob?.cancel()
        favoriteStatusJob?.cancel()
        val uri = photoUriProvider()
        if (uri.isBlank()) return
        draftStatusJob = scope.launch {
            projectDraftRepository.observeDraftByUri(uri).collectLatest { draft ->
                uiState.update { it.copy(isDraftPinned = draft != null) }
            }
        }
        favoriteStatusJob = scope.launch {
            projectDraftRepository.observeIsFavorite(uri).collectLatest { fav ->
                uiState.update { it.copy(isFavorite = fav) }
            }
        }
    }

    fun relinkCurrentProjectUri(newUri: Uri) {
        val oldUri = photoUriProvider()
        val token = relinkGen.advance()
        relinkJob?.cancel()
        relinkJob = scope.launch {
            mediaRepository.persistSafPermission(newUri)
            when (val resolved = mediaRepository.resolveExternalUri(newUri)) {
                is AppResult.Error -> effects.emit(EditorEffect.ShowMessage(resolved.message))
                AppResult.Loading -> Unit
                is AppResult.Success -> {
                    if (!relinkGen.isCurrent(token)) return@launch
                    val targetPhoto = resolved.data
                    val newUriString = targetPhoto.uriString
                    if (oldUri.isNotBlank() && oldUri != newUriString) {
                        when (val relinkRes = projectDraftRepository.relinkProject(oldUri, targetPhoto)) {
                            is AppResult.Error -> {
                                effects.emit(EditorEffect.ShowMessage(relinkRes.message))
                                return@launch
                            }
                            is AppResult.Success, AppResult.Loading -> Unit
                        }
                    }
                    if (!relinkGen.isCurrent(token)) return@launch
                    clearExifCache()
                    val migratedGraph = historyManager.state().currentGraph.copy(sourceUri = newUriString)
                    historyManager.replaceBaselineFromRecovery(migratedGraph, actionLabel = "Relinked Photo")
                    onPhotoUriRelinked(newUriString)
                    observeDraftStatus()
                    effects.emit(EditorEffect.ShowMessage("Relinked project to ${targetPhoto.displayName}"))
                }
            }
        }
    }

    fun createSnapshot(name: String) {
        val (snapshot, _) = historyManager.createSnapshot(name)
        stateStore.saveComparingSnapshotId(null)
        uiState.update { it.copy(comparingSnapshotId = null, comparingSnapshotName = null) }
        syncHistoryToUiState(true)
        val uri = photoUriProvider()
        scope.launch {
            projectDraftRepository.saveSnapshot(uri, snapshot)
            effects.emit(EditorEffect.ShowMessage("Snapshot '${snapshot.name}' saved"))
        }
    }

    fun renameSnapshot(snapshotId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val (updated, _) = historyManager.renameSnapshot(snapshotId, trimmed)
        if (updated == null) return
        syncHistoryToUiState(false)
        scope.launch {
            projectDraftRepository.renameSnapshot(snapshotId, updated.name)
            effects.emit(EditorEffect.ShowMessage("Renamed snapshot to '${updated.name}'"))
        }
    }

    fun compareSnapshot(snapshotId: String) {
        val currentComparing = uiState.value.comparingSnapshotId
        if (currentComparing == snapshotId) {
            clearSnapshotComparison()
            return
        }
        val snap = historyManager.findSnapshot(snapshotId) ?: return
        stateStore.saveComparingSnapshotId(snap.id)
        if (historyManager.state().showBeforeOriginal) {
            historyManager.setBeforeAfter(false)
            syncHistoryToUiState(false)
        }
        uiState.update {
            it.copy(
                comparingSnapshotId = snap.id,
                comparingSnapshotName = snap.name,
                activeSheet = EditorActiveSheet.NONE
            )
        }
        stateStore.saveActiveSheet(EditorActiveSheet.NONE)
    }

    fun clearSnapshotComparison() {
        if (uiState.value.comparingSnapshotId == null) return
        stateStore.saveComparingSnapshotId(null)
        uiState.update { it.copy(comparingSnapshotId = null, comparingSnapshotName = null) }
    }

    fun restoreSnapshot(snapshotId: String) {
        stateStore.saveComparingSnapshotId(null)
        uiState.update { it.copy(comparingSnapshotId = null, comparingSnapshotName = null) }
        historyManager.restoreSnapshot(snapshotId)
        syncHistoryToUiState(true)
        hydrateSmartMasks()
        dismissSheet()
        scope.launch { effects.emit(EditorEffect.ShowMessage("Snapshot restored")) }
    }

    fun deleteSnapshot(snapshotId: String) {
        if (uiState.value.comparingSnapshotId == snapshotId) {
            stateStore.saveComparingSnapshotId(null)
            uiState.update { it.copy(comparingSnapshotId = null, comparingSnapshotName = null) }
        }
        historyManager.deleteSnapshot(snapshotId)
        syncHistoryToUiState(false)
        scope.launch { projectDraftRepository.deleteSnapshot(snapshotId) }
    }

    fun toggleFavorite() {
        val uri = photoUriProvider()
        if (uri.isBlank()) return
        scope.launch {
            projectDraftRepository.toggleFavorite(uri)
        }
    }

    fun exportPxeRecipe(destinationUri: Uri) {
        val state = historyManager.state()
        val hasDbl = com.example.core.imaging.DoubleExposureEngine.hasDoubleExposureAsset(state.currentGraph)
        scope.launch {
            when (val res = projectDraftRepository.exportPxeRecipeToUri(destinationUri, state.currentGraph, state.snapshots)) {
                is AppResult.Success -> {
                    val suffix = if (hasDbl) ". Note: second photo is not included in .pxe recipe." else ""
                    effects.emit(EditorEffect.ShowMessage("Exported .pxe recipe (${res.data} bytes)$suffix"))
                }
                is AppResult.Error -> effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun importPxeRecipe(sourceUri: Uri) {
        val token = importGen.advance()
        importRecipeJob?.cancel()
        importRecipeJob = scope.launch {
            when (val res = projectDraftRepository.importPxeRecipeFromUri(sourceUri)) {
                is AppResult.Success -> {
                    if (!importGen.isCurrent(token)) return@launch
                    val doc = res.data
                    historyManager.replaceFromImportedRecipe(doc.graph, doc.snapshots)
                    val uri = photoUriProvider()
                    doc.snapshots.forEach { snap -> projectDraftRepository.saveSnapshot(uri, snap) }
                    syncHistoryToUiState(true)
                    hydrateSmartMasks()
                    effects.emit(EditorEffect.ShowMessage("Imported .pxe recipe (${doc.graph.nodes.size} nodes)"))
                }
                is AppResult.Error -> {
                    if (importGen.isCurrent(token)) {
                        effects.emit(EditorEffect.ShowMessage(res.message))
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun dismissRecoveryBanner() {
        stateStore.saveRecoveryBannerDismissed(true)
        uiState.update { it.copy(recoveryBanner = it.recoveryBanner.copy(visible = false)) }
    }

    fun revertRecoveredDraftToOriginal() {
        stateStore.saveRecoveryBannerDismissed(true)
        historyManager.resetAll()
        uiState.update { it.copy(recoveryBanner = it.recoveryBanner.copy(visible = false)) }
        syncHistoryToUiState(true)
        effects.tryEmit(EditorEffect.ShowMessage("Reverted to original (Undo available)"))
    }

    fun flushPendingDraftSave() {
        if (!hasPendingAutoSave) return
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        val currentGraph = historyManager.state().currentGraph
        if (!DraftRecoveryEngine.hasMeaningfulEdits(currentGraph) && !uiState.value.isDraftPinned) {
            hasPendingAutoSave = false
            return
        }
        autoSaveJob?.cancel()
        autoSaveJob = null
        hasPendingAutoSave = false
        val uri = photoUriProvider()
        val saveToken = draftSaveGen.advanceTo(
            projectDraftRepository.mintDraftToken(uri, minToken = draftSaveGen.current())
        )
        val now = System.currentTimeMillis()
        projectDraftRepository.flushDraftAsync(
            draft = ProjectDraft(
                photoUri = uri,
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
        uiState.update {
            it.copy(
                draftSaveStatus = DraftAutoSaveStatus.SAVED,
                lastSavedDraftAtMillis = now
            )
        }
    }

    fun togglePinDraft() {
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        val uri = photoUriProvider()
        scope.launch {
            if (uiState.value.isDraftPinned) {
                hasPendingAutoSave = false
                autoSaveJob?.cancel()
                draftSaveGen.advanceTo(
                    projectDraftRepository.mintDraftToken(uri, minToken = draftSaveGen.current())
                )
                projectDraftRepository.deleteDraftByUri(uri)
                uiState.update { it.copy(draftSaveStatus = DraftAutoSaveStatus.IDLE) }
                effects.emit(EditorEffect.ShowMessage("Draft removed from local library"))
            } else {
                hasPendingAutoSave = false
                autoSaveJob?.cancel()
                persistDraftToRoom(ready, historyManager.state().currentGraph)
                effects.emit(EditorEffect.ShowMessage("Draft registered locally"))
            }
        }
    }

    fun openExifInspector() {
        val uriString = photoUriProvider()
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready
        val syntheticPhoto = PhotoAsset(
            id = uriString.hashCode().toLong(),
            uriString = uriString,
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
            uiState.update { it.copy(exifInspector = ExifInspectorState.Loaded(syntheticPhoto, existing)) }
            return
        }
        val token = exifGen.advance()
        exifJob?.cancel()
        uiState.update { it.copy(exifInspector = ExifInspectorState.Loading(syntheticPhoto)) }
        exifJob = scope.launch {
            when (val result = mediaRepository.readExifForUri(Uri.parse(uriString))) {
                is AppResult.Success -> {
                    if (!exifGen.isCurrent(token)) return@launch
                    cachedExif = result.data
                    uiState.update { it.copy(exifInspector = ExifInspectorState.Loaded(syntheticPhoto, result.data)) }
                }
                is AppResult.Error -> {
                    if (exifGen.isCurrent(token)) {
                        uiState.update { it.copy(exifInspector = ExifInspectorState.Error(syntheticPhoto, result.message)) }
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun scheduleDebouncedDraftSave(graph: EditGraph) {
        autoSaveJob?.cancel()
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        hasPendingAutoSave = true
        if (uiState.value.draftSaveStatus != DraftAutoSaveStatus.PENDING) {
            uiState.update { it.copy(draftSaveStatus = DraftAutoSaveStatus.PENDING) }
        }
        val uri = photoUriProvider()
        val pendingGen = draftSaveGen.advance()
        autoSaveJob = scope.launch {
            delay(AUTO_SAVE_DEBOUNCE_MS)
            if (!draftSaveGen.isCurrent(pendingGen)) return@launch
            val saveToken = draftSaveGen.advanceTo(
                projectDraftRepository.mintDraftToken(uri, minToken = pendingGen)
            )
            persistDraftToRoom(ready, graph, saveToken, uri)
        }
    }

    private suspend fun persistDraftToRoom(
        ready: EditorCanvasState.Ready,
        graph: EditGraph,
        saveToken: Long = draftSaveGen.advanceTo(
            projectDraftRepository.mintDraftToken(photoUriProvider(), minToken = draftSaveGen.current())
        ),
        photoUri: String = photoUriProvider()
    ) {
        val now = System.currentTimeMillis()
        projectDraftRepository.saveDraftIfLatest(
            draft = ProjectDraft(
                photoUri = photoUri,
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
            uiState.update {
                it.copy(
                    draftSaveStatus = DraftAutoSaveStatus.SAVED,
                    lastSavedDraftAtMillis = now
                )
            }
        }
    }

    fun cancelJobs() {
        // Keep draftSaveGen intact so a final flushPendingDraftSave() launched in onCleared()
        // is not invalidated before its background coroutine executes.
        relinkGen.advance()
        importGen.advance()
        exifGen.advance()
        draftStatusJob?.cancel()
        favoriteStatusJob?.cancel()
        autoSaveJob?.cancel()
        importRecipeJob?.cancel()
        relinkJob?.cancel()
        exifJob?.cancel()
        draftStatusJob = null
        favoriteStatusJob = null
        autoSaveJob = null
        importRecipeJob = null
        relinkJob = null
        exifJob = null
    }

    private companion object {
        const val AUTO_SAVE_DEBOUNCE_MS = 600L
    }
}
