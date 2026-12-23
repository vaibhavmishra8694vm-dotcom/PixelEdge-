package com.example.ui.editor

import android.graphics.Bitmap
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.core.ai.AiRuntimeManager
import com.example.core.ai.AiRuntimeStatus
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.InstalledAiModelInfo
import com.example.core.ai.RestoreBenchmarkEstimator
import com.example.core.ai.RestoreCacheKey
import com.example.core.ai.RestoreDerivedAssetStore
import com.example.core.ai.RestoreMaskTileFilter
import com.example.core.ai.RestoreUpscalePolicy
import com.example.core.ai.TiledAiInferenceEngine
import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max

/**
 * Manages lazy offline AI model lifecycle, benchmark ETA confirmation, active-mask tile filtering,
 * thermal safety pausing, derived asset caching, and honest engine labels.
 */
internal class EditorAiRestoreController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val proxyBitmapLeases: ResourceLeaseManager<Bitmap>,
    private val aiRuntimeManager: AiRuntimeManager,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit,
    private val restoreAssetStore: RestoreDerivedAssetStore? = null
) {
    private var runJob: Job? = null
    private var lifecycleJob: Job? = null
    private val runGeneration = MonotonicGeneration()
    private var pendingRunSkipBenchmark: Boolean = false

    fun startObserving() {
        refreshInstalledModels()
        scope.launch {
            aiRuntimeManager.state.collectLatest { snap ->
                val badge = when (val st = snap.status) {
                    is AiRuntimeStatus.Ready -> if (st.isMlModel) st.activeDelegate.shortBadge else "CLASSIC"
                    is AiRuntimeStatus.Loading -> st.delegate.shortBadge
                    is AiRuntimeStatus.Error -> "ERR"
                    AiRuntimeStatus.Idle -> stateStore.restoreAiRestoreEngineBadge().takeIf { it != "DSP" } ?: "CLASSIC"
                }
                val usedMl = (snap.status as? AiRuntimeStatus.Ready)?.isMlModel == true
                val notice = when (val st = snap.status) {
                    is AiRuntimeStatus.Ready -> st.fallbackNotice ?: if (st.isMlModel) {
                        "AI model: ${st.engineLabel}"
                    } else {
                        st.engineLabel
                    }
                    is AiRuntimeStatus.Error -> st.message
                    else -> null
                }
                val installed = uiState.value.aiRestoreState.installedModels
                val installedSummary = formatInstalledSummary(installed)
                uiState.update { state ->
                    state.copy(
                        aiRestoreState = state.aiRestoreState.copy(
                            activeDelegateBadge = badge,
                            usedMlModel = usedMl,
                            budgetLabel = installedSummary,
                            activeModelSlotLabel = installedSummary,
                            engineDisplayLabel = if (usedMl) (snap.status as AiRuntimeStatus.Ready).engineLabel else "",
                            fallbackOrErrorMessage = if (snap.status is AiRuntimeStatus.Error) {
                                notice
                            } else {
                                notice ?: state.aiRestoreState.fallbackOrErrorMessage
                            },
                            isError = snap.status is AiRuntimeStatus.Error,
                            isModelLoaded = snap.status is AiRuntimeStatus.Ready
                        )
                    )
                }
            }
        }
    }

    private fun refreshInstalledModels() {
        scope.launch(Dispatchers.IO) {
            val models = runCatching { aiRuntimeManager.inspectInstalledModels() }.getOrDefault(emptyList())
            val summary = formatInstalledSummary(models)
            val missingCache = checkCacheMissingForActiveNode()
            uiState.update { state ->
                state.copy(
                    aiRestoreState = state.aiRestoreState.copy(
                        installedModels = models,
                        budgetLabel = summary,
                        activeModelSlotLabel = summary,
                        isCacheMissing = missingCache
                    )
                )
            }
        }
    }

    fun onAiRestoreToolEntered() {
        refreshInstalledModels()
        val node = findOrNullAiNode()
        val targetMode = node?.let { AiRestorationParams.fromNode(it).mode }
            ?: stateStore.restoreAiRestoreMode()
        val missingCache = node?.let { isCacheMissingForNode(it) } ?: false
        uiState.update { state ->
            state.copy(
                aiRestoreState = state.aiRestoreState.copy(
                    isCacheMissing = missingCache,
                    targetResolutionLabel = computeTargetResolutionLabel(targetMode),
                    isUpscaleCappedTo24Mp = isUpscaleCapped(targetMode)
                )
            )
        }
        switchActiveModelAsync(targetMode)
    }

    fun onAiRestoreToolExited() {
        pendingRunSkipBenchmark = false
        uiState.update { state ->
            state.copy(aiRestoreState = state.aiRestoreState.copy(pendingBenchmarkEtaText = null))
        }
        cancelRunningPass(unloadAfter = true)
    }

    fun selectMode(mode: AiRestoreMode) {
        val node = findOrNullAiNode() ?: return
        val current = AiRestorationParams.fromNode(node)
        val targetStrength = if (current.strength < 0.05f) AiRestorationParams.AUTO_STRENGTH else current.strength
        val updated = AiRestorationParams.presetForMode(mode, strength = targetStrength).copy(
            assetKey = "",
            modelSha256 = "",
            engineLabel = "",
            usedMlModel = false
        )
        stateStore.saveAiRestoreMode(mode)
        stateStore.saveAiRestoreScaleFactor(updated.scaleFactor)
        stateStore.saveAiRestoreBlend(updated.blend)
        uiState.update { state ->
            state.copy(
                aiRestoreState = state.aiRestoreState.copy(
                    activeScaleFactor = updated.scaleFactor,
                    targetResolutionLabel = computeTargetResolutionLabel(mode),
                    isUpscaleCappedTo24Mp = isUpscaleCapped(mode),
                    isCacheMissing = false,
                    isThermalPaused = false,
                    pendingBenchmarkEtaText = null
                )
            )
        }
        commitAiParams(node.id, updated, "Restore: ${mode.displayName}")
        switchActiveModelAsync(mode)
    }

    private fun switchActiveModelAsync(mode: AiRestoreMode) {
        lifecycleJob?.cancel()
        lifecycleJob = scope.launch {
            when (val res = aiRuntimeManager.ensureLoaded(mode.modelId)) {
                is AppResult.Success -> {
                    val usedMl = res.data.isMlModel
                    val badge = if (usedMl) res.data.delegate.shortBadge else "CLASSIC"
                    val statusLabel = if (usedMl) {
                        "AI model: ${res.data.engineDisplayName}"
                    } else {
                        aiRuntimeManager.state.value.status.let { st ->
                            (st as? AiRuntimeStatus.Ready)?.fallbackNotice
                                ?: honestFallbackForMode(mode)
                        }
                    }
                    stateStore.saveAiRestoreEngineBadge(badge)
                    val summary = formatInstalledSummary(uiState.value.aiRestoreState.installedModels)
                    uiState.update { state ->
                        state.copy(
                            aiRestoreState = state.aiRestoreState.copy(
                                activeDelegateBadge = badge,
                                usedMlModel = usedMl,
                                engineDisplayLabel = if (usedMl) res.data.engineDisplayName else "",
                                fallbackOrErrorMessage = statusLabel,
                                isModelLoaded = true,
                                isError = false,
                                budgetLabel = summary,
                                activeModelSlotLabel = summary,
                                activeScaleFactor = mode.scaleFactor,
                                targetResolutionLabel = computeTargetResolutionLabel(mode),
                                isUpscaleCappedTo24Mp = isUpscaleCapped(mode)
                            )
                        )
                    }
                }
                is AppResult.Error -> {
                    uiState.update { state ->
                        state.copy(
                            aiRestoreState = state.aiRestoreState.copy(
                                isError = true,
                                usedMlModel = false,
                                fallbackOrErrorMessage = res.message,
                                isModelLoaded = false
                            )
                        )
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun toggleBypass() {
        val node = findOrNullAiNode() ?: return
        val current = AiRestorationParams.fromNode(node)
        val updated = current.copy(bypassed = !current.bypassed)
        commitAiParams(node.id, updated, if (updated.bypassed) "Bypass Restore" else "Enable Restore")
    }

    fun confirmPendingRestoreRun() {
        uiState.update { state ->
            state.copy(aiRestoreState = state.aiRestoreState.copy(pendingBenchmarkEtaText = null))
        }
        pendingRunSkipBenchmark = true
        runRestorationPass(skipBenchmarkPrompt = true)
    }

    fun dismissPendingRestoreRun() {
        pendingRunSkipBenchmark = false
        uiState.update { state ->
            state.copy(
                aiRestoreState = state.aiRestoreState.copy(
                    pendingBenchmarkEtaText = null,
                    isRunning = false,
                    progress = 0f
                )
            )
        }
    }

    fun runRestorationPass(skipBenchmarkPrompt: Boolean = false) {
        val node = findOrNullAiNode() ?: return
        val currentParams = AiRestorationParams.fromNode(node)
        val activeParams = if (currentParams.strength < 0.05f || currentParams.bypassed) {
            AiRestorationParams.presetForMode(currentParams.mode, AiRestorationParams.AUTO_STRENGTH)
        } else {
            currentParams
        }
        val gen = runGeneration.advance()
        val bypassPrompt = skipBenchmarkPrompt || pendingRunSkipBenchmark
        pendingRunSkipBenchmark = false
        runJob?.cancel()
        runJob = scope.launch {
            uiState.update { state ->
                state.copy(
                    aiRestoreState = state.aiRestoreState.copy(
                        isRunning = true,
                        progress = 0.05f,
                        completedTiles = 0,
                        totalTiles = 0,
                        isError = false,
                        isThermalPaused = false,
                        isCacheMissing = false,
                        pendingBenchmarkEtaText = null,
                        fallbackOrErrorMessage = null
                    )
                )
            }
            try {
                val handleResult = aiRuntimeManager.ensureLoaded(activeParams.mode.modelId)
                val handle = when (handleResult) {
                    is AppResult.Success -> handleResult.data
                    is AppResult.Error -> {
                        if (runGeneration.isCurrent(gen)) {
                            uiState.update { state ->
                                state.copy(
                                    aiRestoreState = state.aiRestoreState.copy(
                                        isRunning = false,
                                        progress = 0f,
                                        isError = true,
                                        fallbackOrErrorMessage = handleResult.message
                                    )
                                )
                            }
                            effects.emit(EditorEffect.ShowMessage(handleResult.message))
                        }
                        return@launch
                    }
                    AppResult.Loading -> return@launch
                }

                val tuning = aiRuntimeManager.currentExecutionTuning(activeParams.mode)
                if (tuning.shouldAbortForThermalSafety) {
                    val msg = tuning.thermalNotice ?: "Device is getting hot — paused Restore to protect your phone."
                    if (runGeneration.isCurrent(gen)) {
                        uiState.update { state ->
                            state.copy(
                                aiRestoreState = state.aiRestoreState.copy(
                                    isRunning = false,
                                    progress = 0f,
                                    isThermalPaused = true,
                                    isError = true,
                                    fallbackOrErrorMessage = msg
                                )
                            )
                        }
                        effects.emit(EditorEffect.ShowMessage(msg))
                    }
                    return@launch
                }

                val sampleCap = if (activeParams.mode.scaleFactor >= 4) {
                    MAX_UPSCALE_ANALYSIS_EDGE_PX
                } else {
                    MAX_ANALYSIS_EDGE_PX
                }
                val lease = proxyBitmapLeases.acquireLease()
                val sampleImage = try {
                    val bmp = lease?.value
                    if (bmp != null && !bmp.isRecycled) {
                        withContext(Dispatchers.Default) { downsampleToFloatRgb(bmp, sampleCap) }
                    } else {
                        null
                    }
                } finally {
                    if (lease != null) proxyBitmapLeases.releaseLease(lease)
                }

                val maskBounds = RestoreMaskTileFilter.computeActiveBounds(node.effectiveMaskStack())
                val maskPredicate = sampleImage?.let {
                    RestoreMaskTileFilter.predicateForBounds(maskBounds, it.width, it.height)
                }

                // Benchmark first tile before a long multi-tile pass and ask to continue if ETA is high.
                if (sampleImage != null && !bypassPrompt) {
                    val plannedTiles = TiledAiInferenceEngine.planTiles(
                        imageWidth = sampleImage.width,
                        imageHeight = sampleImage.height,
                        tileCoreSize = tuning.tileCoreSizePx,
                        haloPx = tuning.haloPx
                    )
                    val tilesToProcess = if (maskPredicate != null) {
                        plannedTiles.count { maskPredicate(it) }
                    } else {
                        plannedTiles.size
                    }
                    if (tilesToProcess > 1) {
                        val oneTileMs = withContext(Dispatchers.Default) {
                            TiledAiInferenceEngine.benchmarkSingleTile(
                                source = sampleImage,
                                params = activeParams,
                                handle = handle,
                                tileCoreSize = tuning.tileCoreSizePx,
                                haloPx = tuning.haloPx
                            )
                        }
                        val etaMs = RestoreBenchmarkEstimator.estimateDurationMs(
                            singleTileMs = oneTileMs,
                            totalTilesToRun = tilesToProcess,
                            interTileCooldownMs = tuning.interTileCooldownMs
                        )
                        if (RestoreBenchmarkEstimator.shouldPromptForBenchmark(etaMs, tilesToProcess)) {
                            if (runGeneration.isCurrent(gen)) {
                                uiState.update { state ->
                                    state.copy(
                                        aiRestoreState = state.aiRestoreState.copy(
                                            isRunning = false,
                                            progress = 0f,
                                            pendingBenchmarkEtaText = RestoreBenchmarkEstimator.formatEtaPrompt(etaMs)
                                        )
                                    )
                                }
                            }
                            return@launch
                        }
                    }
                }

                val runResult = if (sampleImage != null) {
                    withContext(Dispatchers.Default) {
                        TiledAiInferenceEngine.executeForMode(
                            source = sampleImage,
                            params = activeParams,
                            handle = handle,
                            tileCoreSize = tuning.tileCoreSizePx,
                            haloPx = tuning.haloPx,
                            maxOutputEdgePx = MAX_UPSCALE_PROXY_EDGE_PX,
                            interTileCooldownMs = tuning.interTileCooldownMs,
                            tileMaskPredicate = maskPredicate,
                            thermalCheckProvider = { aiRuntimeManager.currentThermalState() },
                            onProgress = { done, total ->
                                if (runGeneration.isCurrent(gen)) {
                                    val frac = done.toFloat() / total.coerceAtLeast(1).toFloat()
                                    uiState.update { state ->
                                        state.copy(
                                            aiRestoreState = state.aiRestoreState.copy(
                                                progress = frac.coerceIn(0.05f, 0.98f),
                                                completedTiles = done,
                                                totalTiles = total,
                                                activeDelegateBadge = if (handle.isMlModel) handle.delegate.shortBadge else "CLASSIC"
                                            )
                                        )
                                    }
                                }
                            }
                        )
                    }
                } else {
                    null
                }

                if (!runGeneration.isCurrent(gen)) return@launch

                val outputImage = runResult?.first
                val stats = runResult?.second
                if (stats?.abortedForThermal == true) {
                    val msg = stats.thermalNotice ?: "Device is getting hot — stopped Restore to protect your phone."
                    uiState.update { state ->
                        state.copy(
                            aiRestoreState = state.aiRestoreState.copy(
                                isRunning = false,
                                progress = 0f,
                                isThermalPaused = true,
                                isError = true,
                                fallbackOrErrorMessage = msg
                            )
                        )
                    }
                    effects.emit(EditorEffect.ShowMessage(msg))
                    return@launch
                }

                val usedMl = stats?.usedMlModel ?: handle.isMlModel
                val badge = if (usedMl) handle.delegate.shortBadge else "CLASSIC"
                val modelSha = aiRuntimeManager.modelShaFor(activeParams.mode.modelId)
                val engineLabel = if (usedMl) {
                    "AI model: ${stats?.engineLabel ?: handle.engineDisplayName}"
                } else {
                    (aiRuntimeManager.state.value.status as? AiRuntimeStatus.Ready)?.fallbackNotice
                        ?: honestFallbackForMode(activeParams.mode)
                }

                var storedAssetKey = ""
                if (outputImage != null && restoreAssetStore != null) {
                    val ready = uiState.value.canvasState as? EditorCanvasState.Ready
                    val srcFingerprint = "${uiState.value.uriString}:${ready?.descriptor?.width ?: 0}x${ready?.descriptor?.height ?: 0}"
                    val maskHash = RestoreCacheKey.hashMaskStack(node.effectiveMaskStack())
                    val cacheKey = RestoreCacheKey.compute(
                        sourceFingerprint = srcFingerprint,
                        modelSha256 = modelSha,
                        mode = activeParams.mode,
                        scaleFactor = activeParams.effectiveScaleFactor(),
                        maskHash = maskHash
                    )
                    withContext(Dispatchers.IO) {
                        restoreAssetStore.writeImage(
                            key = cacheKey,
                            image = outputImage,
                            scaleFactor = activeParams.effectiveScaleFactor(),
                            usedMlModel = usedMl,
                            engineLabel = engineLabel
                        ).onSuccess { storedAssetKey = cacheKey }
                    }
                }

                val committedParams = activeParams.copy(
                    assetKey = storedAssetKey,
                    modelSha256 = modelSha,
                    engineLabel = engineLabel,
                    usedMlModel = usedMl
                )
                commitAiParams(node.id, committedParams, "Restore (${activeParams.mode.displayName})")
                stateStore.saveAiRestoreMode(activeParams.mode)
                stateStore.saveAiRestoreScaleFactor(activeParams.scaleFactor)
                stateStore.saveAiRestoreBlend(activeParams.blend)
                stateStore.saveAiRestoreEngineBadge(badge)

                val targetRes = computeTargetResolutionLabel(activeParams.mode)
                val summary = formatInstalledSummary(uiState.value.aiRestoreState.installedModels)
                val statusNote = tuning.thermalNotice ?: engineLabel
                uiState.update { state ->
                    state.copy(
                        aiRestoreState = state.aiRestoreState.copy(
                            isRunning = false,
                            progress = 1f,
                            usedMlModel = usedMl,
                            engineDisplayLabel = if (usedMl) (stats?.engineLabel ?: handle.engineDisplayName) else "",
                            activeDelegateBadge = badge,
                            budgetLabel = summary,
                            activeModelSlotLabel = summary,
                            activeScaleFactor = activeParams.effectiveScaleFactor(),
                            targetResolutionLabel = targetRes,
                            isUpscaleCappedTo24Mp = isUpscaleCapped(activeParams.mode),
                            isCacheMissing = false,
                            isThermalPaused = false,
                            fallbackOrErrorMessage = statusNote,
                            isError = false,
                            lastSummary = String.format(
                                Locale.US,
                                "%s %d%%",
                                activeParams.mode.displayName,
                                (activeParams.effectiveBlend() * 100f).toInt()
                            )
                        )
                    )
                }
                val tileNote = stats?.let {
                    if (it.skippedTiles > 0) " (${it.processedTiles}/${it.totalTiles} masked tiles)"
                    else " (${it.processedTiles} tiles)"
                } ?: ""
                val resNote = targetRes?.let { " • $it" } ?: ""
                effects.emit(
                    EditorEffect.ShowMessage(
                        "${activeParams.mode.displayName} applied via $engineLabel$resNote$tileNote"
                    )
                )
            } catch (_: CancellationException) {
                if (runGeneration.isCurrent(gen)) {
                    uiState.update { state ->
                        state.copy(
                            aiRestoreState = state.aiRestoreState.copy(
                                isRunning = false,
                                progress = 0f,
                                fallbackOrErrorMessage = "Restore cancelled"
                            )
                        )
                    }
                }
            } catch (oom: OutOfMemoryError) {
                aiRuntimeManager.unload("oom_recovery")
                if (runGeneration.isCurrent(gen)) {
                    uiState.update { state ->
                        state.copy(
                            aiRestoreState = state.aiRestoreState.copy(
                                isRunning = false,
                                progress = 0f,
                                isError = true,
                                isModelLoaded = false,
                                usedMlModel = false,
                                fallbackOrErrorMessage = "Low memory — released AI buffers safely"
                            )
                        )
                    }
                    effects.emit(EditorEffect.ShowMessage("Insufficient memory for Restore; buffers released."))
                }
            } catch (t: Throwable) {
                if (runGeneration.isCurrent(gen)) {
                    val msg = t.message ?: "Restore failed safely"
                    uiState.update { state ->
                        state.copy(
                            aiRestoreState = state.aiRestoreState.copy(
                                isRunning = false,
                                progress = 0f,
                                isError = true,
                                fallbackOrErrorMessage = msg
                            )
                        )
                    }
                    effects.emit(EditorEffect.ShowMessage(msg))
                }
            }
        }
    }

    fun cancelRunningPass(unloadAfter: Boolean = false) {
        runGeneration.advance()
        runJob?.cancel()
        runJob = null
        lifecycleJob?.cancel()
        lifecycleJob = null
        uiState.update { state ->
            state.copy(
                aiRestoreState = state.aiRestoreState.copy(
                    isRunning = false,
                    progress = 0f,
                    pendingBenchmarkEtaText = null
                )
            )
        }
        if (unloadAfter) {
            scope.launch { aiRuntimeManager.unload("tool_exit_or_cancel") }
        }
    }

    fun clearLowMemoryCaches() {
        cancelRunningPass(unloadAfter = true)
    }

    fun releaseOnDestroy() {
        cancelRunningPass(unloadAfter = false)
        aiRuntimeManager.releaseImmediatelyForTeardown()
    }

    private fun checkCacheMissingForActiveNode(): Boolean {
        val node = findOrNullAiNode() ?: return false
        return isCacheMissingForNode(node)
    }

    private fun isCacheMissingForNode(node: com.example.core.graph.EditNode): Boolean {
        val store = restoreAssetStore ?: return false
        val params = AiRestorationParams.fromNode(node)
        if (params.assetKey.isBlank() || params.isNeutral()) return false
        return !store.exists(params.assetKey)
    }

    private fun honestFallbackForMode(mode: AiRestoreMode): String = when (mode) {
        AiRestoreMode.DENOISE -> AiRuntimeManager.CLASSIC_MODEL_NOT_INSTALLED
        AiRestoreMode.DEBLUR, AiRestoreMode.BALANCED -> AiRuntimeManager.CLASSIC_MODEL_UNAVAILABLE_ON_PHONE
        else -> AiRuntimeManager.CLASSIC_FALLBACK_LABEL
    }

    private fun formatInstalledSummary(models: List<InstalledAiModelInfo>): String {
        val restoreModels = models.filter { it.isInstalled && it.role != com.example.core.ai.AiModelRole.SUBJECT_SEGMENTATION }
        if (restoreModels.isEmpty()) return ""
        return restoreModels.joinToString(" • ") { m ->
            if (m.sizeMbLabel.isNotBlank()) "${m.displayName} (${m.sizeMbLabel})" else m.displayName
        }
    }

    private fun findOrNullAiNode() = historyManager.state().currentGraph.let { graph ->
        val selected = uiState.value.selectedNodeId?.let { graph.findNode(it) }
        if (selected?.kind == EditNodeKind.AI_RESTORE) selected
        else graph.nodes.firstOrNull { it.kind == EditNodeKind.AI_RESTORE }
    }

    private fun commitAiParams(nodeId: EditNodeId, params: AiRestorationParams, label: String) {
        val current = historyManager.state().currentGraph
        val next = current.updateNode(nodeId) { node ->
            val merged = node.parameters.toMutableMap().apply {
                putAll(params.toNodeParameters())
            }
            node.copy(isEnabled = true, parameters = merged)
        }
        if (next != current) {
            historyManager.commit(next, actionLabel = label)
            syncHistoryToUiState(true)
        }
    }

    private fun downsampleToFloatRgb(source: Bitmap, maxEdge: Int): FloatRgbImage {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val scale = maxEdge.toFloat() / max(srcW, srcH).toFloat()
        val dstW = if (scale < 1f) (srcW * scale).toInt().coerceAtLeast(16) else srcW
        val dstH = if (scale < 1f) (srcH * scale).toInt().coerceAtLeast(16) else srcH

        val targetBitmap = if (dstW != srcW || dstH != srcH) {
            Bitmap.createScaledBitmap(source, dstW, dstH, true)
        } else {
            source
        }
        return try {
            val count = dstW * dstH
            val argb = IntArray(count)
            targetBitmap.getPixels(argb, 0, dstW, 0, 0, dstW, dstH)
            val rgb = FloatArray(count * 3)
            val inv255 = 1f / 255f
            for (i in 0 until count) {
                val px = argb[i]
                val o = i * 3
                rgb[o] = ((px shr 16) and 0xFF) * inv255
                rgb[o + 1] = ((px shr 8) and 0xFF) * inv255
                rgb[o + 2] = (px and 0xFF) * inv255
            }
            FloatRgbImage(dstW, dstH, rgb)
        } finally {
            if (targetBitmap !== source && !targetBitmap.isRecycled) {
                runCatching { targetBitmap.recycle() }
            }
        }
    }

    private fun computeTargetResolutionLabel(mode: AiRestoreMode): String? {
        if (!mode.isUpscale) return null
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return "${mode.scaleFactor}x"
        val plan = RestoreUpscalePolicy.computePlan(
            sourceWidth = ready.descriptor.width,
            sourceHeight = ready.descriptor.height,
            requestedScale = mode.scaleFactor
        )
        return if (plan.wasCapped) {
            "${plan.resolutionLabel} (${plan.effectiveScaleLabel} max)"
        } else {
            plan.resolutionLabel
        }
    }

    private fun isUpscaleCapped(mode: AiRestoreMode): Boolean {
        if (!mode.isUpscale) return false
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return false
        return RestoreUpscalePolicy.computePlan(
            sourceWidth = ready.descriptor.width,
            sourceHeight = ready.descriptor.height,
            requestedScale = mode.scaleFactor
        ).wasCapped
    }

    companion object {
        private const val MAX_ANALYSIS_EDGE_PX = 384
        private const val MAX_UPSCALE_ANALYSIS_EDGE_PX = 256
        private const val MAX_UPSCALE_PROXY_EDGE_PX = 1024
    }
}
