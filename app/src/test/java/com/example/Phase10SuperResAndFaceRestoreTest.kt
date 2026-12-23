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
import com.example.core.ai.FaceDetailRestoreKernel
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

class Phase10SuperResAndFaceRestoreTest {

    @Test
    fun multiModelBudget_staysUnder100MbAndRejectsConcurrentResidency() {
        val tracker = AiModelRegistry.createDefaultBudgetTracker()
        val snap = tracker.snapshot()
        assertEquals(4, snap.modelCount)
        assertEquals(88L * AiModelBudgetTracker.BYTES_PER_MB, snap.registeredBytes)
        assertEquals(12L * AiModelBudgetTracker.BYTES_PER_MB, snap.headroomBytes)
        assertTrue(snap.isWithinBudget)
        assertEquals("88/100 MB", snap.compactLabel())

        // Replacing primary slot with 56 MB exceeds 100 MB (88 - 40 + 56 = 104 MB)
        val overflowSpec = AiModelSpec(
            id = AiModelId.RESTORE_DEBLUR_DENOISE_FP16,
            version = 2,
            format = AiModelFormat.FP16_TFLITE,
            declaredMaxBytes = 56L * AiModelBudgetTracker.BYTES_PER_MB
        )
        assertTrue(tracker.registerSpec(overflowSpec) is AppResult.Error)

        // Single-active-model policy: reject loading a second model while one is resident
        val loadPrimary = tracker.markLoaded(
            AiModelId.RESTORE_DEBLUR_DENOISE_FP16,
            37L * AiModelBudgetTracker.BYTES_PER_MB
        )
        assertTrue(loadPrimary is AppResult.Success)
        assertEquals(1, tracker.snapshot().loadedModelCount)
        assertEquals(AiModelId.RESTORE_DEBLUR_DENOISE_FP16, tracker.snapshot().activeModelId)
        assertTrue(tracker.snapshot().activeSlotLabel().contains("Motion deblur"))

        val concurrentSr = tracker.markLoaded(
            AiModelId.SUPER_RES_UPSCALE_FP16,
            4L * AiModelBudgetTracker.BYTES_PER_MB
        )
        assertTrue(concurrentSr is AppResult.Error)
        assertEquals(1, tracker.snapshot().loadedModelCount)

        // Unloading allows switching to the next model cleanly
        tracker.markUnloaded(AiModelId.RESTORE_DEBLUR_DENOISE_FP16)
        assertEquals(0, tracker.snapshot().loadedModelCount)
        val loadSr = tracker.markLoaded(
            AiModelId.SUPER_RES_UPSCALE_FP16,
            30L * AiModelBudgetTracker.BYTES_PER_MB
        )
        assertTrue(loadSr is AppResult.Success)
        assertEquals(1, tracker.snapshot().loadedModelCount)
        assertEquals(AiModelId.SUPER_RES_UPSCALE_FP16, tracker.snapshot().activeModelId)
    }

    @Test
    fun runtimeManager_switchesModelsExclusivelyAndUnloadsOnTrim() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tracker = AiModelRegistry.createDefaultBudgetTracker()
        val liveHandles = mutableSetOf<AiModelId>()
        var peakConcurrent = 0
        var closeCount = 0

        val fakeBackend = object : AiInferenceBackend {
            override val backendName: String = "MultiModelFake"
            override fun inspectBundledModelBytes(spec: AiModelSpec): Long = 4L * AiModelBudgetTracker.BYTES_PER_MB
            override suspend fun loadWithDelegate(
                spec: AiModelSpec,
                delegate: AiDelegateType
            ): AiBackendLoadResult {
                val targetDelegate = if (spec.gpuOnly) AiDelegateType.GPU else AiDelegateType.CPU
                if (delegate != targetDelegate) {
                    return AiBackendLoadResult.Unavailable("Skip to $targetDelegate")
                }
                val loadedDelegate = delegate
                val handle = object : AiModelHandle {
                    override val modelId: AiModelId = spec.id
                    override val delegate: AiDelegateType = loadedDelegate
                    override val residentBytes: Long = 4L * AiModelBudgetTracker.BYTES_PER_MB
                    override fun close() {
                        liveHandles.remove(spec.id)
                        closeCount++
                    }
                }
                liveHandles.add(spec.id)
                peakConcurrent = maxOf(peakConcurrent, liveHandles.size)
                return AiBackendLoadResult.Loaded(handle)
            }
        }

