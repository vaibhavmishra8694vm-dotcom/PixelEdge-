package com.example

import com.example.core.ai.AiBackendLoadResult
import com.example.core.ai.AiDelegateType
import com.example.core.ai.AiInferenceBackend
import com.example.core.ai.AiModelBudgetTracker
import com.example.core.ai.AiModelFormat
import com.example.core.ai.AiModelHandle
import com.example.core.ai.AiModelId
import com.example.core.ai.AiModelRegistry
import com.example.core.ai.AiModelSpec
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.core.ai.AiRuntimeManager
import com.example.core.ai.AiRuntimeStatus
import com.example.core.ai.DspFallbackModelHandle
import com.example.core.ai.DspOnlyAiInferenceBackend
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.TiledAiInferenceEngine
import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.gpu.MemoryPressureTier
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorGraphMutations
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.ToolHubCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Phase10AiRestoreFoundationTest {

    @Test
    fun modelBudgetTracker_enforcesStrict100MbCapAndRejectsOverflow() {
        val tracker = AiModelRegistry.createDefaultBudgetTracker()
        val initial = tracker.snapshot()
        assertTrue(initial.isWithinBudget)
        assertEquals(88L * AiModelBudgetTracker.BYTES_PER_MB, initial.registeredBytes)
        assertEquals(12L * AiModelBudgetTracker.BYTES_PER_MB, initial.headroomBytes)
        assertEquals("88/100 MB", initial.compactLabel())

        // Recording a valid bundled asset within the 40 MB primary slot succeeds
        val okAsset = tracker.recordBundledAssetBytes(
            AiModelId.RESTORE_DEBLUR_DENOISE_FP16,
            37L * AiModelBudgetTracker.BYTES_PER_MB
        )
        assertTrue(okAsset is AppResult.Success)

        // Exceeding the reserved 40 MB slot fails
        val slotOverflow = tracker.recordBundledAssetBytes(
            AiModelId.RESTORE_DEBLUR_DENOISE_FP16,
            42L * AiModelBudgetTracker.BYTES_PER_MB
        )
        assertTrue(slotOverflow is AppResult.Error)

        // Registering an oversized model > 100 MB fails cleanly
        val customTracker = AiModelBudgetTracker()
        val hugeSpec = AiModelSpec(
            id = AiModelId.RESTORE_DEBLUR_DENOISE_FP16,
            version = 1,
            format = AiModelFormat.FP16_TFLITE,
            declaredMaxBytes = 105L * AiModelBudgetTracker.BYTES_PER_MB
        )
        assertTrue(customTracker.registerSpec(hugeSpec) is AppResult.Error)

        // Negative asset/resident sizes are rejected
        assertTrue(tracker.recordBundledAssetBytes(AiModelId.RESTORE_DEBLUR_DENOISE_FP16, -1L) is AppResult.Error)
        assertTrue(tracker.markLoaded(AiModelId.RESTORE_DEBLUR_DENOISE_FP16, -10L) is AppResult.Error)
    }

    @Test
    fun runtimeManager_lazyLoadsFallsBackAndReleasesOnUnloadAndTrim() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tracker = AiModelRegistry.createDefaultBudgetTracker()
        val attemptedDelegates = mutableListOf<AiDelegateType>()
        var closeCalls = 0

        val fakeBackend = object : AiInferenceBackend {
            override val backendName: String = "FakeTestBackend"
            override fun inspectBundledModelBytes(spec: AiModelSpec): Long = 10L * AiModelBudgetTracker.BYTES_PER_MB
            override suspend fun loadWithDelegate(
                spec: AiModelSpec,
                delegate: AiDelegateType
            ): AiBackendLoadResult {
                attemptedDelegates.add(delegate)
                return when (delegate) {
                    AiDelegateType.NPU_NNAPI -> AiBackendLoadResult.Unavailable("NPU unsupported")
                    AiDelegateType.GPU -> AiBackendLoadResult.Failed("GPU OOM", isOutOfMemory = true)
                    AiDelegateType.CPU -> AiBackendLoadResult.Loaded(
                        handle = object : AiModelHandle {
                            override val modelId: AiModelId = spec.id
                            override val delegate: AiDelegateType = AiDelegateType.CPU
                            override val residentBytes: Long = 10L * AiModelBudgetTracker.BYTES_PER_MB
                            override fun close() {
                                closeCalls++
                            }
                        },
                        warmUpMs = 12L
                    )
                    AiDelegateType.FALLBACK_DSP -> AiBackendLoadResult.Loaded(DspFallbackModelHandle(spec.id))
                }
            }
        }

        val manager = AiRuntimeManager(
            budgetTracker = tracker,
            backend = fakeBackend,
            inferenceDispatcher = dispatcher
        )

        // Zero eager loading at construction time
        assertTrue(manager.state.value.status is AiRuntimeStatus.Idle)
        assertEquals(0L, tracker.snapshot().loadedBytes)

        // Lazy load falls through GPU -> CPU on CPU-capable Super-Res model
        val loaded = manager.ensureLoaded(AiModelId.SUPER_RES_UPSCALE_FP16)
        assertTrue(loaded is AppResult.Success)
        assertEquals(
            listOf(AiDelegateType.GPU, AiDelegateType.CPU),
            attemptedDelegates
        )
        assertEquals(AiDelegateType.CPU, manager.currentActiveDelegate())
        assertEquals(10L * AiModelBudgetTracker.BYTES_PER_MB, tracker.snapshot().loadedBytes)
        val readyStatus = manager.state.value.status as AiRuntimeStatus.Ready
        assertNotNull(readyStatus.fallbackNotice)

        // Explicit unload releases handle and clears loaded bytes
        manager.unload("tool_exit")
        assertEquals(1, closeCalls)
        assertNull(manager.currentActiveDelegate())
        assertEquals(0L, tracker.snapshot().loadedBytes)
        assertTrue(manager.state.value.status is AiRuntimeStatus.Idle)

        // Re-load and verify onTrimMemory(LOW_MEMORY) releases handle immediately
        assertTrue(manager.ensureLoaded(AiModelId.SUPER_RES_UPSCALE_FP16) is AppResult.Success)
        manager.onTrimMemory(MemoryPressureTier.LOW_MEMORY)
        assertEquals(2, closeCalls)
        assertEquals(0L, tracker.snapshot().loadedBytes)
        assertTrue(manager.state.value.status is AiRuntimeStatus.Idle)
    }

    @Test
    fun runtimeManager_usesDspFallbackWhenModelAssetMissing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tracker = AiModelRegistry.createDefaultBudgetTracker()
        val manager = AiRuntimeManager(
            budgetTracker = tracker,
            backend = DspOnlyAiInferenceBackend(),
            inferenceDispatcher = dispatcher
        )

        val res = manager.ensureLoaded()
        assertTrue(res is AppResult.Success)
        val handle = (res as AppResult.Success).data
        assertEquals(AiDelegateType.FALLBACK_DSP, handle.delegate)
        val status = manager.state.value.status as AiRuntimeStatus.Ready
        assertEquals(AiRuntimeManager.CLASSIC_MODEL_NOT_INSTALLED, status.fallbackNotice)
    }

    @Test
    fun restorationParams_sanitizeNonFiniteAndRespectBypass() {
        val bad = AiRestorationParams(
            strength = Float.NaN,
            deblurAmount = Float.POSITIVE_INFINITY,
            denoiseAmount = -5f,
            detailPreserve = 99f,
            mode = AiRestoreMode.DEBLUR,
            bypassed = false
        ).sanitized()
        assertTrue(bad.strength.isFinite() && bad.strength in 0f..1f)
        assertTrue(bad.deblurAmount.isFinite() && bad.deblurAmount in 0f..1f)
        assertEquals(0f, bad.denoiseAmount, 1e-6f)
        assertEquals(1f, bad.detailPreserve, 1e-6f)

        val active = AiRestorationParams.presetForMode(AiRestoreMode.BALANCED, strength = 0.7f)
        assertFalse(active.isNeutral())
        assertTrue(active.effectiveDeblurGain() > 0f)
        assertTrue(active.effectiveDenoiseGain() > 0f)

        val bypassed = active.copy(bypassed = true)
        assertTrue(bypassed.isNeutral())
        assertEquals(0f, bypassed.effectiveDeblurGain(), 1e-6f)
        assertEquals(0f, bypassed.effectiveDenoiseGain(), 1e-6f)
    }

    @Test
    fun tiledInferenceEngine_blendsSmoothlyWithoutSeamsOrNonFiniteValues() = runTest {
        val width = 48
        val height = 40
        val img = FloatRgbImage(width, height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = (y * width + x) * 3
                val base = ((x + y).toFloat() / (width + height).toFloat()).coerceIn(0.05f, 0.95f)
                val edgeStep = if (x > width / 2) 0.25f else 0f
                img.rgb[i] = (base + edgeStep).coerceAtMost(1f)
                img.rgb[i + 1] = base
                img.rgb[i + 2] = (1f - base) * 0.5f
            }
        }
        // Inject one NaN and one Inf to confirm sanitizer handles bad input safely
        img.rgb[0] = Float.NaN
        img.rgb[1] = Float.POSITIVE_INFINITY

        val params = AiRestorationParams.presetForMode(AiRestoreMode.BALANCED, strength = 0.65f)
        val handle = DspFallbackModelHandle(AiModelId.RESTORE_DEBLUR_DENOISE_FP16)
        val (restored, stats) = TiledAiInferenceEngine.restoreImage(
            source = img,
            params = params,
            handle = handle,
            tileCoreSize = 20,
            haloPx = 6
        )

        assertTrue(stats.totalTiles > 1)
        assertEquals(stats.totalTiles, stats.processedTiles)
        assertTrue(stats.hadNonFiniteSanitized)
        for (v in restored.rgb) {
            assertTrue("Expected finite output, got $v", v.isFinite())
            assertTrue("Expected non-negative output, got $v", v >= 0f)
        }

        // Feather weight at outer image border stays 1.0f; interior overlap is smooth in (0, 1)
        assertEquals(1f, TiledAiInferenceEngine.computeFeatherWeight1D(0, 32, haloStart = 0, haloEnd = 8), 1e-5f)
        val midWeight = TiledAiInferenceEngine.computeFeatherWeight1D(4, 32, haloStart = 8, haloEnd = 8)
        assertTrue(midWeight in 0.4f..0.6f)

        // Compare tiled flat-field vs uniform output -> zero boundary seam delta
        val flat = FloatRgbImage(40, 40)
        for (i in flat.rgb.indices) flat.rgb[i] = 0.5f
        val (flatOut, _) = TiledAiInferenceEngine.restoreImage(flat, params, handle, tileCoreSize = 16, haloPx = 4)
        for (i in flatOut.rgb.indices) {
            assertTrue("Flat field seam detected: ${flatOut.rgb[i]}", abs(flatOut.rgb[i] - 0.5f) < 0.02f)
        }
    }

    @Test
    fun tiledInferenceEngine_supportsStructuredCancellation() = runTest {
        val img = FloatRgbImage(64, 64)
        img.rgb.fill(0.4f)
        val params = AiRestorationParams.presetForMode(AiRestoreMode.DEBLUR, strength = 0.8f)
        val handle = DspFallbackModelHandle(AiModelId.RESTORE_DEBLUR_DENOISE_FP16)
        var cancelled = false
        try {
            TiledAiInferenceEngine.restoreImage(
                source = img,
                params = params,
                handle = handle,
                tileCoreSize = 16,
                haloPx = 4,
                onProgress = { done, _ ->
                    if (done == 1) throw CancellationException("User cancelled")
                }
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test
    fun editGraphGpuBridgeDirtyTrackingAndPxeRoundTrip_supportAiRestore() {
        val baseGraph = EditGraph.defaultStudioGraph("content://photos/sample.dng")
        val (withAi, aiNodeId) = EditorGraphMutations.selectOrInsertToolNode(baseGraph, EditNodeKind.AI_RESTORE)
        assertEquals(0, withAi.indexOfNode(aiNodeId))

        val aiParams = AiRestorationParams.presetForMode(AiRestoreMode.DEBLUR, strength = 0.75f)
        val editedGraph = withAi.updateNode(aiNodeId) { n ->
            n.copy(parameters = n.parameters.toMutableMap().apply { putAll(aiParams.toNodeParameters()) })
        }

        // GPU bridge compiles SHADER_KIND_AI_RESTORE and skips when bypassed
        val tracker = EditGraphDirtyTracker<Unit>()
        val plan = EditGraphGpuBridge.compile(editedGraph, showBeforeOriginal = false, dirtyTracker = tracker)
        val compiledAi = plan.activeNodes.firstOrNull { it.nodeId == aiNodeId }
        assertNotNull(compiledAi)
        assertEquals(EditGraphGpuBridge.SHADER_KIND_AI_RESTORE, compiledAi?.shaderKindId)
        assertTrue((compiledAi?.p0 ?: 0f) > 0.5f)

        // Changing a single AI Restore parameter triggers dirty invalidation
        val tweakedGraph = editedGraph.updateParameter(
            aiNodeId,
            EditGraph.PARAM_AI_RESTORE_DENOISE,
            NodeParamValue.FloatValue(0.8f)
        )
        val diff = tracker.evaluateDiff(tweakedGraph)
        assertFalse(diff.isFullCacheHit)
        assertTrue(aiNodeId in diff.dirtyNodeIds)

        // Bypassed AI Restore node is omitted from active GPU passes
        val bypassedGraph = editedGraph.updateParameter(
            aiNodeId,
            EditGraph.PARAM_AI_RESTORE_BYPASS,
            NodeParamValue.BoolValue(true)
        )
        val bypassPlan = EditGraphGpuBridge.compile(bypassedGraph, showBeforeOriginal = false, dirtyTracker = tracker)
        assertTrue(bypassPlan.activeNodes.none { it.nodeId == aiNodeId })

        // .pxe round-trip preserves AI_RESTORE node cleanly
        val encoded = PxeRecipeCodec.encode(editedGraph)
        val decoded = PxeRecipeCodec.decode(encoded)
        assertTrue(decoded is AppResult.Success)
        val restoredNode = (decoded as AppResult.Success).data.graph.findNode(aiNodeId)
        assertNotNull(restoredNode)
        val restoredParams = AiRestorationParams.fromNode(restoredNode!!)
        assertEquals(AiRestoreMode.DEBLUR, restoredParams.mode)
        assertEquals(0.75f, restoredParams.strength, 1e-4f)

        // Pre-P10 .pxe recipe without AI_RESTORE stays backward-compatible
        val legacyEncoded = PxeRecipeCodec.encode(baseGraph)
        val legacyDecoded = PxeRecipeCodec.decode(legacyEncoded)
        assertTrue(legacyDecoded is AppResult.Success)
        assertNull((legacyDecoded as AppResult.Success).data.graph.findNode(EditNodeId("node_ai_restore")))

        // Tool Hub & Gesture Engine integration
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.FIX, "").any { it.kind == EditNodeKind.AI_RESTORE })
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.ALL, "restore").any { it.kind == EditNodeKind.AI_RESTORE })
        val gestureSpecs = EditorGestureEngine.paramsForNode(editedGraph.findNode(aiNodeId)!!)
        assertTrue(gestureSpecs.any { it.key == EditGraph.PARAM_AI_RESTORE_STRENGTH })
        assertTrue(gestureSpecs.any { it.key == EditGraph.PARAM_AI_RESTORE_DEBLUR })
        assertTrue(gestureSpecs.any { it.key == EditGraph.PARAM_AI_RESTORE_DENOISE })
    }
}
