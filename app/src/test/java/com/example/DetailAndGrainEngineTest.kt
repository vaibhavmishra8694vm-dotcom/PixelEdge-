package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.gpu.GpuCapabilityProfile
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.gpu.VulkanSupportInfo
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.DetailAndGrainEngine
import com.example.core.imaging.DetailStructureParams
import com.example.core.imaging.FilmGrainParams
import com.example.core.imaging.StudioMaskPreset
import com.example.core.ml.MemoryProfile
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorGraphMutations
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.ToolHubCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DetailAndGrainEngineTest {

    @Test
    fun detailStructureParamsSanitizeAndStayWithinTileHaloBudgets() {
        val neutral = DetailStructureParams().sanitized()
        assertTrue(neutral.isNeutral())
        assertEquals(0, neutral.requiredTileHaloPx())

        val extreme = DetailStructureParams(
            clarity = 5.5f,
            structure = -9f,
            sharpenAmount = 3.2f,
            sharpenRadius = 99f,
            haloControl = Float.NaN
        ).sanitized()
        assertFalse(extreme.isNeutral())
        assertEquals(1f, extreme.clarity, 1e-6f)
        assertEquals(-1f, extreme.structure, 1e-6f)
        assertEquals(1f, extreme.sharpenAmount, 1e-6f)
        assertEquals(DetailStructureParams.MAX_SHARPEN_RADIUS, extreme.sharpenRadius, 1e-6f)
        assertEquals(DetailStructureParams.DEFAULT_HALO_CONTROL, extreme.haloControl, 1e-6f)

        val nanSanitized = DetailStructureParams(
            clarity = Float.NaN,
            structure = Float.POSITIVE_INFINITY,
            sharpenAmount = Float.NEGATIVE_INFINITY,
            sharpenRadius = Float.NaN,
            haloControl = -2f
        ).sanitized()
        assertTrue(nanSanitized.isNeutral())
        assertEquals(0f, nanSanitized.haloControl, 1e-6f)
        assertEquals(DetailStructureParams.DEFAULT_SHARPEN_RADIUS, nanSanitized.sharpenRadius, 1e-6f)

        // Required spatial halo must always fit comfortably inside every TilePyramidScheduler halo
        val maxHaloRequired = extreme.requiredTileHaloPx()
        assertTrue("Max detail kernel halo ($maxHaloRequired) <= 8px", maxHaloRequired in 1..8)

        val gpu = GpuCapabilityProfile(
            glEsVersionString = "OpenGL ES 3.2",
            glEsMajorVersion = 3,
            glEsMinorVersion = 2,
            supportsGlEs32 = true,
            maxTextureSize = 8192,
            supportsTextureFloat = true,
            supportsColorBufferHalfFloat = true,
            supportsColorBufferFloat = true,
            glRenderer = "TestGPU",
            glVendor = "TestVendor",
            vulkan = VulkanSupportInfo(true, 1, 1, 3)
        )
        val lowMemBudget = TilePyramidScheduler.computeBudget(
            gpu = gpu,
            memory = MemoryProfile(
                totalRamBytes = 3L * 1024L * 1024L * 1024L,
                availableRamBytes = 600L * 1024L * 1024L,
                lowMemoryThresholdBytes = 256L * 1024L * 1024L,
                isLowMemory = true,
                recommendedTileSizePx = 512
            )
        )
        val highMemBudget = TilePyramidScheduler.computeBudget(
            gpu = gpu,
            memory = MemoryProfile(
                totalRamBytes = 12L * 1024L * 1024L * 1024L,
                availableRamBytes = 6L * 1024L * 1024L * 1024L,
                lowMemoryThresholdBytes = 256L * 1024L * 1024L,
                isLowMemory = false,
                recommendedTileSizePx = 2048
            )
        )
        assertTrue(
            "Low-memory tile overlap (${lowMemBudget.overlapHaloPx}px) covers detail kernel ($maxHaloRequired px)",
            lowMemBudget.overlapHaloPx >= maxHaloRequired * 2
        )
        assertTrue(
            "High-memory tile overlap (${highMemBudget.overlapHaloPx}px) covers detail kernel ($maxHaloRequired px)",
            highMemBudget.overlapHaloPx >= maxHaloRequired * 2
        )
    }

    @Test
    fun filmGrainParamsSanitizeAndDeterministicResolutionAwareEvaluationMatchesAcrossScales() {
        val neutral = FilmGrainParams().sanitized()
        assertTrue(neutral.isNeutral())
        assertEquals(
            0f,
            DetailAndGrainEngine.evaluateDeterministicGrainSample(0.37f, 0.61f, 2048, 1024, 0.4f, neutral),
            1e-6f
        )

        val dirty = FilmGrainParams(
            amount = 2.5f,
            size = Float.NaN,
            roughness = -0.5f,
            shadowWeight = Float.POSITIVE_INFINITY,
            midtoneWeight = 3.0f,
            highlightWeight = -1f,
            seed = 5000
        ).sanitized()
        assertEquals(1f, dirty.amount, 1e-6f)
        assertEquals(FilmGrainParams.DEFAULT_GRAIN_SIZE, dirty.size, 1e-6f)
        assertEquals(0f, dirty.roughness, 1e-6f)
        assertEquals(FilmGrainParams.DEFAULT_SHADOW_WEIGHT, dirty.shadowWeight, 1e-6f)
        assertEquals(1f, dirty.midtoneWeight, 1e-6f)
        assertEquals(0f, dirty.highlightWeight, 1e-6f)
        assertEquals(FilmGrainParams.MAX_GRAIN_SEED, dirty.seed)

        val params = FilmGrainParams(
            amount = 0.55f,
            size = 1.4f,
            roughness = 0.6f,
            shadowWeight = 0.5f,
            midtoneWeight = 1.0f,
            highlightWeight = 0.25f,
            seed = 271
        )

        // Exact determinism across repeated evaluations
        val sampleA = DetailAndGrainEngine.evaluateDeterministicGrainSample(0.413f, 0.629f, 2048, 1024, 0.35f, params)
        val sampleB = DetailAndGrainEngine.evaluateDeterministicGrainSample(0.413f, 0.629f, 2048, 1024, 0.35f, params)
        assertEquals(sampleA, sampleB, 0f)
        assertTrue(sampleA.isFinite())

        // Resolution invariance: same aspect ratio (2:1) at 1024x512, 2048x1024, and 4096x2048 yields identical grain
        val sampleHalfRes = DetailAndGrainEngine.evaluateDeterministicGrainSample(0.413f, 0.629f, 1024, 512, 0.35f, params)
        val sampleDoubleRes = DetailAndGrainEngine.evaluateDeterministicGrainSample(0.413f, 0.629f, 4096, 2048, 0.35f, params)
        assertEquals("Proxy 1024x512 matches canonical 2048x1024", sampleA, sampleHalfRes, 1e-6f)
        assertEquals("Export 4096x2048 matches canonical 2048x1024", sampleA, sampleDoubleRes, 1e-6f)

        // Changing grain seed alters the deterministic noise pattern
        val differentSeed = params.copy(seed = 842)
        val sampleDiffSeed = DetailAndGrainEngine.evaluateDeterministicGrainSample(0.413f, 0.629f, 2048, 1024, 0.35f, differentSeed)
        assertNotEquals(sampleA, sampleDiffSeed, 1e-4f)

        // Tonal weighting respects midtone dominance over clipped highlights
        val midWeight = DetailAndGrainEngine.computeTonalGrainWeight(0.22f, 0.4f, 1.0f, 0.15f)
        val hiWeight = DetailAndGrainEngine.computeTonalGrainWeight(0.95f, 0.4f, 1.0f, 0.15f)
        val shWeight = DetailAndGrainEngine.computeTonalGrainWeight(0.002f, 0.4f, 1.0f, 0.15f)
        assertTrue("Midtone weight ($midWeight) > highlight weight ($hiWeight)", midWeight > hiWeight + 0.4f)
        assertTrue("Midtone weight ($midWeight) > shadow weight ($shWeight)", midWeight > shWeight + 0.3f)
    }

    @Test
    fun gpuBridgeCompilesDetailAndFilmGrainNodesWithDirtyTrackingAndPxeRoundTrip() {
        val tracker = EditGraphDirtyTracker<Unit>()
        val base = EditGraph.defaultStudioGraph("content://photo/detail_grain")

        // Dynamically insert Detail & Clarity and Film Grain via Tool Hub helper
        val (withDetail, detailId) = EditorGraphMutations.selectOrInsertToolNode(base, EditNodeKind.SHARPEN_DETAIL)
        val (withBoth, grainId) = EditorGraphMutations.selectOrInsertToolNode(withDetail, EditNodeKind.FILM_GRAIN)
        assertEquals(8, withBoth.nodes.size)

        // Neutral newly inserted nodes must be skipped by GPU bridge
        val neutralPlan = EditGraphGpuBridge.compile(withBoth, showBeforeOriginal = false, dirtyTracker = tracker)
        assertTrue(neutralPlan.activeNodes.isEmpty())

        // Populate both Detail & Clarity and Film Grain with non-neutral params and a mask
        val edited = withBoth
            .updateParameter(detailId, EditGraph.PARAM_STRUCTURE, NodeParamValue.FloatValue(0.32f))
            .updateParameter(detailId, EditGraph.PARAM_SHARPEN_AMOUNT, NodeParamValue.FloatValue(0.45f))
            .updateParameter(detailId, EditGraph.PARAM_SHARPEN_RADIUS, NodeParamValue.FloatValue(1.6f))
            .updateParameter(detailId, EditGraph.PARAM_HALO_CONTROL, NodeParamValue.FloatValue(0.75f))
            .updateParameter(detailId, EditGraph.PARAM_CLARITY, NodeParamValue.FloatValue(0.22f))
            .updateParameter(grainId, EditGraph.PARAM_GRAIN_AMOUNT, NodeParamValue.FloatValue(0.38f))
            .updateParameter(grainId, EditGraph.PARAM_GRAIN_SIZE, NodeParamValue.FloatValue(1.8f))
            .updateParameter(grainId, EditGraph.PARAM_GRAIN_ROUGHNESS, NodeParamValue.FloatValue(0.62f))
            .updateParameter(grainId, EditGraph.PARAM_GRAIN_SHADOW_WEIGHT, NodeParamValue.FloatValue(0.55f))
            .updateParameter(grainId, EditGraph.PARAM_GRAIN_MIDTONE_WEIGHT, NodeParamValue.FloatValue(0.90f))
            .updateParameter(grainId, EditGraph.PARAM_GRAIN_HIGHLIGHT_WEIGHT, NodeParamValue.FloatValue(0.20f))
            .updateParameter(grainId, EditGraph.PARAM_GRAIN_SEED, NodeParamValue.IntValue(421))
            .let { g ->
                EditorGraphMutations.setNodeMask(g, detailId, StudioMaskPreset.RADIAL_CENTER, inverted = false, feather = 0.6f)
            }

        val plan = EditGraphGpuBridge.compile(edited, showBeforeOriginal = false, dirtyTracker = tracker)
        assertEquals(2, plan.activeNodes.size)

        val detailGpu = plan.activeNodes[0]
        assertEquals(EditGraphGpuBridge.SHADER_KIND_DETAIL_CLARITY, detailGpu.shaderKindId)
        assertEquals(0.22f, detailGpu.p0, 1e-5f) // clarity
        assertEquals(0.32f, detailGpu.p1, 1e-5f) // structure
        assertEquals(0.45f, detailGpu.p2, 1e-5f) // sharpenAmount
        assertEquals(1.6f, detailGpu.p3, 1e-5f)  // sharpenRadius
        assertEquals(0.75f, detailGpu.p4, 1e-5f) // haloControl
        assertEquals(StudioMaskPreset.RADIAL_CENTER.shaderMaskType, detailGpu.mask.maskType)

        val grainGpu = plan.activeNodes[1]
        assertEquals(EditGraphGpuBridge.SHADER_KIND_FILM_GRAIN, grainGpu.shaderKindId)
        assertEquals(0.38f, grainGpu.p0, 1e-5f)
        assertEquals(1.8f, grainGpu.p1, 1e-5f)
        assertEquals(0.62f, grainGpu.p2, 1e-5f)
        assertEquals(0.55f, grainGpu.p3, 1e-5f)
        assertEquals(0.90f, grainGpu.p4, 1e-5f)
        assertEquals(0.20f, grainGpu.p5, 1e-5f)
        assertEquals(421f, grainGpu.p6, 1e-5f)

        // Modifying ONLY Film Grain leaves Detail & Clarity and all upstream nodes clean in dirty tracker
        val grainOnlyEdit = edited.updateParameter(grainId, EditGraph.PARAM_GRAIN_SEED, NodeParamValue.IntValue(777))
        val plan2 = EditGraphGpuBridge.compile(grainOnlyEdit, showBeforeOriginal = false, dirtyTracker = tracker)
        assertTrue(detailId in plan2.dirtyDiff.cleanNodeIds)
        assertTrue(grainId in plan2.dirtyDiff.dirtyNodeIds)
        assertEquals(777f, plan2.activeNodes[1].p6, 1e-5f)

        // Full .pxe JSON serialization round-trip preserves all Detail & Film Grain params + int seed + mask
        val encoded = PxeRecipeCodec.encode(grainOnlyEdit)
        val decoded = PxeRecipeCodec.decode(encoded)
        assertTrue(decoded is AppResult.Success)
        val restored = (decoded as AppResult.Success).data.graph

        val restoredDetail = restored.findNode(detailId)
        val restoredGrain = restored.findNode(grainId)
        assertNotNull(restoredDetail)
        assertNotNull(restoredGrain)

        val dParams = DetailStructureParams.fromNode(restoredDetail!!)
        assertEquals(0.32f, dParams.structure, 1e-4f)
        assertEquals(0.45f, dParams.sharpenAmount, 1e-4f)
        assertEquals(1.6f, dParams.sharpenRadius, 1e-4f)
        assertEquals(0.75f, dParams.haloControl, 1e-4f)
        assertEquals(0.22f, dParams.clarity, 1e-4f)
        assertEquals(StudioMaskPreset.RADIAL_CENTER, StudioMaskPreset.fromMaskReference(restoredDetail.maskRef))

        val gParams = FilmGrainParams.fromNode(restoredGrain!!)
        assertEquals(0.38f, gParams.amount, 1e-4f)
        assertEquals(1.8f, gParams.size, 1e-4f)
        assertEquals(0.62f, gParams.roughness, 1e-4f)
        assertEquals(0.55f, gParams.shadowWeight, 1e-4f)
        assertEquals(0.90f, gParams.midtoneWeight, 1e-4f)
        assertEquals(0.20f, gParams.highlightWeight, 1e-4f)
        assertEquals(777, gParams.seed)
    }

    @Test
    fun toolHubAutoActionsAndGestureParamsCoverDetailAndFilmGrain() {
        // Tool Hub search & category filtering include Film Grain & Detail
        val grainMatches = StudioToolCatalog.filter(ToolHubCategory.ALL, "grain")
        assertEquals(listOf(EditNodeKind.FILM_GRAIN), grainMatches.map { it.kind })
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.STYLE, "").any { it.kind == EditNodeKind.FILM_GRAIN })
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.REFINE, "").any { it.kind == EditNodeKind.SHARPEN_DETAIL })

        val base = EditGraph.defaultStudioGraph("content://photo/gestures")
        val (withDetail, detailId) = EditorGraphMutations.selectOrInsertToolNode(base, EditNodeKind.SHARPEN_DETAIL)
        val (withBoth, grainId) = EditorGraphMutations.selectOrInsertToolNode(withDetail, EditNodeKind.FILM_GRAIN)

        // Auto action on Detail & Clarity sets non-neutral balanced values
        val (afterAutoDetail, detailMsg) = EditorGraphMutations.applyAutoForNode(
            graph = withBoth,
            node = withBoth.findNode(detailId)!!,
            histogram = null,
            wbSuggestion = null
        )
        assertTrue(detailMsg.contains("Detail"))
        assertFalse(DetailStructureParams.fromNode(afterAutoDetail.findNode(detailId)!!).isNeutral())

        // Auto action on Film Grain applies 35mm fine film grain
        val (afterAutoGrain, grainMsg) = EditorGraphMutations.applyAutoForNode(
            graph = afterAutoDetail,
            node = afterAutoDetail.findNode(grainId)!!,
            histogram = null,
            wbSuggestion = null
        )
        assertTrue(grainMsg.contains("Film Grain"))
        assertFalse(FilmGrainParams.fromNode(afterAutoGrain.findNode(grainId)!!).isNeutral())

        // Gesture parameter formatting & round-trip mutation for Radius and Integer Seed
        val detailNode = afterAutoGrain.findNode(detailId)!!
        val detailSpecs = EditorGestureEngine.paramsForNode(detailNode)
        val radiusSpec = detailSpecs.first { it.key == EditGraph.PARAM_SHARPEN_RADIUS }
        assertEquals("1.8 px", EditorGestureEngine.formatParamValue(radiusSpec, 1.8f))

        val grainNode = afterAutoGrain.findNode(grainId)!!
        val grainSpecs = EditorGestureEngine.paramsForNode(grainNode)
        val seedSpec = grainSpecs.first { it.key == EditGraph.PARAM_GRAIN_SEED }
        assertTrue(seedSpec.isIntParam)
        assertEquals("#512", EditorGestureEngine.formatParamValue(seedSpec, 512f))

        val afterSeedSwipe = EditorGraphMutations.applyParamValue(
            graph = afterAutoGrain,
            node = grainNode,
            spec = seedSpec,
            curveChannel = CurveChannel.MASTER,
            value = 512.4f
        )
        val updatedGrainNode = afterSeedSwipe.findNode(grainId)!!
        assertEquals(512, updatedGrainNode.intParam(EditGraph.PARAM_GRAIN_SEED))
        assertTrue(abs(EditorGestureEngine.readParamValue(updatedGrainNode, seedSpec) - 512f) < 1e-4f)
    }
}