        val manager = AiRuntimeManager(
            budgetTracker = tracker,
            backend = fakeBackend,
            inferenceDispatcher = dispatcher
        )

        // DEBLUR -> UPSCALE_2X -> FACE_RESTORE
        assertTrue(manager.ensureLoaded(AiRestoreMode.DEBLUR.modelId) is AppResult.Success)
        assertEquals(0, manager.state.value.modelSwitchCount)
        assertEquals(1, tracker.snapshot().loadedModelCount)

        assertTrue(manager.ensureLoaded(AiRestoreMode.UPSCALE_2X.modelId) is AppResult.Success)
        assertEquals(1, manager.state.value.modelSwitchCount)
        assertEquals(1, closeCount)
        assertEquals(1, tracker.snapshot().loadedModelCount)
        assertEquals(AiModelId.SUPER_RES_UPSCALE_FP16, tracker.snapshot().activeModelId)

        // Switching 2x -> 4x reuses the same Super-Resolution model handle (no reload/switch)
        assertTrue(manager.ensureLoaded(AiRestoreMode.UPSCALE_4X.modelId) is AppResult.Success)
        assertEquals(1, manager.state.value.modelSwitchCount)
        assertEquals(1, closeCount)

        assertTrue(manager.ensureLoaded(AiRestoreMode.FACE_RESTORE.modelId) is AppResult.Success)
        assertEquals(2, manager.state.value.modelSwitchCount)
        assertEquals(2, closeCount)
        assertEquals(1, peakConcurrent)
        assertEquals(AiModelId.FACE_DETAIL_RESTORE_FP16, tracker.snapshot().activeModelId)

