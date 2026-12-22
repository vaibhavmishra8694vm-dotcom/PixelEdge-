package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.BloomGlowParams
import com.example.core.imaging.ChromaticAberrationParams
import com.example.core.imaging.DehazeParams
import com.example.core.imaging.HalationParams
import com.example.core.imaging.LuminanceHistogram
import com.example.core.imaging.NoiseReductionParams
import com.example.core.imaging.OpticalAndDenoiseEngine
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.VignetteOpticsParams
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorGraphMutations
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.StudioToolId
import com.example.ui.editor.ToolHubCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpticalAndDenoiseEngineTest {

    @Test
    fun parameterSanitizationHandlesNaNAndOutOfRangeSafely() {
        val nr = NoiseReductionParams(
            luminanceAmount = Float.NaN,
            detailPreservation = 2.5f,
            chromaAmount = -0.4f,
            chromaEdgeProtect = Float.POSITIVE_INFINITY
        ).sanitized()
        assertEquals(0f, nr.luminanceAmount, 1e-5f)
        assertEquals(1f, nr.detailPreservation, 1e-5f)
        assertEquals(0f, nr.chromaAmount, 1e-5f)
        assertEquals(NoiseReductionParams.DEFAULT_CHROMA_EDGE_PROTECT, nr.chromaEdgeProtect, 1e-5f)
        assertTrue(nr.isNeutral())

        val dehaze = DehazeParams(
            strength = 3.0f,
            depthProtect = Float.NaN,
            highlightRollOff = -1f
        ).sanitized()
        assertEquals(1f, dehaze.strength, 1e-5f)
        assertEquals(DehazeParams.DEFAULT_DEPTH_PROTECT, dehaze.depthProtect, 1e-5f)
        assertEquals(0f, dehaze.highlightRollOff, 1e-5f)
        assertFalse(dehaze.isNeutral())

        val bloom = BloomGlowParams(
            intensity = 1.4f,
            threshold = 0.01f,
            radius = 0.0f,
            warmth = -3.0f
        ).sanitized()
        assertEquals(1f, bloom.intensity, 1e-5f)
        assertEquals(BloomGlowParams.MIN_THRESHOLD, bloom.threshold, 1e-5f)
        assertEquals(BloomGlowParams.MIN_RADIUS, bloom.radius, 1e-5f)
        assertEquals(-1f, bloom.warmth, 1e-5f)

        val halation = HalationParams(
            intensity = 0.5f,
            threshold = Float.NaN,
            spread = 5f,
            warmth = -0.2f
        ).sanitized()
        assertEquals(0.5f, halation.intensity, 1e-5f)
        assertEquals(HalationParams.DEFAULT_THRESHOLD, halation.threshold, 1e-5f)
        assertEquals(1f, halation.spread, 1e-5f)
        assertEquals(0f, halation.warmth, 1e-5f)

        val ca = ChromaticAberrationParams(
            redCyanShift = -5f,
            blueYellowShift = Float.NEGATIVE_INFINITY,
            defringeAmount = 2f
        ).sanitized()
        assertEquals(-1f, ca.redCyanShift, 1e-5f)
        assertEquals(0f, ca.blueYellowShift, 1e-5f)
        assertEquals(1f, ca.defringeAmount, 1e-5f)
        assertFalse(ca.isNeutral())
    }

    @Test
    fun legacyTwoParamVignetteNodeLoadsBackwardCompatibly() {
        val legacyNode = EditNode(
            id = EditNodeId("node_vignette"),
            kind = EditNodeKind.VIGNETTE_OPTICS,
            label = "Vignette",
            parameters = mapOf(
                EditGraph.PARAM_VIGNETTE_AMOUNT to NodeParamValue.FloatValue(-0.35f),
                EditGraph.PARAM_VIGNETTE_FEATHER to NodeParamValue.FloatValue(0.75f)
            )
        )
        val parsed = VignetteOpticsParams.fromNode(legacyNode)
        assertEquals(-0.35f, parsed.amount, 1e-5f)
        assertEquals(0.75f, parsed.feather, 1e-5f)
        assertEquals(VignetteOpticsParams.DEFAULT_MIDPOINT, parsed.midpoint, 1e-5f)
        assertEquals(VignetteOpticsParams.DEFAULT_ROUNDNESS, parsed.roundness, 1e-5f)
        assertEquals(VignetteOpticsParams.DEFAULT_HIGHLIGHT_PROTECT, parsed.highlightProtection, 1e-5f)
        assertFalse(parsed.isNeutral())
    }

    @Test
    fun spatialHaloRadiiStayStrictlyWithinTileOverlapBudget() {
        val worstCaseHalo = OpticalAndDenoiseEngine.maxRequiredTileHaloPx(
            denoise = NoiseReductionParams(luminanceAmount = 1f, chromaAmount = 1f),
            dehaze = DehazeParams(strength = 1f),
            bloom = BloomGlowParams(intensity = 1f, radius = 1f),
            halation = HalationParams(intensity = 1f, spread = 1f),
            ca = ChromaticAberrationParams(redCyanShift = 1f, blueYellowShift = -1f, defringeAmount = 1f)
        )
        // TilePyramidScheduler guarantees >= 16px overlap halo even on low-memory devices
        assertTrue("Expected halo <= 8px, got $worstCaseHalo", worstCaseHalo in 1..8)
        assertEquals(0, OpticalAndDenoiseEngine.maxRequiredTileHaloPx())
    }

    @Test
    fun referenceMathForDehazeVignetteAndHalationBehavesPhysically() {
        // Dehaze transmission: neutral/negative stays 1.0; high depthProtect prevents shadow crushing
        assertEquals(1f, OpticalAndDenoiseEngine.computeDarkChannelTransmission(0.8f, 0f, 0.5f), 1e-5f)
        assertEquals(1f, OpticalAndDenoiseEngine.computeDarkChannelTransmission(0.8f, -0.5f, 0.5f), 1e-5f)
        val tLowProtect = OpticalAndDenoiseEngine.computeDarkChannelTransmission(0.95f, 1.0f, 0.0f)
        val tHighProtect = OpticalAndDenoiseEngine.computeDarkChannelTransmission(0.95f, 1.0f, 1.0f)
        assertTrue("Higher depth protection must raise minimum transmission floor", tHighProtect > tLowProtect)
        assertTrue(tLowProtect >= 0.22f - 1e-4f)
        assertTrue(tHighProtect >= 0.52f - 1e-4f)

        // Vignette mask: zero at center, strong at corner, midpoint pushes falloff outward
        val tightMid = VignetteOpticsParams(amount = -0.5f, midpoint = 0.25f, roundness = 0.5f, feather = 0.5f)
        val wideMid = VignetteOpticsParams(amount = -0.5f, midpoint = 0.80f, roundness = 0.5f, feather = 0.5f)
        assertEquals(0f, OpticalAndDenoiseEngine.computeVignetteMask(0.5f, 0.5f, 1.5f, tightMid), 1e-4f)
        assertTrue(OpticalAndDenoiseEngine.computeVignetteMask(0f, 0f, 1.5f, tightMid) > 0.65f)
        val midRadiusTight = OpticalAndDenoiseEngine.computeVignetteMask(0.22f, 0.5f, 1.5f, tightMid)
        val midRadiusWide = OpticalAndDenoiseEngine.computeVignetteMask(0.22f, 0.5f, 1.5f, wideMid)
        assertTrue("Wider midpoint should yield gentler falloff at mid-radius", midRadiusWide < midRadiusTight)

        // Halation backscatter spectrum is crimson-to-amber red-dominant
        val coolHal = OpticalAndDenoiseEngine.computeHalationTintRgb(0f)
        val warmHal = OpticalAndDenoiseEngine.computeHalationTintRgb(1f)
        assertEquals(1f, coolHal[0], 1e-5f)
        assertEquals(1f, warmHal[0], 1e-5f)
        assertTrue(warmHal[1] > coolHal[1])
        assertTrue(warmHal[2] < 0.12f)
    }

    @Test
    fun gpuBridgeCompilesOpticalNodesRespectsSmartOrderingAndDirtyCache() {
        var graph = EditGraph.defaultStudioGraph("content://photo/optics")
        val (withCrop, _) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.CROP_TRANSFORM)
        graph = withCrop
        val (withNr, nrId) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.NOISE_REDUCTION)
        graph = withNr
        val (withCa, caId) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.CHROMATIC_ABERRATION)
        graph = withCa
        val (withDehaze, dehazeId) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.DEHAZE)
        graph = withDehaze
        val (withBloom, bloomId) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.BLOOM_GLOW)
        graph = withBloom
        val (withHal, halId) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.HALATION)
        graph = withHal

        // Smart ordering: CROP_TRANSFORM at 0, CA & NOISE_REDUCTION right after crop before tone/detail
        assertEquals(EditNodeKind.CROP_TRANSFORM, graph.nodes[0].kind)
        assertTrue(graph.nodes.indexOfFirst { it.id == nrId } in 1..2)
        assertTrue(graph.nodes.indexOfFirst { it.id == caId } in 1..2)

        // Neutral optical nodes are skipped cleanly by GPU bridge
        val tracker = EditGraphDirtyTracker<Unit>()
        val neutralPlan = EditGraphGpuBridge.compile(graph, showBeforeOriginal = false, dirtyTracker = tracker)
        assertEquals(0, neutralPlan.activeNodes.size)

        // Activate all 6 optical & denoise nodes
        graph = graph
            .updateParameter(nrId, EditGraph.PARAM_DENOISE_LUMA, NodeParamValue.FloatValue(0.35f))
            .updateParameter(nrId, EditGraph.PARAM_DENOISE_CHROMA, NodeParamValue.FloatValue(0.45f))
            .updateParameter(caId, EditGraph.PARAM_CA_DEFRINGE, NodeParamValue.FloatValue(0.60f))
            .updateParameter(dehazeId, EditGraph.PARAM_DEHAZE_STRENGTH, NodeParamValue.FloatValue(0.30f))
            .updateParameter(EditNodeId("node_vignette"), EditGraph.PARAM_VIGNETTE_AMOUNT, NodeParamValue.FloatValue(-0.40f))
            .updateParameter(EditNodeId("node_vignette"), EditGraph.PARAM_VIGNETTE_MIDPOINT, NodeParamValue.FloatValue(0.42f))
            .updateParameter(bloomId, EditGraph.PARAM_BLOOM_INTENSITY, NodeParamValue.FloatValue(0.32f))
            .updateParameter(halId, EditGraph.PARAM_HALATION_INTENSITY, NodeParamValue.FloatValue(0.38f))

        val activePlan = EditGraphGpuBridge.compile(graph, showBeforeOriginal = false, dirtyTracker = tracker)
        val compiledKinds = activePlan.activeNodes.map { it.shaderKindId }.toSet()
        assertEquals(
            setOf(
                EditGraphGpuBridge.SHADER_KIND_NOISE_REDUCTION,
                EditGraphGpuBridge.SHADER_KIND_CHROMATIC_ABERRATION,
                EditGraphGpuBridge.SHADER_KIND_DEHAZE,
                EditGraphGpuBridge.SHADER_KIND_VIGNETTE,
                EditGraphGpuBridge.SHADER_KIND_BLOOM_GLOW,
                EditGraphGpuBridge.SHADER_KIND_HALATION
            ),
            compiledKinds
        )

        // Mutate only downstream HALATION -> upstream NOISE_REDUCTION stays clean!
        val tweaked = graph.updateParameter(halId, EditGraph.PARAM_HALATION_SPREAD, NodeParamValue.FloatValue(0.80f))
        val tweakedPlan = EditGraphGpuBridge.compile(tweaked, showBeforeOriginal = false, dirtyTracker = tracker)
        val diff = tweakedPlan.dirtyDiff
        assertFalse(diff.isFullCacheHit)
        assertTrue("Upstream denoise should remain clean", nrId in diff.cleanNodeIds)
        assertTrue("Modified halation should be dirty", halId in diff.dirtyNodeIds)
    }

    @Test
    fun pxeCodecRoundTripsAllOpticalAndDenoiseNodesWithMasks() {
        var graph = EditGraph.defaultStudioGraph("content://photo/pxe_optics")
        val (g1, nrId) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.NOISE_REDUCTION)
        val (g2, dehazeId) = EditorGraphMutations.selectOrInsertToolNode(g1, EditNodeKind.DEHAZE)
        val (g3, bloomId) = EditorGraphMutations.selectOrInsertToolNode(g2, EditNodeKind.BLOOM_GLOW)
        val (g4, halId) = EditorGraphMutations.selectOrInsertToolNode(g3, EditNodeKind.HALATION)
        val (g5, caId) = EditorGraphMutations.selectOrInsertToolNode(g4, EditNodeKind.CHROMATIC_ABERRATION)

        graph = g5
            .updateParameter(nrId, EditGraph.PARAM_DENOISE_LUMA, NodeParamValue.FloatValue(0.42f))
            .updateParameter(dehazeId, EditGraph.PARAM_DEHAZE_STRENGTH, NodeParamValue.FloatValue(0.28f))
            .updateParameter(bloomId, EditGraph.PARAM_BLOOM_INTENSITY, NodeParamValue.FloatValue(0.35f))
            .updateParameter(bloomId, EditGraph.PARAM_BLOOM_WARMTH, NodeParamValue.FloatValue(-0.20f))
            .updateParameter(halId, EditGraph.PARAM_HALATION_INTENSITY, NodeParamValue.FloatValue(0.44f))
            .updateParameter(caId, EditGraph.PARAM_CA_RED_CYAN, NodeParamValue.FloatValue(0.25f))
            .updateParameter(caId, EditGraph.PARAM_CA_DEFRINGE, NodeParamValue.FloatValue(0.70f))
            .setNodeBlendMode(bloomId, BlendMode.SCREEN)
            .setNodeOpacity(halId, 0.85f)
        graph = EditorGraphMutations.setNodeMask(
            graph = graph,
            nodeId = dehazeId,
            preset = StudioMaskPreset.LUMA_HIGHLIGHTS,
            inverted = false,
            feather = 0.6f
        )

        val encoded = PxeRecipeCodec.encode(graph)
        val decodedResult = PxeRecipeCodec.decode(encoded)
        assertTrue(decodedResult is AppResult.Success)
        val restored = (decodedResult as AppResult.Success).data.graph
        assertNotNull(restored.findNode(nrId))
        assertEquals(0.42f, restored.findNode(nrId)!!.floatParam(EditGraph.PARAM_DENOISE_LUMA), 1e-4f)
        assertEquals(0.28f, restored.findNode(dehazeId)!!.floatParam(EditGraph.PARAM_DEHAZE_STRENGTH), 1e-4f)
        assertEquals(StudioMaskPreset.LUMA_HIGHLIGHTS, StudioMaskPreset.fromMaskReference(restored.findNode(dehazeId)!!.maskRef))
        assertEquals(BlendMode.SCREEN, restored.findNode(bloomId)!!.blendMode)
        assertEquals(-0.20f, restored.findNode(bloomId)!!.floatParam(EditGraph.PARAM_BLOOM_WARMTH), 1e-4f)
        assertEquals(0.85f, restored.findNode(halId)!!.clampedOpacity, 1e-4f)
        assertEquals(0.25f, restored.findNode(caId)!!.floatParam(EditGraph.PARAM_CA_RED_CYAN), 1e-4f)
        assertEquals(0.70f, restored.findNode(caId)!!.floatParam(EditGraph.PARAM_CA_DEFRINGE), 1e-4f)
    }

    @Test
    fun toolHubSearchGestureSpecsAndAutoPresetsCoverAllNewTools() {
        assertEquals(33, StudioToolCatalog.filter(ToolHubCategory.ALL, "").size)
        assertEquals(
            listOf(EditNodeKind.NOISE_REDUCTION, EditNodeKind.AI_RESTORE),
            StudioToolCatalog.filter(ToolHubCategory.ALL, "denoise").map { it.kind }
        )
        assertEquals(listOf(EditNodeKind.DEHAZE), StudioToolCatalog.filter(ToolHubCategory.ALL, "dehaze").map { it.kind })
        assertEquals(listOf(EditNodeKind.BLOOM_GLOW), StudioToolCatalog.filter(ToolHubCategory.ALL, "bloom").map { it.kind })
        assertEquals(listOf(EditNodeKind.HALATION), StudioToolCatalog.filter(ToolHubCategory.ALL, "halation").map { it.kind })
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.ALL, "aberration").any { it.id == StudioToolId.CHROMATIC_ABERRATION })

        val hist = LuminanceHistogram(IntArray(256) { if (it in 40..210) 12 else 0 }, 2052)
        val kinds = listOf(
            EditNodeKind.NOISE_REDUCTION,
            EditNodeKind.DEHAZE,
            EditNodeKind.VIGNETTE_OPTICS,
            EditNodeKind.BLOOM_GLOW,
            EditNodeKind.HALATION,
            EditNodeKind.CHROMATIC_ABERRATION
        )
        var graph = EditGraph.defaultStudioGraph("content://photo/auto_optics")
        for (kind in kinds) {
            val (next, nodeId) = EditorGraphMutations.selectOrInsertToolNode(graph, kind)
            val node = next.findNode(nodeId)!!
            val specs = EditorGestureEngine.paramsForNode(node)
            assertTrue("Expected >= 4 gesture params for $kind", specs.size >= 4)
            val (afterAuto, msg) = EditorGraphMutations.applyAutoForNode(
                graph = next,
                node = node,
                histogram = hist,
                wbSuggestion = null
            )
            assertFalse("Auto message for $kind should not be a no-op", msg.startsWith("No auto"))
            assertTrue("Node $kind should be marked edited after Auto", EditorGestureEngine.isNodeEdited(afterAuto.findNode(nodeId)!!))
            graph = afterAuto
        }
    }
}
