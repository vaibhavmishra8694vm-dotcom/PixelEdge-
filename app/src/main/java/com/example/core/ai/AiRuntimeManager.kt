package com.example.core.ai

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.common.MonotonicGeneration
import com.example.core.gpu.MemoryPressureTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Runtime session handle for a loaded offline restoration model or DSP fallback kernel.
 * Must always be closed on the runtime background dispatcher.
 */
interface AiModelHandle : AutoCloseable {
    val modelId: AiModelId
    val delegate: AiDelegateType
    val residentBytes: Long
    val isHardwareAccelerated: Boolean
        get() = delegate.isHardwareAccelerated
    val isMlModel: Boolean
        get() = false
    val engineDisplayName: String
        get() = AiRuntimeManager.CLASSIC_FALLBACK_LABEL
}

/**
 * Real ML model handle driven by [AiModelManifestEntry] tensor specs.
 * Implemented by the LiteRT backend on Android and by deterministic fakes in JVM unit tests.
 */
interface TensorAiModelHandle : AiModelHandle {
    val manifestEntry: AiModelManifestEntry
    override val isMlModel: Boolean
        get() = true
    override val engineDisplayName: String
        get() = manifestEntry.displayName

    /**
     * Runs inference on a single RGB tile and returns an RGB tile of size
     * `(input.width * scale) x (input.height * scale)`, or `null` if execution fails.
     */
    fun runImageTile(input: FloatRgbImage): FloatRgbImage?

    /**
     * Runs segmentation inference on an RGB image and returns a row-major `[0, 1]` foreground
     * alpha matte resized to `input.width x input.height`, or `null` if execution fails.
     */
    fun runSegmentation(input: FloatRgbImage): FloatArray? = null
}

/**
 * Result of attempting to load a model via a specific [AiDelegateType].
 */
sealed interface AiBackendLoadResult {
    data class Loaded(val handle: AiModelHandle, val warmUpMs: Long = 0L) : AiBackendLoadResult
    data class Unavailable(val reason: String, val isAssetMissing: Boolean = false) : AiBackendLoadResult
    data class Failed(val reason: String, val isOutOfMemory: Boolean = false) : AiBackendLoadResult
}

/**
 * Pluggable offline inference backend (LiteRT GPU/CPU when `.tflite` weights are bundled,
 * or deterministic DSP fallback).
 */
interface AiInferenceBackend {
    val backendName: String

    /**
     * Checks whether the `.tflite` model binary is present in app storage/assets and returns its
     * exact byte size, or `null` if not bundled yet.
     */
    fun inspectBundledModelBytes(spec: AiModelSpec): Long?

    /**
     * Returns the parsed manifest entry for [role] if configured in `assets/models/models.json`.
     */
    fun manifestEntryForRole(role: AiModelRole): AiModelManifestEntry? = null

    /**
     * Returns the full loaded manifest, if available.
     */
    fun loadedManifest(): AiModelManifest? = null

    /**
     * Returns real installed model entries with verified disk/asset sizes for Settings & Restore UI.
     */
    fun inspectInstalledModels(): List<InstalledAiModelInfo> = emptyList()

    /**
     * Loads and warms up the model for a single delegate preference. Must never be called on Main.
     */
    suspend fun loadWithDelegate(
        spec: AiModelSpec,
        delegate: AiDelegateType
    ): AiBackendLoadResult

    /**
     * Loads a manifest-described model by [AiModelRole] (e.g., [AiModelRole.SUBJECT_SEGMENTATION]).
     */
    suspend fun loadRoleWithDelegate(
        role: AiModelRole,
        delegate: AiDelegateType
    ): AiBackendLoadResult = AiBackendLoadResult.Unavailable(
        reason = "Model role ${role.id} not available",
        isAssetMissing = true
    )
}

sealed interface AiRuntimeStatus {
    data object Idle : AiRuntimeStatus
    data class Loading(val modelId: AiModelId, val delegate: AiDelegateType) : AiRuntimeStatus
    data class Ready(
        val modelId: AiModelId,
        val activeDelegate: AiDelegateType,
        val fallbackNotice: String? = null,
        val warmUpMs: Long = 0L,
        val engineLabel: String = activeDelegate.label,
        val isMlModel: Boolean = activeDelegate != AiDelegateType.FALLBACK_DSP
    ) : AiRuntimeStatus
    data class Error(val message: String, val recoverable: Boolean = true) : AiRuntimeStatus
}

