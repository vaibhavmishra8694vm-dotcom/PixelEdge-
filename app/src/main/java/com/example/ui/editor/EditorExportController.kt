package com.example.ui.editor

import android.net.Uri
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRuntimeManager
import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPhase
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportProgressState
import com.example.core.imaging.FullResExportEngine
import com.example.core.ml.HardwareProfileInspector
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.MediaRepository
import com.example.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates single-image MediaStore/SAF export, batch recipe application,
 * export preset preferences, and persistent export history logs.
 */
internal class EditorExportController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val fullResExportEngine: FullResExportEngine,
    private val batchExportEngine: BatchExportEngine,
    private val mediaRepository: MediaRepository,
    private val settingsRepository: SettingsRepository,
    private val exportHistoryRepository: ExportHistoryRepository,
    private val hardwareProfileInspector: HardwareProfileInspector,
    private val photoUriProvider: () -> String,
    private val flushPendingDraftSave: () -> Unit,
    private val openSheet: (EditorActiveSheet) -> Unit
) {
    private val exportGen = MonotonicGeneration()
    private val batchExportGen = MonotonicGeneration()
    private var exportJob: Job? = null
    private var batchExportJob: Job? = null

    fun startObserving() {
        scope.launch {
            settingsRepository.exportPreferences.collectLatest { prefs ->
                uiState.update { state ->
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
        scope.launch {
            exportHistoryRepository.observeRecentHistory(limit = 80).collectLatest { history ->
                uiState.update { it.copy(exportHistory = history) }
            }
        }
    }

    fun cancelSingleExportJob() {
        exportGen.advance()
        exportJob?.cancel()
        exportJob = null
    }

    fun cancelAllJobs() {
        cancelSingleExportJob()
        batchExportGen.advance()
        batchExportJob?.cancel()
        batchExportJob = null
    }

    fun openExportSheet() {
        flushPendingDraftSave()
        val currentExport = uiState.value.exportState
        if (!currentExport.isRunning) {
            uiState.update { it.copy(exportState = ExportProgressState()) }
        }
        openSheet(EditorActiveSheet.EXPORT)
    }

    fun selectExportPreset(preset: ExportPresetProfile) {
        if (uiState.value.exportState.isRunning || uiState.value.batchExportState.isRunning) return
        val next = preset.toExportOptions().copy(namingConfig = uiState.value.exportOptions.namingConfig)
        stateStore.saveExportOptions(next)
        scope.launch {
            settingsRepository.saveExportPreferences(preset.id, next)
        }
        uiState.update { state ->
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
        if (uiState.value.exportState.isRunning || uiState.value.batchExportState.isRunning) return
        val next = uiState.value.exportOptions.withManualMutation(transform)
        val matched = ExportPresetProfile.matchBuiltIn(next)
        stateStore.saveExportOptions(next)
        scope.launch {
            settingsRepository.saveExportPreferences(matched?.id, next)
        }
        uiState.update { state ->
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
        cancelSingleExportJob()
        uiState.update {
            it.copy(
                exportState = ExportProgressState(
                    phase = ExportPhase.CANCELLED,
                    statusMessage = "Export cancelled."
                )
            )
        }
    }

    fun queueBatchPhotosForCurrentEdit(uris: List<Uri>) {
        if (uris.isEmpty() || uiState.value.batchExportState.isRunning) return
        scope.launch {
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
            uiState.update {
                it.copy(
                    batchQueuedItems = resolvedItems,
                    batchExportState = BatchExportProgressState()
                )
            }
            openSheet(EditorActiveSheet.BATCH_EXPORT)
        }
    }

    fun startBatchApplyExport() {
        val state = uiState.value
        if (state.batchExportState.isRunning || state.batchQueuedItems.isEmpty()) return
        val currentGraph = historyManager.state().currentGraph
        val itemsWithRecipe = state.batchQueuedItems.map { item ->
            item.copy(overrideGraph = currentGraph.copy(sourceUri = item.sourceUriString))
        }
        val options = state.exportOptions.sanitized()
        val token = batchExportGen.advance()
        val batchId = "ed_${System.currentTimeMillis() % 1_000_000}_$token"
        batchExportJob?.cancel()
        batchExportJob = scope.launch {
            try {
                val hw = uiState.value.hardwareProfile ?: hardwareProfileInspector.ensureProbed()
                if (!batchExportGen.isCurrent(token)) return@launch

                val summary = batchExportEngine.runBatch(
                    items = itemsWithRecipe,
                    options = options,
                    hardwareProfile = hw,
                    batchId = batchId,
                    hardwareProfileProvider = { hardwareProfileInspector.refreshMemorySnapshot() },
                    onProgress = { progress ->
                        if (batchExportGen.isCurrent(token)) {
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
                if (batchExportGen.isCurrent(token)) {
                    effects.emit(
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
        if (!uiState.value.batchExportState.isRunning) return
        batchExportJob?.cancel()
        batchExportJob = null
        effects.tryEmit(EditorEffect.ShowMessage("Batch export cancelled"))
    }

    fun selectHistoryFilter(filter: ExportHistoryFilter) {
        stateStore.saveHistoryFilter(filter)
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

    private fun runFullResExport(safDestinationUri: Uri?) {
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        val options = uiState.value.exportOptions.sanitized()
        val graph = historyManager.state().currentGraph
        val photoUriString = photoUriProvider()
        val token = exportGen.advance()
        exportJob?.cancel()
        uiState.update {
            it.copy(
                exportState = ExportProgressState(
                    phase = ExportPhase.PREPARING,
                    statusMessage = "Preparing export…"
                )
            )
        }
        exportJob = scope.launch {
            try {
                val hw = uiState.value.hardwareProfile ?: hardwareProfileInspector.ensureProbed()
                if (!exportGen.isCurrent(token)) return@launch
                val uri = Uri.parse(photoUriString)
                val progressCallback: (ExportProgressState) -> Unit = { progress ->
                    if (exportGen.isCurrent(token)) {
                        uiState.update { it.copy(exportState = progress) }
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
                        val aiNode = graph.nodes.firstOrNull {
                            it.kind == EditNodeKind.AI_RESTORE && it.isEnabled
                        }
                        val restoreNote = if (aiNode != null && !AiRestorationParams.fromNode(aiNode).isNeutral()) {
                            val nodeParams = AiRestorationParams.fromNode(aiNode)
                            when {
                                nodeParams.engineLabel.isNotBlank() -> nodeParams.engineLabel
                                uiState.value.aiRestoreState.fallbackOrErrorMessage?.isNotBlank() == true ->
                                    uiState.value.aiRestoreState.fallbackOrErrorMessage
                                nodeParams.mode == com.example.core.ai.AiRestoreMode.DENOISE ->
                                    AiRuntimeManager.CLASSIC_MODEL_NOT_INSTALLED
                                else -> AiRuntimeManager.CLASSIC_FALLBACK_LABEL
                            }
                        } else {
                            null
                        }
                        exportHistoryRepository.recordSingleSuccess(
                            sourceUri = photoUriString,
                            sourceDisplayName = ready.displayName,
                            options = options,
                            result = exported,
                            extraDiagnosticNote = restoreNote
                        )
                        uiState.update {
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
                        effects.emit(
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
                        uiState.update {
                            it.copy(
                                exportState = ExportProgressState(
                                    phase = ExportPhase.ERROR,
                                    statusMessage = result.message,
                                    errorMessage = result.message
                                )
                            )
                        }
                        effects.emit(EditorEffect.ShowMessage(result.message))
                    }
                    AppResult.Loading -> Unit
                }
            } catch (ce: CancellationException) {
                if (exportGen.isCurrent(token)) {
                    uiState.update {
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
}