        // Trim memory releases active model immediately
        manager.onTrimMemory(MemoryPressureTier.MODERATE)
        assertEquals(3, closeCount)
        assertEquals(0, tracker.snapshot().loadedModelCount)
        assertTrue(manager.state.value.status is AiRuntimeStatus.Idle)
    }

    @Test
    fun restorationParams_enforcesScaleAndAntiPlasticFaceGuards() {
        val rawFace = AiRestorationParams(
            strength = 1.0f,
            deblurAmount = 0.8f,
            denoiseAmount = 1.0f,
            detailPreserve = 0.05f,
            blend = 1.0f,
            scaleFactor = 4,
            mode = AiRestoreMode.FACE_RESTORE,
            bypassed = false
        ).sanitized()

        assertTrue(rawFace.blend <= AiRestorationParams.MAX_FACE_RESTORE_BLEND)
        assertTrue(rawFace.effectiveBlend() <= AiRestorationParams.MAX_FACE_RESTORE_BLEND)
        assertTrue(rawFace.detailPreserve >= AiRestorationParams.MIN_FACE_DETAIL_PRESERVE)
        assertTrue(rawFace.effectiveDenoiseGain() <= AiRestorationParams.MAX_FACE_DENOISE_GAIN)
        assertEquals(1, rawFace.effectiveScaleFactor())

        val nanSr = AiRestorationParams(
            strength = Float.NaN,
            blend = Float.POSITIVE_INFINITY,
            scaleFactor = 3,
            mode = AiRestoreMode.UPSCALE_2X
        ).sanitized()
        assertTrue(nanSr.strength.isFinite())
        assertTrue(nanSr.blend.isFinite())
        assertEquals(2, nanSr.effectiveScaleFactor())

        val bypassedSr = AiRestorationParams.presetForMode(AiRestoreMode.UPSCALE_4X, 0.7f).copy(bypassed = true)
        assertTrue(bypassedSr.isNeutral())
        assertEquals(1, bypassedSr.effectiveScaleFactor())
        assertEquals(0f, bypassedSr.effectiveBlend(), 1e-6f)
    }

    @Test
    fun superResUpscaleEngine_producesExact2xAnd4xSeamFreeOutputsAndCapsEdge() = runTest {
        val flat = FloatRgbImage(32, 24)
        for (p in 0 until 32 * 24) {
            flat.rgb[p * 3] = 0.42f
            flat.rgb[p * 3 + 1] = 0.55f
            flat.rgb[p * 3 + 2] = 0.68f
        }
        // Inject NaN & Inf to verify sanitization
        flat.rgb[0] = Float.NaN
        flat.rgb[1] = Float.POSITIVE_INFINITY

        val handle = DspFallbackModelHandle(AiModelId.SUPER_RES_UPSCALE_FP16)
        val params2x = AiRestorationParams.presetForMode(AiRestoreMode.UPSCALE_2X, strength = 0.7f)
        val (out2x, stats2x) = TiledAiInferenceEngine.upscaleImage(
            source = flat,
            params = params2x,
            handle = handle,
            tileCoreSize = 16,
            haloPx = 4
        )
        assertEquals(64, out2x.width)
        assertEquals(48, out2x.height)
        assertEquals(2, stats2x.scaleFactor)
        assertTrue(stats2x.hadNonFiniteSanitized)
        assertTrue(stats2x.totalTiles > 1)
        for (i in 4 until out2x.rgb.size step 3) {
            assertTrue(out2x.rgb[i].isFinite())
        }
        // Interior flat-field pixel check (zero seams)
        val centerIdx = (24 * out2x.width + 32) * 3
        assertTrue(abs(out2x.rgb[centerIdx] - 0.42f) < 0.02f)
        assertTrue(abs(out2x.rgb[centerIdx + 1] - 0.55f) < 0.02f)
        assertTrue(abs(out2x.rgb[centerIdx + 2] - 0.68f) < 0.02f)

        // 4x chained upscale + edge cap
        val params4x = AiRestorationParams.presetForMode(AiRestoreMode.UPSCALE_4X, strength = 0.65f)
        val (out4x, stats4x) = TiledAiInferenceEngine.upscaleImage(
            source = flat,
            params = params4x,
            handle = handle,
            tileCoreSize = 16,
            haloPx = 4,
            maxOutputEdgePx = 96
        )
        assertTrue("Expected edge <= 96, got ${out4x.width}x${out4x.height}", out4x.width <= 96 && out4x.height <= 96)
        assertEquals(stats4x.outputWidth, out4x.width)
        assertEquals(stats4x.outputHeight, out4x.height)

        // Cancellation stops upscale loop cleanly
        var cancelled = false
        try {
            TiledAiInferenceEngine.upscaleImage(
                source = flat,
                params = params2x,
                handle = handle,
                tileCoreSize = 16,
                haloPx = 4,
                onProgress = { done, _ -> if (done == 1) throw CancellationException("Stop upscale") }
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test
    fun faceDetailRestore_gatesSkinAffinityAndPreservesFiniteBounds() = runTest {
        // Warm skin tone yields high affinity; cool blue sky yields low affinity
        val skinAffinity = FaceDetailRestoreKernel.computeSkinAffinityMask(0.62f, 0.45f, 0.36f)
        val skyAffinity = FaceDetailRestoreKernel.computeSkinAffinityMask(0.20f, 0.42f, 0.80f)
        assertTrue("Expected skin affinity > sky affinity ($skinAffinity vs $skyAffinity)", skinAffinity > skyAffinity)

        val img = FloatRgbImage(32, 32)
        for (y in 0 until 32) {
            for (x in 0 until 32) {
                val o = (y * 32 + x) * 3
                val grain = if ((x + y) % 2 == 0) 0.02f else -0.02f
                img.rgb[o] = (0.60f + grain).coerceIn(0f, 1f)
                img.rgb[o + 1] = (0.44f + grain).coerceIn(0f, 1f)
                img.rgb[o + 2] = (0.35f + grain).coerceIn(0f, 1f)
            }
        }
        val params = AiRestorationParams.presetForMode(AiRestoreMode.FACE_RESTORE, strength = 0.85f)
        val handle = DspFallbackModelHandle(AiModelId.FACE_DETAIL_RESTORE_FP16)
        val (out, stats) = TiledAiInferenceEngine.executeForMode(img, params, handle, tileCoreSize = 16, haloPx = 4)
        assertEquals(AiRestoreMode.FACE_RESTORE, stats.mode)
        assertEquals(32, out.width)
        assertEquals(32, out.height)
        assertTrue(stats.maxAbsoluteDelta > 0f)
        for (v in out.rgb) {
            assertTrue(v.isFinite() && v in 0f..64f)
        }
    }

    @Test
    fun editGraphGpuBridgeDirtyInvalidationAndBackwardCompatPxe_supportAllSixModes() {
        val base = EditGraph.defaultStudioGraph("content://photos/portrait.dng")
        val (withAi, nodeId) = EditorGraphMutations.selectOrInsertToolNode(base, EditNodeKind.AI_RESTORE)
        val tracker = EditGraphDirtyTracker<Unit>()

        // Compile all 6 modes and verify p3/p4/p5
        for (mode in AiRestoreMode.entries) {
            val params = AiRestorationParams.presetForMode(mode, strength = 0.8f)
            val graph = withAi.updateNode(nodeId) { n ->
                n.copy(parameters = n.parameters.toMutableMap().apply { putAll(params.toNodeParameters()) })
            }
            val plan = EditGraphGpuBridge.compile(graph, showBeforeOriginal = false, dirtyTracker = tracker)
            val compiled = plan.activeNodes.firstOrNull { it.nodeId == nodeId }
            assertNotNull("Expected compiled node for ${mode.id}", compiled)
            assertEquals(mode.shaderModeId.toFloat(), compiled!!.p3, 1e-4f)
            assertEquals(params.effectiveBlend(), compiled.p4, 1e-4f)
            assertEquals(params.effectiveScaleFactor().toFloat(), compiled.p5, 1e-4f)
        }

        // Dirty invalidation on blend change
        val srGraph = withAi.updateNode(nodeId) { n ->
            n.copy(parameters = n.parameters.toMutableMap().apply {
                putAll(AiRestorationParams.presetForMode(AiRestoreMode.UPSCALE_4X, 0.7f).toNodeParameters())
            })
        }
        EditGraphGpuBridge.compile(srGraph, showBeforeOriginal = false, dirtyTracker = tracker)
        val modifiedBlend = srGraph.updateParameter(nodeId, EditGraph.PARAM_AI_RESTORE_BLEND, NodeParamValue.FloatValue(0.45f))
        val diff = tracker.evaluateDiff(modifiedBlend)
        assertFalse(diff.isFullCacheHit)
        assertTrue(nodeId in diff.dirtyNodeIds)

        // .pxe round-trip for UPSCALE_4X + custom blend
        val encoded = PxeRecipeCodec.encode(modifiedBlend)
        val decoded = PxeRecipeCodec.decode(encoded)
        assertTrue(decoded is AppResult.Success)
        val rtParams = AiRestorationParams.fromNode((decoded as AppResult.Success).data.graph.findNode(nodeId)!!)
        assertEquals(AiRestoreMode.UPSCALE_4X, rtParams.mode)
        assertEquals(4, rtParams.effectiveScaleFactor())
        assertEquals(0.45f, rtParams.blend, 1e-4f)

        // Backward-compatible pre-P10S2 AI_RESTORE node missing blend & scale
        val legacyAiGraph = withAi.updateNode(nodeId) { n ->
            n.copy(
                parameters = mapOf(
                    EditGraph.PARAM_AI_RESTORE_STRENGTH to NodeParamValue.FloatValue(0.6f),
                    EditGraph.PARAM_AI_RESTORE_DEBLUR to NodeParamValue.FloatValue(0.5f),
                    EditGraph.PARAM_AI_RESTORE_DENOISE to NodeParamValue.FloatValue(0.4f),
                    EditGraph.PARAM_AI_RESTORE_DETAIL to NodeParamValue.FloatValue(0.7f),
                    EditGraph.PARAM_AI_RESTORE_MODE to NodeParamValue.StringValue("DEBLUR"),
                    EditGraph.PARAM_AI_RESTORE_BYPASS to NodeParamValue.BoolValue(false)
                )
            )
        }
        val legacyParams = AiRestorationParams.fromNode(legacyAiGraph.findNode(nodeId)!!)
        assertEquals(AiRestoreMode.DEBLUR, legacyParams.mode)
        assertEquals(1.0f, legacyParams.blend, 1e-4f)
        assertEquals(1, legacyParams.scaleFactor)

        // Tool Hub search & Gesture Engine specs
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.ALL, "upscale").any { it.kind == EditNodeKind.AI_RESTORE })
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.FIX, "face").any { it.kind == EditNodeKind.AI_RESTORE })
        val specs = EditorGestureEngine.paramsForNode(modifiedBlend.findNode(nodeId)!!)
        assertTrue(specs.any { it.key == EditGraph.PARAM_AI_RESTORE_BLEND })
        assertTrue(specs.any { it.key == EditGraph.PARAM_AI_RESTORE_STRENGTH })
        assertEquals(37, StudioToolCatalog.tools.size)
        assertNull(legacyAiGraph.activeLook)
    }
}
