package com.example.ui.editor

import android.graphics.Bitmap
import com.example.core.ai.AiDelegateType
import com.example.core.ai.AiModelId
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.core.ai.AiRuntimeManager
import com.example.core.ai.AiRuntimeStatus
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.TiledAiInferenceEngine
import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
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
 * Manages lazy offline AI model lifecycle, tiled background restoration validation passes,
 * immediate unload on tool exit/cancellation, and fallback/budget UI state synchronization.
 */
internal class EditorAiRestoreController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val proxyBitmapLeases: ResourceLeaseManager<Bitmap>,
    private val aiRuntimeManager: AiRuntimeManager,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit
) {
    private var runJob: Job? = null
    private var lifecycleJob: Job? = null
    private val runGeneration = MonotonicGeneration()

    fun startObserving() {
        scope.launch {
            aiRuntimeManager.state.collectLatest { snap ->
                val badge = when (val st = snap.status) {
                    is AiRuntimeStatus.Ready -> if (st.isMlModel) st.activeDelegate.shortBadge else "CLASSIC"
                    is AiRuntimeStatus.Loading -> st.delegate.shortBadge
                    is AiRuntimeStatus.Error -> "ERR"
                    AiRuntimeStatus.Idle -> stateStore.restoreAiRestoreEngineBadge()
                }
                val notice = when (val st = snap.status) {
                    is AiRuntimeStatus.Ready -> st.fallbackNotice ?: st.engineLabel
                    is AiRuntimeStatus.Error -> st.message
                    else -> null
                }
                val budgetLabel = snap.budget.compactLabel()
                val slotLabel = snap.budget.activeSlotLabel()
                uiState.update { state ->
                    state.copy(
                        aiRestoreState = state.aiRestoreState.copy(
                            activeDelegateBadge = badge,
                            budgetLabel = budgetLabel,
                            activeModelSlotLabel = slotLabel,
                            fallbackOrErrorMessage = if (stShowsError(snap.status)) notice else notice ?: state.aiRestoreState.fallbackOrErrorMessage,
                            isError = snap.status is AiRuntimeStatus.Error,
                            isModelLoaded = snap.status is AiRuntimeStatus.Ready
                        )
                    )
                }
            }
        }
    }

    private fun stShowsError(status: AiRuntimeStatus): Boolean = status is AiRuntimeStatus.Error

    fun onAiRestoreToolEntered() {
        val targetMode = findOrNullAiNode()
            ?.let { AiRestorationParams.fromNode(it).mode }
            ?: stateStore.restoreAiRestoreMode()
        switchActiveModelAsync(targetMode)
    }

    fun onAiRestoreToolExited() {
        cancelRunningPass(unloadAfter = true)
    }

    fun selectMode(mode: AiRestoreMode) {
        val node = findOrNullAiNode() ?: return
        val current = AiRestorationParams.fromNode(node)
        val targetStrength = if (current.strength < 0.05f) AiRestorationParams.AUTO_STRENGTH else current.strength
        val updated = AiRestorationParams.presetForMode(mode, strength = targetStrength)
        stateStore.saveAiRestoreMode(mode)
        stateStore.saveAiRestoreScaleFactor(updated.scaleFactor)
        stateStore.saveAiRestoreBlend(updated.blend)
        uiState.update { state ->
            state.copy(
                aiRestoreState = state.aiRestoreState.copy(
                    activeScaleFactor = updated.scaleFactor,
                    targetResolutionLabel = computeTargetResolutionLabel(mode)
                )
            )
        }
        commitAiParams(node.id, updated, "AI Restore: ${mode.displayName}")
        switchActiveModelAsync(mode)
    }

    private fun switchActiveModelAsync(mode: AiRestoreMode) {
        lifecycleJob?.cancel()
        lifecycleJob = scope.launch {
            when (val res = aiRuntimeManager.ensureLoaded(mode.modelId)) {
                is AppResult.Success -> {
                    val badge = if (res.data.isMlModel) res.data.delegate.shortBadge else "CLASSIC"
                    val statusLabel = if (res.data.isMlModel) res.data.engineDisplayName else AiRuntimeManager.CLASSIC_FALLBACK_LABEL
                    val budgetSnap = aiRuntimeManager.budgetTracker.snapshot()
                    stateStore.saveAiRestoreEngineBadge(badge)
                    uiState.update { state ->
                        state.copy(
                            aiRestoreState = state.aiRestoreState.copy(
                                activeDelegateBadge = badge,
                                fallbackOrErrorMessage = statusLabel,
                                isModelLoaded = true,
                                isError = false,
                                budgetLabel = budgetSnap.compactLabel(),
                                activeModelSlotLabel = budgetSnap.activeSlotLabel(),
                                activeScaleFactor = mode.scaleFactor,
                                targetResolutionLabel = computeTargetResolutionLabel(mode)
                            )
                        )
                    }
                }
                is AppResult.Error -> {
                    uiState.update { state ->
                        state.copy(
                            aiRestoreState = state.aiRestoreState.copy(
                                isError = true,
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
        commitAiParams(node.id, updated, if (updated.bypassed) "Bypass AI Restore" else "Enable AI Restore")
    }

    /**
     * Runs a structured, cancellable tiled restoration pass over a bounded proxy sample on a
     * background dispatcher, commits non-destructive [AiRestorationParams] when active, and keeps
     * live GPU preview / full-res export strictly 1:1 with zero seams or main-thread stalls.
     */
    fun runRestorationPass() {
        val node = findOrNullAiNode() ?: return
        val currentParams = AiRestorationParams.fromNode(node)
        val activeParams = if (currentParams.strength < 0.05f || currentParams.bypassed) {
            AiRestorationParams.presetForMode(currentParams.mode, AiRestorationParams.AUTO_STRENGTH)
        } else {
            currentParams
        }
        val gen = runGeneration.advance()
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
                    val msg = tuning.thermalNotice ?: "Device too hot — AI paused for safety"
                    if (runGeneration.isCurrent(gen)) {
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
                        withContext(Dispatchers.Default) {
                            downsampleToFloatRgb(bmp, sampleCap)
                        }
                    } else {
                        null
                    }
                } finally {
                    if (lease != null) proxyBitmapLeases.releaseLease(lease)
                }

                val stats = if (sampleImage != null) {
                    withContext(Dispatchers.Default) {
                        val (_, tileStats) = TiledAiInferenceEngine.executeForMode(
                            source = sampleImage,
                            params = activeParams,
                            handle = handle,
                            tileCoreSize = tuning.tileCoreSizePx,
                            haloPx = tuning.haloPx,
                            maxOutputEdgePx = MAX_UPSCALE_PROXY_EDGE_PX,
                            interTileCooldownMs = tuning.interTileCooldownMs,
                            onProgress = { done, total ->
                                if (runGeneration.isCurrent(gen)) {
                                    val frac = done.toFloat() / total.coerceAtLeast(1).toFloat()
                                    uiState.update { state ->
                                        state.copy(
                                            aiRestoreState = state.aiRestoreState.copy(
                                                progress = frac.coerceIn(0.05f, 0.98f),
                                                completedTiles = done,
                                                totalTiles = total,
                                                activeDelegateBadge = handle.delegate.shortBadge
                                            )
                                        )
                                    }
                                }
                            }
                        )
                        tileStats
                    }
                } else {
                    null
                }

                if (!runGeneration.isCurrent(gen)) return@launch

                val usedMl = stats?.usedMlModel ?: handle.isMlModel
                val badge = if (usedMl) handle.delegate.shortBadge else "CLASSIC"
                val engineLabel = stats?.engineLabel ?: handle.engineDisplayName
                commitAiParams(node.id, activeParams, "Restore (${activeParams.mode.displayName})")
                stateStore.saveAiRestoreMode(activeParams.mode)
                stateStore.saveAiRestoreScaleFactor(activeParams.scaleFactor)
                stateStore.saveAiRestoreBlend(activeParams.blend)
                stateStore.saveAiRestoreEngineBadge(badge)

                val budgetSnap = aiRuntimeManager.budgetTracker.snapshot()
                val targetRes = computeTargetResolutionLabel(activeParams.mode)
                val fallbackNote = when {
                    tuning.thermalNotice != null -> tuning.thermalNotice
                    !usedMl -> AiRuntimeManager.CLASSIC_FALLBACK_LABEL
                    else -> engineLabel
                }
                uiState.update { state ->
                    state.copy(
                        aiRestoreState = state.aiRestoreState.copy(
                            isRunning = false,
                            progress = 1f,
                            activeDelegateBadge = badge,
                            budgetLabel = budgetSnap.compactLabel(),
                            activeModelSlotLabel = budgetSnap.activeSlotLabel(),
                            activeScaleFactor = activeParams.effectiveScaleFactor(),
                            targetResolutionLabel = targetRes,
                            fallbackOrErrorMessage = fallbackNote,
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
                val tileNote = stats?.let { " (${it.processedTiles} tiles)" } ?: ""
                val resNote = targetRes?.let { " • $it" } ?: ""
                val toastEngine = if (usedMl) "$engineLabel ($badge)" else AiRuntimeManager.CLASSIC_FALLBACK_LABEL
                effects.emit(
                    EditorEffect.ShowMessage(
                        "${activeParams.mode.displayName} applied via $toastEngine$resNote$tileNote"
                    )
                )
            } catch (_: CancellationException) {
                if (runGeneration.isCurrent(gen)) {
                    uiState.update { state ->
                        state.copy(
                            aiRestoreState = state.aiRestoreState.copy(
                                isRunning = false,
                                progress = 0f,
                                fallbackOrErrorMessage = "AI Restore cancelled"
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
                                fallbackOrErrorMessage = "Low memory — released AI buffers safely"
                            )
                        )
                    }
                    effects.emit(EditorEffect.ShowMessage("Insufficient memory for AI pass; buffers released."))
                }
            } catch (t: Throwable) {
                if (runGeneration.isCurrent(gen)) {
                    val msg = t.message ?: "AI Restore failed safely"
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
                    progress = 0f
                )
            )
        }
        if (unloadAfter) {
            scope.launch {
                aiRuntimeManager.unload("tool_exit_or_cancel")
            }
        }
    }

    fun clearLowMemoryCaches() {
        cancelRunningPass(unloadAfter = true)
    }

    fun releaseOnDestroy() {
        cancelRunningPass(unloadAfter = false)
        aiRuntimeManager.releaseImmediatelyForTeardown()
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
        val srcW = ready.descriptor.width.coerceAtLeast(1)
        val srcH = ready.descriptor.height.coerceAtLeast(1)
        val maxEdge = max(srcW, srcH)
        val scale = (TiledAiInferenceEngine.MAX_UPSCALE_OUTPUT_EDGE_PX.toFloat() / maxEdge.toFloat())
            .coerceIn(1f, mode.scaleFactor.toFloat())
        val outW = (srcW * scale).toInt().coerceAtLeast(srcW)
        val outH = (srcH * scale).toInt().coerceAtLeast(srcH)
        return "${outW}×${outH}"
    }

    companion object {
        private const val MAX_ANALYSIS_EDGE_PX = 384
        private const val MAX_UPSCALE_ANALYSIS_EDGE_PX = 256
        private const val MAX_UPSCALE_PROXY_EDGE_PX = 1024
    }
}
