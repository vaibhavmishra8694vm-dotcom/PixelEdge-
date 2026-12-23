package com.example

import com.example.core.ai.AiBackendLoadResult
import com.example.core.ai.AiDelegateType
import com.example.core.ai.AiDeviceThermalSnapshot
import com.example.core.ai.AiInferenceBackend
import com.example.core.ai.AiModelBudgetTracker
import com.example.core.ai.AiModelHandle
import com.example.core.ai.AiModelId
import com.example.core.ai.AiModelRegistry
import com.example.core.ai.AiModelSpec
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.core.ai.AiRuntimeManager
import com.example.core.ai.AiRuntimeStatus
import com.example.core.ai.AiThermalPolicy
import com.example.core.ai.AiThermalState
import com.example.core.ai.AiThermalStatusProvider
import com.example.core.ai.DspFallbackModelHandle
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.TiledAiInferenceEngine
import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.gpu.MemoryPressureTier
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportScaleMode
import com.example.ui.editor.EditorGraphMutations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Phase10ThermalParityAndCloseoutTest {

    @Test
    fun thermalPolicy_mapsAndroidStatesTunesTilesCooldownsAndDelegateOrder() {
        assertEquals(AiThermalState.NOMINAL, AiThermalState.fromAndroidThermalStatus(0))
        assertEquals(AiThermalState.FAIR, AiThermalState.fromAndroidThermalStatus(1))
        assertEquals(AiThermalState.MODERATE, AiThermalState.fromAndroidThermalStatus(2))
        assertEquals(AiThermalState.SEVERE, AiThermalState.fromAndroidThermalStatus(3))
        assertEquals(AiThermalState.CRITICAL, AiThermalState.fromAndroidThermalStatus(4))
        assertEquals(AiThermalState.CRITICAL, AiThermalState.fromAndroidThermalStatus(6))

        val nominal = AiThermalPolicy.computeTuning(
            thermalSnapshot = AiDeviceThermalSnapshot(AiThermalState.NOMINAL, isBatterySaverActive = false),
            memoryTier = MemoryPressureTier.NONE,
            mode = AiRestoreMode.BALANCED
        )
        assertFalse(nominal.shouldAbortForThermalSafety)
        assertEquals(0L, nominal.interTileCooldownMs)
        assertEquals(AiDelegateType.GPU, nominal.preferredDelegates.first())
        assertTrue(nominal.haloPx >= AiThermalPolicy.MIN_SAFE_HALO_PX)

        val batterySaver = AiThermalPolicy.computeTuning(
            thermalSnapshot = AiDeviceThermalSnapshot(AiThermalState.NOMINAL, isBatterySaverActive = true),
            memoryTier = MemoryPressureTier.NONE,
            mode = AiRestoreMode.UPSCALE_4X
        )
        assertTrue(batterySaver.tileCoreSizePx < nominal.tileCoreSizePx)
        assertTrue(batterySaver.interTileCooldownMs > 0L)
        assertEquals(AiDelegateType.CPU, batterySaver.preferredDelegates.first())
        assertNotNull(batterySaver.thermalNotice)

        val moderate = AiThermalPolicy.computeTuning(
            thermalSnapshot = AiDeviceThermalSnapshot(AiThermalState.MODERATE, isBatterySaverActive = false),
            memoryTier = MemoryPressureTier.NONE,
            mode = AiRestoreMode.UPSCALE_2X
        )
        assertTrue(moderate.tileCoreSizePx <= 128)
        assertTrue(moderate.haloPx >= AiThermalPolicy.MIN_SAFE_HALO_PX)
        assertTrue(moderate.interTileCooldownMs >= 16L)
        assertEquals(AiDelegateType.CPU, moderate.preferredDelegates.first())

        val severe = AiThermalPolicy.computeTuning(
            thermalSnapshot = AiDeviceThermalSnapshot(AiThermalState.SEVERE, isBatterySaverActive = false),
            memoryTier = MemoryPressureTier.LOW_MEMORY,
            mode = AiRestoreMode.FACE_RESTORE
        )
        assertEquals(96, severe.tileCoreSizePx)
        assertEquals(AiThermalPolicy.MIN_SAFE_HALO_PX, severe.haloPx)
        assertTrue(severe.interTileCooldownMs >= 40L)
        assertEquals(AiDelegateType.CPU, severe.preferredDelegates[0])
        assertEquals(AiDelegateType.FALLBACK_DSP, severe.preferredDelegates[1])

        val critical = AiThermalPolicy.computeTuning(
            thermalSnapshot = AiDeviceThermalSnapshot(AiThermalState.CRITICAL, isBatterySaverActive = true),
            memoryTier = MemoryPressureTier.CRITICAL,
            mode = AiRestoreMode.UPSCALE_4X
        )
        assertTrue(critical.shouldAbortForThermalSafety)
        assertEquals(listOf(AiDelegateType.FALLBACK_DSP), critical.preferredDelegates)

        // Export cooldown helper
        assertEquals(
            0L,
            AiThermalPolicy.computeExportInterTileCooldownMs(
                AiDeviceThermalSnapshot(AiThermalState.NOMINAL, false),
                MemoryPressureTier.NONE,
                hasActiveAiUpscaleOrRestore = false
            )
        )
        assertTrue(
            AiThermalPolicy.computeExportInterTileCooldownMs(
                AiDeviceThermalSnapshot(AiThermalState.MODERATE, true),
                MemoryPressureTier.NONE,
                hasActiveAiUpscaleOrRestore = true
            ) > 0L
        )
    }

    @Test
    fun runtimeManager_downgradesDelegateWhenWarmAbortsWhenCriticalAndReleasesSynchronously() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tracker = AiModelRegistry.createDefaultBudgetTracker()
        var currentSnapshot = AiDeviceThermalSnapshot(AiThermalState.MODERATE, isBatterySaverActive = true)
        val attempted = mutableListOf<AiDelegateType>()
        var closeCount = 0

        val thermalProvider = object : AiThermalStatusProvider {
            override fun currentSnapshot(): AiDeviceThermalSnapshot = currentSnapshot
        }
        val fakeBackend = object : AiInferenceBackend {
            override val backendName: String = "ThermalFake"
            override fun inspectBundledModelBytes(spec: AiModelSpec): Long = 8L * AiModelBudgetTracker.BYTES_PER_MB
            override suspend fun loadWithDelegate(
                spec: AiModelSpec,
                delegate: AiDelegateType
            ): AiBackendLoadResult {
                attempted.add(delegate)
                val loadedDelegate = delegate
                return AiBackendLoadResult.Loaded(
                    handle = object : AiModelHandle {
                        override val modelId: AiModelId = spec.id
                        override val delegate: AiDelegateType = loadedDelegate
                        override val residentBytes: Long = 8L * AiModelBudgetTracker.BYTES_PER_MB
                        override fun close() {
                            closeCount++
                        }
                    }
                )
            }
        }

        val manager = AiRuntimeManager(
            budgetTracker = tracker,
            backend = fakeBackend,
            inferenceDispatcher = dispatcher,
            thermalStatusProvider = thermalProvider
        )

        // Under MODERATE + battery saver, CPU is selected first on CPU-capable SR model (avoiding NPU/GPU heat spikes)
        val loaded = manager.ensureLoaded(AiModelId.SUPER_RES_UPSCALE_FP16)
        assertTrue(loaded is AppResult.Success)
        assertEquals(AiDelegateType.CPU, attempted.first())
        assertEquals(AiThermalState.MODERATE, manager.state.value.thermalState)
        assertTrue(manager.state.value.isBatterySaverActive)

        // Synchronous ViewModel onCleared teardown closes handle and resets budget immediately
        manager.releaseImmediatelyForTeardown()
        assertEquals(1, closeCount)
        assertEquals(0, tracker.snapshot().loadedModelCount)
        assertEquals(0L, tracker.snapshot().loadedBytes)
        assertTrue(manager.state.value.status is AiRuntimeStatus.Idle)

        // CRITICAL thermal status refuses new load cleanly for hardware safety
        currentSnapshot = AiDeviceThermalSnapshot(AiThermalState.CRITICAL, isBatterySaverActive = true)
        val blocked = manager.ensureLoaded(AiModelId.SUPER_RES_UPSCALE_FP16)
        assertTrue(blocked is AppResult.Error)
        assertTrue(manager.state.value.status is AiRuntimeStatus.Error)
        assertEquals(0, tracker.snapshot().loadedModelCount)
    }

    @Test
    fun exportPlanner_matchesAiUpscaleDimensionsAndProtectsLargeSources() {
        val base = EditGraph.defaultStudioGraph("content://photos/landscape.dng")
        val (withAi, nodeId) = EditorGraphMutations.selectOrInsertToolNode(base, EditNodeKind.AI_RESTORE)

        // UPSCALE_2X doubles 1200x800 -> 2400x1600
        val graph2x = withAi.updateNode(nodeId) { n ->
            n.copy(parameters = n.parameters.toMutableMap().apply {
                putAll(AiRestorationParams.presetForMode(AiRestoreMode.UPSCALE_2X, 0.7f).toNodeParameters())
            })
        }
        val plan2x = ExportPlanner.computeDimensionPlan(1200, 800, graph2x, ExportScaleMode.ORIGINAL)
        assertEquals(2400, plan2x.outputWidth)
        assertEquals(1600, plan2x.outputHeight)
        assertEquals(2f, plan2x.scaleFactor, 1e-3f)

        // UPSCALE_4X allows 1500x1000 -> 6000x4000 (exactly 24 MP cap)
        val graph4x = withAi.updateNode(nodeId) { n ->
            n.copy(parameters = n.parameters.toMutableMap().apply {
                putAll(AiRestorationParams.presetForMode(AiRestoreMode.UPSCALE_4X, 0.7f).toNodeParameters())
            })
        }
        val plan4x = ExportPlanner.computeDimensionPlan(1500, 1000, graph4x, ExportScaleMode.ORIGINAL)
        assertEquals(6000, plan4x.outputWidth)
        assertEquals(4000, plan4x.outputHeight)

        // Already-huge 6000x4000 photo is NEVER shrunk down when UPSCALE_2X is active
        val planLarge = ExportPlanner.computeDimensionPlan(6000, 4000, graph2x, ExportScaleMode.ORIGINAL)
        assertEquals(6000, planLarge.outputWidth)
        assertEquals(4000, planLarge.outputHeight)

        // Explicit smaller ExportScaleMode cap still applies
        val planCapped = ExportPlanner.computeDimensionPlan(1200, 800, graph2x, ExportScaleMode.MAX_2048)
        assertEquals(2048, planCapped.outputWidth)
        assertEquals(1365, planCapped.outputHeight)

        // Bypassed AI_RESTORE keeps original 1x dimensions
        val bypassed2x = graph2x.updateParameter(nodeId, EditGraph.PARAM_AI_RESTORE_BYPASS, NodeParamValue.BoolValue(true))
        val planBypass = ExportPlanner.computeDimensionPlan(1200, 800, bypassed2x, ExportScaleMode.ORIGINAL)
        assertEquals(1200, planBypass.outputWidth)
        assertEquals(800, planBypass.outputHeight)
        assertEquals(1f, planBypass.scaleFactor, 1e-3f)
    }

    @Test
    fun allFiveAiModes_staySeamFreeFinitePacedAndRoundTripPxe() = runTest {
        val modes = listOf(
            AiRestoreMode.DEBLUR,
            AiRestoreMode.DENOISE,
            AiRestoreMode.UPSCALE_2X,
            AiRestoreMode.UPSCALE_4X,
            AiRestoreMode.FACE_RESTORE
        )
        val flat = FloatRgbImage(32, 32)
        for (p in 0 until 32 * 32) {
            flat.rgb[p * 3] = 0.58f
            flat.rgb[p * 3 + 1] = 0.44f
            flat.rgb[p * 3 + 2] = 0.36f
        }
        flat.rgb[0] = Float.NaN

        val base = EditGraph.defaultStudioGraph("content://photos/parity.dng")
        val (withAi, nodeId) = EditorGraphMutations.selectOrInsertToolNode(base, EditNodeKind.AI_RESTORE)
        val tracker = EditGraphDirtyTracker<Unit>()

        for (mode in modes) {
            val params = AiRestorationParams.presetForMode(mode, strength = 0.72f)
            val handle = DspFallbackModelHandle(mode.modelId)
            val (out, stats) = TiledAiInferenceEngine.executeForMode(
                source = flat,
                params = params,
                handle = handle,
                tileCoreSize = 16,
                haloPx = 4,
                maxOutputEdgePx = 128,
                interTileCooldownMs = 1L
            )
            assertEquals(mode, stats.mode)
            assertTrue(stats.totalTiles >= 1)
            for (i in out.rgb.indices) {
                assertTrue("Non-finite pixel in ${mode.id}", out.rgb[i].isFinite())
            }
            val cx = out.width / 2
            val cy = out.height / 2
            val ci = (cy * out.width + cx) * 3
            assertTrue("Seam/drift in ${mode.id}", abs(out.rgb[ci] - 0.58f) < 0.03f)

            val g = withAi.updateNode(nodeId) { n ->
                n.copy(parameters = n.parameters.toMutableMap().apply { putAll(params.toNodeParameters()) })
            }
            val gpuPlan = EditGraphGpuBridge.compile(g, showBeforeOriginal = false, dirtyTracker = tracker)
            val compiled = gpuPlan.activeNodes.firstOrNull { it.nodeId == nodeId }
            assertNotNull(compiled)
            assertEquals(mode.shaderModeId.toFloat(), compiled!!.p3, 1e-4f)
            assertEquals(params.effectiveBlend(), compiled.p4, 1e-4f)
            assertEquals(params.effectiveScaleFactor().toFloat(), compiled.p5, 1e-4f)

            val encoded = PxeRecipeCodec.encode(g)
            val decoded = PxeRecipeCodec.decode(encoded)
            assertTrue(decoded is AppResult.Success)
            val rt = AiRestorationParams.fromNode((decoded as AppResult.Success).data.graph.findNode(nodeId)!!)
            assertEquals(mode, rt.mode)
            assertEquals(params.effectiveScaleFactor(), rt.effectiveScaleFactor())
        }

        // Cancellation interrupts paced cooldown immediately
        var cancelled = false
        try {
            TiledAiInferenceEngine.executeForMode(
                source = flat,
                params = AiRestorationParams.presetForMode(AiRestoreMode.DEBLUR, 0.7f),
                handle = DspFallbackModelHandle(AiModelId.RESTORE_DEBLUR_DENOISE_FP16),
                tileCoreSize = 16,
                haloPx = 4,
                interTileCooldownMs = 20L,
                onProgress = { done, _ -> if (done == 1) throw CancellationException("User cancelled") }
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }
}