data class AiRuntimeSnapshot(
    val status: AiRuntimeStatus = AiRuntimeStatus.Idle,
    val budget: AiModelBudgetSnapshot = AiModelBudgetSnapshot(
        maxBudgetBytes = AiModelBudgetTracker.DEFAULT_MAX_MODEL_BUDGET_BYTES,
        registeredBytes = 0L,
        bundledBytes = 0L,
        loadedBytes = 0L,
        modelCount = 0
    ),
    val lastTrimEventTier: MemoryPressureTier = MemoryPressureTier.NONE,
    val thermalState: AiThermalState = AiThermalState.NOMINAL,
    val isBatterySaverActive: Boolean = false,
    val unloadCount: Int = 0,
    val modelSwitchCount: Int = 0
)

/**
 * Single-threaded, lazy, cancellation-safe offline AI runtime manager.
 *
 * Guarantees:
 * - Zero eager loading on app startup.
 * - Strict 100 MB cumulative model budget enforcement before & after loading.
 * - Strict single-active-model residency (switching modes unloads the previous model first).
 * - Ordered delegate fallback (NPU/GPU -> CPU -> deterministic DSP fallback).
 * - Immediate unload on tool exit, cancellation, or `onTrimMemory` pressure.
 */
class AiRuntimeManager(
    val budgetTracker: AiModelBudgetTracker,
    private val backend: AiInferenceBackend,
    private val preferredDelegates: List<AiDelegateType> = DEFAULT_DELEGATE_ORDER,
    private val inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val thermalStatusProvider: AiThermalStatusProvider = NominalAiThermalStatusProvider
) {
    private val sessionMutex = Mutex()
    private val stateLock = Any()
    private val lifecycleGen = MonotonicGeneration()
    private var activeHandle: AiModelHandle? = null
    private var activeHandleGen: Long = 0L
    private var unloadCount: Int = 0
    private var modelSwitchCount: Int = 0
    private var lastTrimTier: MemoryPressureTier = MemoryPressureTier.NONE
    private var unloadRequestedGen: Long = 0L

    private val _state = MutableStateFlow(
        AiRuntimeSnapshot(
            status = AiRuntimeStatus.Idle,
            budget = budgetTracker.snapshot()
        )
    )
    val state: StateFlow<AiRuntimeSnapshot> = _state.asStateFlow()

    /**
     * Ensures [modelId] is loaded lazily on the dedicated single-thread background dispatcher.
     * Reuses an already-loaded handle if compatible; falls back safely down [preferredDelegates].
     */
    suspend fun ensureLoaded(
        modelId: AiModelId = AiModelId.RESTORE_DEBLUR_DENOISE_FP16
    ): AppResult<AiModelHandle> = withContext(inferenceDispatcher) {
        val requestGen = lifecycleGen.advance()
        val result = sessionMutex.withLock {
            val (staleHandle, shouldCancel) = synchronized(stateLock) {
                val h = activeHandle
                val isHandleStale = h != null && activeHandleGen < unloadRequestedGen
                val cancelled = !lifecycleGen.isCurrent(requestGen) || unloadRequestedGen >= requestGen
                isHandleStale to cancelled
            }
            if (staleHandle) {
                releaseHandleLocked()
            }
            if (shouldCancel) {
                if (synchronized(stateLock) { activeHandle == null }) {
                    emitStatus(AiRuntimeStatus.Idle)
                }
                throw CancellationException("AI model load superseded by unload request.")
            }
            val current = synchronized(stateLock) { activeHandle }
            if (current != null && current.modelId == modelId) {
                return@withLock AppResult.Success(current)
            }
            if (current != null) {
                synchronized(stateLock) { modelSwitchCount++ }
                releaseHandleLocked()
            }

            val spec = budgetTracker.registeredSpec(modelId)
                ?: return@withLock AppResult.Error(
                    message = "Model '${modelId.displayName}' is not registered in the offline budget.",
                    reason = ErrorReason.UNKNOWN
                ).also { emitStatus(AiRuntimeStatus.Error(it.message)) }

            val bundledBytes = backend.inspectBundledModelBytes(spec)
            if (bundledBytes != null) {
                val budgetCheck = budgetTracker.recordBundledAssetBytes(modelId, bundledBytes)
                if (budgetCheck is AppResult.Error) {
                    emitStatus(AiRuntimeStatus.Error(budgetCheck.message))
                    return@withLock budgetCheck
                }
            }

            val thermalSnap = thermalStatusProvider.currentSnapshot()
            val memoryTierSnapshot = synchronized(stateLock) { lastTrimTier }
            val tuning = AiThermalPolicy.computeTuning(
                thermalSnapshot = thermalSnap,
                memoryTier = memoryTierSnapshot,
                mode = AiRestoreMode.entries.firstOrNull { it.modelId == modelId } ?: AiRestoreMode.BALANCED,
                baseDelegates = preferredDelegates
            )
            if (tuning.shouldAbortForThermalSafety) {
                val msg = tuning.thermalNotice ?: "Device too hot — AI paused for safety"
                emitStatus(AiRuntimeStatus.Error(msg, recoverable = true))
                return@withLock AppResult.Error(msg, reason = ErrorReason.IO_FAILURE)
            }
            val effectiveDelegates = if (spec.gpuOnly || !spec.supportsCpuDelegate) {
                tuning.preferredDelegates.filter { it == AiDelegateType.GPU || it == AiDelegateType.FALLBACK_DSP }
                    .ifEmpty { listOf(AiDelegateType.FALLBACK_DSP) }
            } else {
                tuning.preferredDelegates
            }

            val failureNotes = ArrayList<String>(effectiveDelegates.size)
            var assetMissing = false
            for (delegate in effectiveDelegates) {
                if (isSuperseded(requestGen)) {
                    if (synchronized(stateLock) { activeHandle == null }) {
                        emitStatus(AiRuntimeStatus.Idle)
                    }
                    throw CancellationException("AI model load superseded or cancelled.")
                }
                if (delegate == AiDelegateType.GPU && !spec.supportsGpuDelegate) continue
                if (delegate == AiDelegateType.CPU && (spec.gpuOnly || !spec.supportsCpuDelegate)) continue
                if (delegate == AiDelegateType.NPU_NNAPI && !spec.supportsNpuDelegate) continue

                emitStatus(AiRuntimeStatus.Loading(modelId, delegate))
                val loadResult = try {
                    backend.loadWithDelegate(spec, delegate)
                } catch (ce: CancellationException) {
                    if (synchronized(stateLock) { activeHandle == null }) {
                        emitStatus(AiRuntimeStatus.Idle)
                    }
                    throw ce
                } catch (oom: OutOfMemoryError) {
                    AiBackendLoadResult.Failed("Insufficient memory for ${delegate.label}", isOutOfMemory = true)
                } catch (t: Throwable) {
                    AiBackendLoadResult.Failed(t.message ?: "${delegate.label} init error")
                }

                when (loadResult) {
                    is AiBackendLoadResult.Loaded -> {
                        val residentCheck = budgetTracker.markLoaded(modelId, loadResult.handle.residentBytes)
                        if (residentCheck is AppResult.Error) {
                            runCatching { loadResult.handle.close() }
                            failureNotes.add(residentCheck.message)
                            continue
                        }
                        val attached = synchronized(stateLock) {
                            if (!lifecycleGen.isCurrent(requestGen) || unloadRequestedGen >= requestGen) {
                                false
                            } else {
                                activeHandle = loadResult.handle
                                activeHandleGen = requestGen
                                true
                            }
                        }
                        if (!attached) {
                            runCatching { loadResult.handle.close() }
                            budgetTracker.markUnloaded(modelId)
                            if (synchronized(stateLock) { activeHandle == null }) {
                                emitStatus(AiRuntimeStatus.Idle)
                            }
                            throw CancellationException("AI model load cancelled before attach.")
                        }
                        val notice = buildFallbackNotice(modelId, spec, loadResult.handle.delegate, failureNotes, assetMissing)
                        val label = if (loadResult.handle.isMlModel) {
                            loadResult.handle.engineDisplayName
                        } else {
                            notice ?: CLASSIC_FALLBACK_LABEL
                        }
                        emitStatus(
                            AiRuntimeStatus.Ready(
                                modelId = modelId,
                                activeDelegate = loadResult.handle.delegate,
                                fallbackNotice = notice,
                                warmUpMs = loadResult.warmUpMs,
                                engineLabel = label,
                                isMlModel = loadResult.handle.isMlModel
                            )
                        )
                        return@withLock AppResult.Success(loadResult.handle)
                    }
                    is AiBackendLoadResult.Unavailable -> {
                        failureNotes.add(loadResult.reason)
                        if (loadResult.isAssetMissing && delegate != AiDelegateType.FALLBACK_DSP) {
                            assetMissing = true
                            continue
                        }
                    }
                    is AiBackendLoadResult.Failed -> {
                        failureNotes.add(loadResult.reason)
                        if (loadResult.isOutOfMemory) {
                            budgetTracker.clearLoaded()
                        }
                    }
                }
            }

            if (isSuperseded(requestGen) && synchronized(stateLock) { activeHandle == null }) {
                emitStatus(AiRuntimeStatus.Idle)
                throw CancellationException("AI model load superseded by unload request.")
            }
            val errMessage = failureNotes.lastOrNull()
                ?: "No offline AI restoration engine available on this device."
            emitStatus(AiRuntimeStatus.Error(errMessage))
            AppResult.Error(errMessage, reason = ErrorReason.IO_FAILURE)
        }
        if (flushPendingUnloadIfNeeded()) {
            throw CancellationException("AI model load released due to pending unload.")
        }
        result
    }

    /**
     * Immediately unloads the active model/buffers and notifies the budget tracker.
     */
    suspend fun unload(reason: String = "tool_exit") {
        val gen = lifecycleGen.advance()
        synchronized(stateLock) {
            if (gen > unloadRequestedGen) unloadRequestedGen = gen
        }
        withContext(inferenceDispatcher) {
            sessionMutex.withLock {
                releaseHandleLocked()
                emitStatus(AiRuntimeStatus.Idle)
            }
        }
    }

    /**
     * Non-blocking synchronous release trigger used from Application `onTrimMemory`.
     */
    fun onTrimMemory(tier: MemoryPressureTier) {
        if (tier >= MemoryPressureTier.MODERATE) {
            requestImmediateRelease(newTrimTier = tier)
        } else {
            val trimSnapshot = synchronized(stateLock) {
                lastTrimTier = tier
                lastTrimTier
            }
            _state.value = _state.value.copy(
                budget = budgetTracker.snapshot(),
                lastTrimEventTier = trimSnapshot
            )
        }
    }

    /**
     * Non-blocking synchronous release trigger used from ViewModel `onCleared()` where the
     * coroutine scope is already being cancelled so suspending `unload()` might not execute.
     */
    fun releaseImmediatelyForTeardown() {
        requestImmediateRelease(newTrimTier = null)
    }

    fun currentActiveDelegate(): AiDelegateType? = synchronized(stateLock) { activeHandle?.delegate }

    fun currentThermalSnapshot(): AiDeviceThermalSnapshot = thermalStatusProvider.currentSnapshot()

    fun currentExecutionTuning(
        mode: AiRestoreMode,
        memoryTier: MemoryPressureTier = synchronized(stateLock) { lastTrimTier }
    ): AiExecutionTuning = AiThermalPolicy.computeTuning(
        thermalSnapshot = thermalStatusProvider.currentSnapshot(),
        memoryTier = memoryTier,
        mode = mode,
        baseDelegates = preferredDelegates
    )

    private fun isSuperseded(requestGen: Long): Boolean = synchronized(stateLock) {
        !lifecycleGen.isCurrent(requestGen) || unloadRequestedGen >= requestGen
    }

    private fun requestImmediateRelease(newTrimTier: MemoryPressureTier?) {
        val gen = lifecycleGen.advance()
        val trimSnapshot = synchronized(stateLock) {
            if (newTrimTier != null) lastTrimTier = newTrimTier
            if (gen > unloadRequestedGen) unloadRequestedGen = gen
            lastTrimTier
        }
        if (!sessionMutex.tryLock()) {
            // Do not report Idle or clear budget while another coroutine still holds the mutex.
            _state.value = _state.value.copy(
                budget = budgetTracker.snapshot(),
                lastTrimEventTier = trimSnapshot
            )
            return
        }
        val handleToClose: AiModelHandle? = try {
            synchronized(stateLock) {
                val h = activeHandle
                activeHandle = null
                activeHandleGen = 0L
                if (h != null) unloadCount++
                h
            }
        } finally {
            sessionMutex.unlock()
        }
        if (handleToClose != null) {
            runCatching { handleToClose.close() }
            budgetTracker.markUnloaded(handleToClose.modelId)
        } else {
            budgetTracker.clearLoaded()
        }
        emitStatus(AiRuntimeStatus.Idle)
    }

    private fun flushPendingUnloadIfNeeded(): Boolean {
        val needFlush = synchronized(stateLock) {
            activeHandle != null && activeHandleGen < unloadRequestedGen
        }
        if (!needFlush || !sessionMutex.tryLock()) return false
        val handleToClose = try {
            synchronized(stateLock) {
                if (activeHandle == null || activeHandleGen >= unloadRequestedGen) {
                    null
                } else {
                    val h = activeHandle
                    activeHandle = null
                    activeHandleGen = 0L
                    if (h != null) unloadCount++
                    h
                }
            }
        } finally {
            sessionMutex.unlock()
        }
        if (handleToClose != null) {
            runCatching { handleToClose.close() }
            budgetTracker.markUnloaded(handleToClose.modelId)
            emitStatus(AiRuntimeStatus.Idle)
            return true
        }
        return false
    }

    private fun releaseHandleLocked() {
        val handle = synchronized(stateLock) {
            val h = activeHandle
            activeHandle = null
            activeHandleGen = 0L
            if (h != null) unloadCount++
            h
        }
        if (handle != null) {
            runCatching { handle.close() }
            budgetTracker.markUnloaded(handle.modelId)
        }
    }

    fun createSubjectSegmentationRunner(): MlSubjectSegmentationRunner =
        MlSubjectSegmentationRunner(
            backend = backend,
            preferredDelegates = preferredDelegates.filter { it == AiDelegateType.GPU || it == AiDelegateType.CPU },
            inferenceDispatcher = inferenceDispatcher
        )

    fun inspectInstalledModels(): List<InstalledAiModelInfo> = backend.inspectInstalledModels()

    fun modelShaFor(modelId: AiModelId): String {
        val manifest = backend.loadedManifest() ?: return ""
        return manifest.entryForModelId(modelId)?.sha256.orEmpty()
    }

    fun currentThermalState(): AiThermalState = thermalStatusProvider.currentSnapshot().thermalState

    private fun buildFallbackNotice(
        modelId: AiModelId,
        spec: AiModelSpec,
        activeDelegate: AiDelegateType,
        failures: List<String>,
        assetMissing: Boolean
    ): String? {
        if (activeDelegate == AiDelegateType.FALLBACK_DSP) {
            return when {
                modelId == AiModelId.DENOISE_ONLY_FP16 -> CLASSIC_MODEL_NOT_INSTALLED
                assetMissing -> CLASSIC_MODEL_NOT_INSTALLED
                spec.gpuOnly -> CLASSIC_MODEL_UNAVAILABLE_ON_PHONE
                else -> CLASSIC_FALLBACK_LABEL
            }
        }
        return if (failures.isNotEmpty() && activeDelegate == AiDelegateType.CPU) {
            "Running ${modelId.displayName} on CPU fallback"
        } else {
            null
        }
    }

    private fun emitStatus(status: AiRuntimeStatus) {
        val thermal = thermalStatusProvider.currentSnapshot()
        val (trimSnap, unloadsSnap, switchesSnap) = synchronized(stateLock) {
            Triple(lastTrimTier, unloadCount, modelSwitchCount)
        }
        _state.value = AiRuntimeSnapshot(
            status = status,
            budget = budgetTracker.snapshot(),
            lastTrimEventTier = trimSnap,
            thermalState = thermal.thermalState,
            isBatterySaverActive = thermal.isBatterySaverActive,
            unloadCount = unloadsSnap,
            modelSwitchCount = switchesSnap
        )
    }

    companion object {
        const val CLASSIC_FALLBACK_LABEL = "Classic filter (AI model not available)"
        const val CLASSIC_MODEL_NOT_INSTALLED = "Classic filter (model not installed)"
        const val CLASSIC_MODEL_UNAVAILABLE_ON_PHONE = "Classic filter (model not available on this phone)"

        val DEFAULT_DELEGATE_ORDER: List<AiDelegateType> = listOf(
            AiDelegateType.GPU,
            AiDelegateType.CPU,
            AiDelegateType.FALLBACK_DSP
        )
    }
}

/**
 * Deterministic in-memory handle for the offline DSP edge-preserving restoration kernel.
 */
class DspFallbackModelHandle(
    override val modelId: AiModelId
) : AiModelHandle {
    override val delegate: AiDelegateType = AiDelegateType.FALLBACK_DSP
    override val residentBytes: Long = 0L
    override fun close() = Unit
}

/**
 * Pure-Kotlin fallback backend usable on local JVM tests and devices without bundled `.tflite` weights.
 */
class DspOnlyAiInferenceBackend : AiInferenceBackend {
    override val backendName: String = "Offline DSP Fallback"

    override fun inspectBundledModelBytes(spec: AiModelSpec): Long? = null

    override suspend fun loadWithDelegate(
        spec: AiModelSpec,
        delegate: AiDelegateType
    ): AiBackendLoadResult = when (delegate) {
        AiDelegateType.FALLBACK_DSP -> AiBackendLoadResult.Loaded(DspFallbackModelHandle(spec.id))
        else -> AiBackendLoadResult.Unavailable(
            reason = "Bundled .tflite weights not present for ${spec.id.displayName}",
            isAssetMissing = true
        )
    }
}
