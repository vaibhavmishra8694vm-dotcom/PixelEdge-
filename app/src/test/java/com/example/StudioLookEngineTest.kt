package com.example

import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.MaskReference
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.graph.StudioLookCodec
import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.LevelsParams
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.ToneCurveEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioLookEngineTest {

    @Test
    fun builtInLooksCatalogCoversAllPacksWithValidParameters() {
        val builtIns = StudioLookCatalog.builtInLooks
        assertTrue(builtIns.size >= 150)
        assertTrue(builtIns.any { it.category == LookPackCategory.FILM_COLOR })
        assertTrue(builtIns.any { it.category == LookPackCategory.FILM_BW })
        assertTrue(builtIns.any { it.category == LookPackCategory.CINEMA })
        assertTrue(builtIns.any { it.category == LookPackCategory.PORTRAIT })
        assertTrue(builtIns.any { it.category == LookPackCategory.INDIA })
        assertTrue(builtIns.all { it.isBuiltIn && it.nodeRecipes.isNotEmpty() })
        assertEquals(builtIns.size, builtIns.map { it.id }.toSet().size)
    }

    @Test
    fun applyLookScalesEffectMagnitudeWithoutRotatingHuesOrBreakingCurves() {
        val cinestill = StudioLookCatalog.findBuiltIn("film_cinestill_800t")!!
        val baseGraph = EditGraph.defaultStudioGraph("content://photo/1")

        val atHalf = StudioLookEngine.applyLook(baseGraph, cinestill, strength = 0.5f)
        val atFull = StudioLookEngine.applyLook(baseGraph, cinestill, strength = 1.0f)
        val atBoost = StudioLookEngine.applyLook(baseGraph, cinestill, strength = 1.5f)
        val atZero = StudioLookEngine.applyLook(baseGraph, cinestill, strength = 0.0f)

        assertEquals("film_cinestill_800t", atHalf.activeLook?.lookId)
        assertEquals(0.5f, atHalf.activeLook?.strength ?: -1f, 0.001f)
        assertEquals(1.5f, atBoost.activeLook?.strength ?: -1f, 0.001f)

        // Character hue angles remain fixed while shadow saturation scales smoothly
        val halfGrade = atHalf.nodes.first { it.kind == EditNodeKind.COLOR_GRADE_LUT }
        val fullGrade = atFull.nodes.first { it.kind == EditNodeKind.COLOR_GRADE_LUT }
        val boostGrade = atBoost.nodes.first { it.kind == EditNodeKind.COLOR_GRADE_LUT }
        assertEquals(
            fullGrade.floatParam(EditGraph.PARAM_GRADE_SHADOW_HUE),
            halfGrade.floatParam(EditGraph.PARAM_GRADE_SHADOW_HUE),
            0.001f
        )
        assertTrue(halfGrade.floatParam(EditGraph.PARAM_GRADE_SHADOW_SAT) < fullGrade.floatParam(EditGraph.PARAM_GRADE_SHADOW_SAT))
        assertTrue(boostGrade.floatParam(EditGraph.PARAM_GRADE_SHADOW_SAT) >= fullGrade.floatParam(EditGraph.PARAM_GRADE_SHADOW_SAT))

        // Strength 0f restores look nodes to neutral parameters cleanly
        val zeroWb = atZero.nodes.first { it.kind == EditNodeKind.WHITE_BALANCE }
        assertEquals(0f, zeroWb.floatParam(EditGraph.PARAM_TEMPERATURE), 0.001f)

        // Spline curves remain sorted & bounded in [0, 1] and Levels never invert even at 150%
        val boostCurve = atBoost.nodes.first { it.kind == EditNodeKind.CURVE }
        val pts = ToneCurveEngine.decodePoints(boostCurve.floatListParam(CurveChannel.MASTER.paramKey))
        for (i in 1 until pts.size) {
            assertTrue(pts[i].x >= pts[i - 1].x)
            assertTrue(pts[i].y in 0f..1f)
        }
        val inBlack = boostCurve.floatParam(EditGraph.PARAM_LEVELS_IN_BLACK, 0f)
        val inWhite = boostCurve.floatParam(EditGraph.PARAM_LEVELS_IN_WHITE, 1f)
        val gamma = boostCurve.floatParam(EditGraph.PARAM_LEVELS_GAMMA, 1f)
        assertTrue(inWhite > inBlack)
        assertTrue(gamma in LevelsParams.MIN_GAMMA..LevelsParams.MAX_GAMMA)
    }

    @Test
    fun applyLookAndClearLookPreserveGeometryHealingSelectiveDenoiseAndMasks() {
        val cropNode = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("node_crop"))
            .copy(
                parameters = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("node_crop"))
                    .parameters + (EditGraph.PARAM_ROTATION_TURNS to NodeParamValue.IntValue(1))
            )
        val healNode = EditGraph.defaultNodeForKind(EditNodeKind.HEAL_RETOUCH, EditNodeId("node_heal"))
            .copy(
                parameters = mapOf(
                    EditGraph.PARAM_HEAL_STROKES to NodeParamValue.FloatListValue(listOf(0.3f, 0.4f, 0.04f, 0.5f, 0.5f, 0.6f, 1f, 0f))
                )
            )
        val selectiveNode = EditGraph.defaultNodeForKind(EditNodeKind.SELECTIVE_POINTS, EditNodeId("node_sel"))
            .copy(
                parameters = mapOf(
                    EditGraph.PARAM_SELECTIVE_POINTS to NodeParamValue.FloatListValue(listOf(0.5f, 0.5f, 0.25f, 0.4f, 0f, 0f, 0f, 0f, 0.5f, 0.5f, 0.5f, 0.5f, 1f))
                )
            )
        val denoiseNode = EditGraph.defaultNodeForKind(EditNodeKind.NOISE_REDUCTION, EditNodeId("node_nr"))
            .copy(
                parameters = mapOf(EditGraph.PARAM_DENOISE_LUMA to NodeParamValue.FloatValue(0.42f))
            )
        val linearMask = NodeMaskStack(
            components = listOf(
                MaskComponent.LinearGradient(
                    id = "comp_1",
                    combineMode = MaskCombineMode.ADD
                )
            )
        )
        val graph = EditGraph.defaultStudioGraph("content://photo/2").let { g ->
            g.copy(
                nodes = listOf(cropNode, healNode, denoiseNode) +
                    g.nodes.map {
                        if (it.kind == EditNodeKind.EXPOSURE_TONE) {
                            it.copy(maskRef = MaskReference("legacy_mask"), maskStack = linearMask)
                        } else {
                            it
                        }
                    } +
                    listOf(selectiveNode)
            )
        }

        val portra = StudioLookCatalog.findBuiltIn("film_portra_400")!!
        val applied = StudioLookEngine.applyLook(graph, portra, strength = 1.0f)

        // Non-look nodes remain untouched and crop/heal stay upstream of inserted look nodes
        assertEquals(1, applied.nodes.first { it.kind == EditNodeKind.CROP_TRANSFORM }.intParam(EditGraph.PARAM_ROTATION_TURNS))
        assertEquals(8, applied.nodes.first { it.kind == EditNodeKind.HEAL_RETOUCH }.floatListParam(EditGraph.PARAM_HEAL_STROKES)?.size)
        assertEquals(0.42f, applied.nodes.first { it.kind == EditNodeKind.NOISE_REDUCTION }.floatParam(EditGraph.PARAM_DENOISE_LUMA), 0.001f)
        assertEquals(13, applied.nodes.first { it.kind == EditNodeKind.SELECTIVE_POINTS }.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS)?.size)
        val cropIdx = applied.nodes.indexOfFirst { it.kind == EditNodeKind.CROP_TRANSFORM }
        val grainIdx = applied.nodes.indexOfFirst { it.kind == EditNodeKind.FILM_GRAIN }
        assertTrue(grainIdx > cropIdx)

        // Existing node maskStack & maskRef are preserved across look application and clearLook
        val maskedExposure = applied.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        assertEquals(linearMask, maskedExposure.maskStack)
        assertEquals("legacy_mask", maskedExposure.maskRef?.maskId)

        val cleared = StudioLookEngine.clearLook(applied)
        assertNull(cleared.activeLook)
        assertEquals(linearMask, cleared.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }.maskStack)
        assertEquals(1, cleared.nodes.first { it.kind == EditNodeKind.CROP_TRANSFORM }.intParam(EditGraph.PARAM_ROTATION_TURNS))
    }

    @Test
    fun captureCustomPresetAndStudioLookCodecRoundTripCleanly() {
        val velvia = StudioLookCatalog.findBuiltIn("film_velvia_vivid")!!
        val base = EditGraph.defaultStudioGraph("content://photo/3")
            .addNode(EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("crop_1")), 0)
        val styled = StudioLookEngine.applyLook(base, velvia, 1.0f)

        val custom = StudioLookEngine.captureCustomPreset(
            graph = styled,
            id = "custom_velvia_mod",
            name = "My Velvia Mix",
            subtitle = "Punchy Landscape",
            timestampMillis = 123456789L
        )
        assertEquals(LookPackCategory.CUSTOM, custom.category)
        assertTrue(!custom.isBuiltIn)
        assertTrue(!custom.nodeRecipes.containsKey(EditNodeKind.CROP_TRANSFORM))
        assertTrue(custom.nodeRecipes.isNotEmpty())

        val json = StudioLookCodec.encode(custom, pretty = true)
        val decoded = StudioLookCodec.decode(json)
        assertTrue(decoded is AppResult.Success)
        val restored = (decoded as AppResult.Success).data
        assertEquals(custom.id, restored.id)
        assertEquals(custom.name, restored.name)
        assertEquals(custom.subtitle, restored.subtitle)
        assertEquals(custom.swatch, restored.swatch)
        assertEquals(custom.nodeRecipes.keys, restored.nodeRecipes.keys)

        assertTrue(StudioLookCodec.decode("{}") is AppResult.Error)
        assertTrue(StudioLookCodec.decode("{\"format\":\"wrong\"}") is AppResult.Error)
    }

    @Test
    fun dirtyTrackerPreservesUpstreamCacheWhenSwitchingLooks() {
        val tracker = EditGraphDirtyTracker<Unit>()
        val crop = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("node_crop"))
        val initial = EditGraph.defaultStudioGraph("content://photo/4").addNode(crop, 0)

        tracker.evaluateDiff(initial)
        val afterPortra = StudioLookEngine.applyLook(initial, StudioLookCatalog.findBuiltIn("film_portra_400")!!, 1.0f)
        val report = tracker.evaluateDiff(afterPortra)

        // Upstream crop node remains a clean cache hit when switching creative looks
        assertTrue(report.cleanNodeIds.contains(EditNodeId("node_crop")))
    }

    @Test
    fun pxeRecipeCodecPreservesActiveLookAndBackwardCompatWithoutLook() {
        val base = EditGraph.defaultStudioGraph("content://photo/5")
        val legacyJson = PxeRecipeCodec.encode(base, pretty = false)
        val legacyDecoded = (PxeRecipeCodec.decode(legacyJson) as AppResult.Success).data
        assertNull(legacyDecoded.graph.activeLook)

        val look = StudioLookCatalog.findBuiltIn("cinema_teal_amber")!!
        val styled = StudioLookEngine.applyLook(base, look, 0.78f)
        val styledJson = PxeRecipeCodec.encode(styled, pretty = true)
        val styledDecoded = (PxeRecipeCodec.decode(styledJson) as AppResult.Success).data

        val restoredMeta: ActiveLookMetadata? = styledDecoded.graph.activeLook
        assertNotNull(restoredMeta)
        assertEquals("cinema_teal_amber", restoredMeta?.lookId)
        assertEquals("Teal & Amber", restoredMeta?.lookName)
        assertEquals(0.78f, restoredMeta?.strength ?: 0f, 0.001f)
    }
}
