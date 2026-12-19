package com.example.ui.editor

import android.graphics.Bitmap
import android.net.Uri
import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.gpu.MemoryPressureTier
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.DraftRecoveryEngine
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.imaging.AutoToneAnalyzer
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.PyramidProxyGenerator
import com.example.core.ml.HardwareProfileInspector
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Manages asynchronous preview/RAW session loading, draft recovery coordination, histogram/WB
 * baseline analysis, and low-memory cache trimming for [EditorViewModel].
 */
internal class EditorPreviewLoader(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val proxyBitmapLeases: ResourceLeaseManager<Bitmap>,
    private val pyramidProxyGenerator: PyramidProxyGenerator,
    private val mediaRepository: MediaRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val hardwareProfileInspector: HardwareProfileInspector,
    private val toolController: EditorToolController,
    private val maskController: EditorMaskController,
    private val projectController: EditorProjectController,
    private val exportController: EditorExportController,
    private val aiRestoreController: EditorAiRestoreController,
    private val photoUriProvider: () -> String,
    private val hadSavedGraphOnInit: Boolean,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit
) {

    private val previewLoadGen = MonotonicGeneration()
    private var loadPreviewJob: Job? = null

    fun observeHardwareAndMemory(memoryPressureEvents: SharedFlow<Int>) {
        scope.launch {
            hardwareProfileInspector.profile.collectLatest { profile ->
                uiState.update { it.copy(hardwareProfile = profile) }
            }
        }
        scope.launch {
            memoryPressureEvents.collectLatest { level ->
                val tier = MemoryPressureTier.fromTrimLevel(level)
                if (tier >= MemoryPressureTier.LOW_MEMORY) {
                    maskController.clearSegmentationCaches()
                    toolController.clearLowMemoryCaches(includeCritical = tier == MemoryPressureTier.CRITICAL)
                    aiRestoreController.clearLowMemoryCaches()
                }
                if (tier == MemoryPressureTier.CRITICAL) {
                    projectController.clearExifCache()
                }
                val profile = hardwareProfileInspector.refreshMemorySnapshot()
                val updatedBudget = TilePyramidScheduler.computeBudget(profile, tier)
                uiState.update { state ->
                    val nextCanvas = when (val c = state.canvasState) {
                        is EditorCanvasState.Ready -> c.copy(budget = updatedBudget)
                        else -> c
                    }
                    state.copy(
                        hardwareProfile = profile,
                        canvasState = nextCanvas
                    )
                }
            }
        }
    }

    fun loadFullResolutionPreview() {
        val photoUriString = photoUriProvider()
        if (photoUriString.isBlank()) {
            uiState.update { it.copy(canvasState = EditorCanvasState.Error("No image URI was provided.")) }
            return
        }

        val loadToken = previewLoadGen.advance()
        loadPreviewJob?.cancel()
        maskController.cancelJobs()
        toolController.cancelJobs()
        exportController.cancelSingleExportJob()

        loadPreviewJob = scope.launch {
            uiState.update {
                it.copy(
                    canvasState = EditorCanvasState.Loading,
                    lumaHistogram = emptyList(),
                    isGeneratingSmartMask = false,
                    rawDecodeProgress = null
                )
            }
            toolController.clearAllCaches()
            maskController.clearSegmentationCaches()
            projectController.clearExifCache()
            proxyBitmapLeases.retireAll()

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
                uiState.update {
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
            uiState.update { it.copy(isDraftPinned = persistedDraft != null) }
            syncHistoryToUiState(false)

            val resolvedMeta = mediaRepository.resolveExternalUri(uri)
            if (!previewLoadGen.isCurrent(loadToken)) return@launch
            val displayName = when (resolvedMeta) {
                is AppResult.Success -> resolvedMeta.data.displayName
                is AppResult.Error -> {
                    uiState.update { it.copy(canvasState = EditorCanvasState.Error(resolvedMeta.message)) }
                    return@launch
                }
                AppResult.Loading -> "Image"
            }

            val budget = TilePyramidScheduler.computeBudget(hw)
            when (
                val sessionResult = pyramidProxyGenerator.prepareStudioSession(
                    uri = uri,
                    budget = budget,
                    onRawProgress = { progress ->
                        if (previewLoadGen.isCurrent(loadToken)) {
                            uiState.update { it.copy(rawDecodeProgress = progress) }
                        }
                    }
                )
            ) {
                is AppResult.Success -> {
                    val session = sessionResult.data
                    if (!previewLoadGen.isCurrent(loadToken)) {
                        recycleBitmapSafely(session.proxyBitmap)
                        return@launch
                    }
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
                    toolController.updateBaselineAnalysis(histogram, wbSuggestion)
                    val normalizedBins = histogram.normalizedBins(64).toList()
                    val currentGraph = historyManager.state().currentGraph
                    uiState.update {
                        it.copy(
                            hardwareProfile = hw,
                            lumaHistogram = normalizedBins,
                            rawDecodeProgress = null,
                            canvasState = EditorCanvasState.Ready(
                                bitmap = session.proxyBitmap,
                                descriptor = session.descriptor,
                                colorTransform = session.colorTransform,
                                pyramidPlan = session.pyramidPlan,
                                tileGridPlan = session.tileGridPlan,
                                budget = session.budget,
                                displayName = displayName,
                                graph = currentGraph,
                                linearRgba16F = session.linearRgba16F
                            )
                        )
                    }
                    if (recoveryResolution.shouldFlushToRoomImmediately) {
                        projectController.markPendingAutoSave()
                        projectController.flushPendingDraftSave()
                    }
                    maskController.hydratePendingSubjectMasksIfNeeded()
                }
                is AppResult.Error -> {
                    if (previewLoadGen.isCurrent(loadToken)) {
                        uiState.update {
                            it.copy(
                                rawDecodeProgress = null,
                                canvasState = EditorCanvasState.Error(sessionResult.message)
                            )
                        }
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun cancelAndInvalidate() {
        previewLoadGen.advance()
        loadPreviewJob?.cancel()
    }

    private fun recycleBitmapSafely(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) runCatching { bitmap.recycle() }
    }
}
