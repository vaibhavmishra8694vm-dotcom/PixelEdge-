package com.example.ui.gallery

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.MonotonicGeneration
import com.example.core.common.UriFileHelper
import com.example.core.graph.EditGraph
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
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class GalleryProjectAndBatchController(
    private val scope: CoroutineScope,
    private val savedStateHandle: SavedStateHandle,
    private val mediaRepository: MediaRepository,
    private val settingsRepository: SettingsRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val exportHistoryRepository: ExportHistoryRepository,
    private val batchExportEngine: BatchExportEngine,
    private val hardwareProfileInspector: HardwareProfileInspector,
    private val dispatchers: DispatcherProvider,
    private val uiState: MutableStateFlow<GalleryUiState>,
    private val effects: MutableSharedFlow<GalleryEffect>
) {
    private var auditProjectsJob: Job? = null
    private var batchJob: Job? = null
    private var importPxeJob: Job? = null
    private val batchGen = MonotonicGeneration()

    private var batchRecipePxeJson: String? = savedStateHandle[KEY_BATCH_RECIPE_JSON]

    fun restoredBatchRecipeMode(): BatchExportRecipeMode =
        BatchExportRecipeMode.fromStoredName(savedStateHandle[KEY_BATCH_RECIPE_MODE])

    fun restoredBatchRecipeLabel(): String? = savedStateHandle[KEY_BATCH_RECIPE_LABEL]

    fun refreshStorageDiagnostics() {
        scope.launch {
            val report = withContext(dispatchers.io) {
                mediaRepository.getStorageCacheReport()
            }
            uiState.update { it.copy(reclaimableCacheBytes = report.totalReclaimableBytes) }
        }
    }

    fun cleanTempCacheFromProjectsSheet() {
        if (uiState.value.isCleaningCache) return
        scope.launch {
            uiState.update { it.copy(isCleaningCache = true) }
            val now = System.currentTimeMillis()
            val result = withContext(dispatchers.io) {
                mediaRepository.clearStorageCaches(
                    scope = CacheCleanupScope.TEMP_AND_SCRATCH_ONLY,
                    cleanedAtMillis = now
                )
            }
            settingsRepository.updateLastCacheCleanedMillis(now)
            uiState.update {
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
            effects.emit(GalleryEffect.ShowMessage(msg))
        }
    }

    fun deletePxeProject(photoUri: String) {
        scope.launch {
            projectDraftRepository.deleteProjectAndSnapshots(photoUri)
            effects.emit(GalleryEffect.ShowMessage("Deleted saved .pxe project"))
        }
    }

    fun verifyAndRepairProjects(
        silent: Boolean = false,
        rawLibrary: List<PhotoAsset>,
        cachedDeviceLibraryUris: Set<String>,
        latestDrafts: List<ProjectDraft>
    ) {
        if (uiState.value.isAuditingProjects && !silent) return
        auditProjectsJob?.cancel()
        auditProjectsJob = scope.launch {
            uiState.update { it.copy(isAuditingProjects = true) }
            val libraryUris = cachedDeviceLibraryUris.ifEmpty {
                rawLibrary.asSequence().map { it.uriString }.toSet()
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
                            PxeIntegrityEngine.detectMovedPhotoCandidate(draft, rawLibrary)?.let { match ->
                                put(draft.photoUri, match)
                            }
                        }
                    }
                }
            }
            uiState.update {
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
                effects.emit(GalleryEffect.ShowMessage(msg))
            }
        }
    }

    fun startRelinkProject(oldUri: String) {
        savedStateHandle[KEY_PENDING_RELINK_URI] = oldUri
    }

    fun relinkProjectToCandidate(oldUri: String, candidate: PhotoAsset, onVerified: () -> Unit) {
        scope.launch {
            when (val res = projectDraftRepository.relinkProject(oldUri, candidate)) {
                is AppResult.Success -> {
                    onVerified()
                    effects.emit(GalleryEffect.ShowMessage("Relinked project to ${candidate.displayName}"))
                }
                is AppResult.Error -> effects.emit(GalleryEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun completeRelinkWithPickedUri(newUri: Uri?, onVerified: () -> Unit) {
        val oldUri = savedStateHandle.get<String>(KEY_PENDING_RELINK_URI).orEmpty()
        savedStateHandle[KEY_PENDING_RELINK_URI] = null
        if (oldUri.isBlank() || newUri == null) return
        scope.launch {
            mediaRepository.persistSafPermission(newUri)
            when (val resolved = mediaRepository.resolveExternalUri(newUri)) {
                is AppResult.Error -> effects.emit(GalleryEffect.ShowMessage(resolved.message))
                AppResult.Loading -> Unit
                is AppResult.Success -> {
                    val target = resolved.data
                    when (val relinked = projectDraftRepository.relinkProject(oldUri, target)) {
                        is AppResult.Success -> {
                            onVerified()
                            effects.emit(GalleryEffect.ShowMessage("Relinked project to ${target.displayName}"))
                        }
                        is AppResult.Error -> effects.emit(GalleryEffect.ShowMessage(relinked.message))
                        AppResult.Loading -> Unit
                    }
                }
            }
        }
    }

    fun openBatchExportSheet() {
        if (uiState.value.selectedPhotoUris.isEmpty()) {
            effects.tryEmit(GalleryEffect.ShowMessage("Select 1 or more photos first"))
            return
        }
        savedStateHandle[KEY_BATCH_SHEET_VISIBLE] = true
        uiState.update { state ->
            val nextBatchState = if (state.batchExportState.isRunning) {
                state.batchExportState
            } else {
                BatchExportProgressState()
            }
            state.copy(isBatchSheetVisible = true, batchExportState = nextBatchState)
        }
    }

    fun dismissBatchExportSheet() {
        if (uiState.value.batchExportState.isRunning) return
        savedStateHandle[KEY_BATCH_SHEET_VISIBLE] = false
        uiState.update { it.copy(isBatchSheetVisible = false) }
    }

    fun setBatchRecipeMode(mode: BatchExportRecipeMode) {
        if (uiState.value.batchExportState.isRunning) return
        val resolvedMode = if (mode == BatchExportRecipeMode.APPLY_SHARED_GRAPH && batchRecipePxeJson.isNullOrBlank()) {
            effects.tryEmit(GalleryEffect.ShowMessage("Import a .pxe recipe file first"))
            BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT
        } else {
            mode
        }
        savedStateHandle[KEY_BATCH_RECIPE_MODE] = resolvedMode.name
        uiState.update { it.copy(batchRecipeMode = resolvedMode) }
    }

    fun importPxeRecipeForBatch(uri: Uri?) {
        if (uri == null || uiState.value.batchExportState.isRunning) return
        importPxeJob?.cancel()
        importPxeJob = scope.launch {
            when (val res = projectDraftRepository.importPxeRecipeFromUri(uri)) {
                is AppResult.Success -> {
                    val encoded = PxeRecipeCodec.encode(res.data.graph, res.data.snapshots, pretty = false)
                    val label = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "Recipe.pxe" } ?: "Recipe.pxe"
                    batchRecipePxeJson = encoded
                    savedStateHandle[KEY_BATCH_RECIPE_JSON] = encoded
                    savedStateHandle[KEY_BATCH_RECIPE_LABEL] = label
                    savedStateHandle[KEY_BATCH_RECIPE_MODE] = BatchExportRecipeMode.APPLY_SHARED_GRAPH.name
                    uiState.update {
                        it.copy(
                            batchRecipeMode = BatchExportRecipeMode.APPLY_SHARED_GRAPH,
                            batchRecipeLabel = label
                        )
                    }
                    effects.emit(GalleryEffect.ShowMessage("Loaded $label (${res.data.graph.nodes.size} nodes) for batch export"))
                }
                is AppResult.Error -> effects.emit(GalleryEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun clearBatchRecipeOverride() {
        if (uiState.value.batchExportState.isRunning) return
        batchRecipePxeJson = null
        savedStateHandle[KEY_BATCH_RECIPE_JSON] = null
        savedStateHandle[KEY_BATCH_RECIPE_LABEL] = null
        savedStateHandle[KEY_BATCH_RECIPE_MODE] = BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT.name
        uiState.update {
            it.copy(
                batchRecipeMode = BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT,
                batchRecipeLabel = null
            )
        }
    }

    fun selectExportPreset(preset: ExportPresetProfile) {
        if (uiState.value.batchExportState.isRunning) return
        val nextOpts = preset.toExportOptions().copy(namingConfig = uiState.value.exportOptions.namingConfig)
        uiState.update { it.copy(activePreset = preset, exportOptions = nextOpts) }
        scope.launch {
            settingsRepository.saveExportPreferences(preset.id, nextOpts)
        }
    }

    fun updateExportOptions(transform: (ExportOptions) -> ExportOptions) {
        if (uiState.value.batchExportState.isRunning) return
        val next = uiState.value.exportOptions.withManualMutation(transform)
        val matched = ExportPresetProfile.matchBuiltIn(next)
        uiState.update { it.copy(activePreset = matched, exportOptions = next) }
        scope.launch {
            settingsRepository.saveExportPreferences(matched?.id, next)
        }
    }

    fun startBatchExport(rawLibrary: List<PhotoAsset>) {
        val state = uiState.value
        if (state.batchExportState.isRunning) return
        val selectedUris = state.selectedPhotoUris
        if (selectedUris.isEmpty()) {
            effects.tryEmit(GalleryEffect.ShowMessage("Select photos to batch export"))
            return
        }

        val queuedItems = resolvedQueuedBatchItems(rawLibrary)
        val options = state.exportOptions.sanitized()
        val token = batchGen.advance()
        val batchId = "gal_${System.currentTimeMillis() % 1_000_000}_$token"
        batchJob?.cancel()
        batchJob = scope.launch {
            try {
                val hw = hardwareProfileInspector.ensureProbed()
                if (!batchGen.isCurrent(token)) return@launch

                val summary = batchExportEngine.runBatch(
                    items = queuedItems,
                    options = options,
                    hardwareProfile = hw,
                    batchId = batchId,
                    hardwareProfileProvider = { hardwareProfileInspector.refreshMemorySnapshot() },
                    defaultGraphProvider = { input ->
                        val draft = projectDraftRepository.getDraftByUri(input.sourceUriString)
                        val decoded = draft?.graphJson?.let { raw ->
                            PxeIntegrityEngine.decodeWithIntegrityRecovery(raw, input.sourceUriString).document?.graph
                        }
                        decoded ?: EditGraph.defaultStudioGraph(input.sourceUriString)
                    },
                    onProgress = { progress ->
                        if (batchGen.isCurrent(token)) {
                            uiState.update { it.copy(batchExportState = progress) }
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
                    effects.emit(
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
        if (!uiState.value.batchExportState.isRunning) return
        batchJob?.cancel()
        batchJob = null
        effects.tryEmit(GalleryEffect.ShowMessage("Batch export cancelled"))
    }

    fun openExportHistorySheet() {
        savedStateHandle[KEY_HISTORY_SHEET_VISIBLE] = true
        uiState.update { it.copy(isHistorySheetVisible = true) }
    }

    fun dismissExportHistorySheet() {
        savedStateHandle[KEY_HISTORY_SHEET_VISIBLE] = false
        uiState.update { it.copy(isHistorySheetVisible = false) }
    }

    fun selectHistoryFilter(filter: ExportHistoryFilter) {
        savedStateHandle[KEY_HISTORY_FILTER] = filter.name
        uiState.update { it.copy(historyFilter = filter) }
    }

    fun deleteExportHistoryEntry(id: Long) {
        scope.launch {
            exportHistoryRepository.deleteEntry(id)
        }
    }

    fun clearExportHistory() {
        scope.launch {
            exportHistoryRepository.clearHistory()
        }
    }

    fun resolvedQueuedBatchItems(rawLibrary: List<PhotoAsset>): List<BatchExportItemInput> {
        val state = uiState.value
        val photoMap = (rawLibrary + state.displayedPhotos).associateBy { it.uriString }
        val overrideJson = if (state.batchRecipeMode == BatchExportRecipeMode.APPLY_SHARED_GRAPH) {
            batchRecipePxeJson
        } else {
            null
        }
        return state.selectedPhotoUris.mapIndexed { idx, uriStr ->
            val asset = photoMap[uriStr]
            BatchExportItemInput(
                itemId = "gal_batch_$idx",
                sourceUriString = uriStr,
                displayName = asset?.displayName ?: "Photo_${idx + 1}.jpg",
                overrideRecipePxeJson = overrideJson
            )
        }
    }

    fun clear() {
        batchGen.advance()
        auditProjectsJob?.cancel()
        batchJob?.cancel()
        importPxeJob?.cancel()
    }

    companion object {
        const val KEY_BATCH_SHEET_VISIBLE = "gallery_batch_sheet_visible"
        const val KEY_HISTORY_SHEET_VISIBLE = "gallery_history_sheet_visible"
        const val KEY_HISTORY_FILTER = "gallery_history_filter"
        const val KEY_BATCH_RECIPE_MODE = "gallery_batch_recipe_mode"
        const val KEY_BATCH_RECIPE_LABEL = "gallery_batch_recipe_label"
        const val KEY_BATCH_RECIPE_JSON = "gallery_batch_recipe_json"
        const val KEY_PENDING_RELINK_URI = "gallery_pending_relink_uri"
    }
}
