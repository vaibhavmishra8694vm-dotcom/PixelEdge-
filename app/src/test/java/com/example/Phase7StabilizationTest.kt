package com.example

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.gpu.GpuCapabilityProfile
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.gpu.VulkanSupportInfo
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.graph.StudioLookCodec
import com.example.core.graph.StudioLookPackCodec
import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.HslBand
import com.example.core.imaging.LevelsParams
import com.example.core.imaging.LookNodeRecipe
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.LookPreviewSwatch
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.core.imaging.ToneCurveEngine
import com.example.core.ml.MemoryProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase7StabilizationTest {

    @Test
    fun allBuiltInLooksScaleAcrossZeroHalfFullAndMaxWithoutNaNOrInversion() {
        val base = EditGraph.defaultStudioGraph("content://photo/p7s3_1")
        val strengths = listOf(0f, 0.5f, 1.0f, 1.5f, Float.NaN, Float.POSITIVE_INFINITY)

        for (look in StudioLookCatalog.builtInLooks) {
            for (strength in strengths) {
                val styled = StudioLookEngine.applyLook(base, look, strength)
                val expectedStrength = StudioLookEngine.clampLookStrength(strength)
                assertEquals(look.id, styled.activeLook?.lookId)
                assertEquals(expectedStrength, styled.activeLook?.strength ?: -1f, 0.0001f)

                for (node in styled.nodes) {
                    assertTrue(node.opacity.isFinite() && node.opacity in 0f..1f)
                    for ((key, value) in node.parameters) {
                        when (value) {
                            is NodeParamValue.FloatValue -> assertTrue(
                                "Non-finite float $key on ${look.id} at $strength",
                                value.value.isFinite()
                            )
                            is NodeParamValue.FloatListValue -> {
                                value.values.forEach { f ->
                                    assertTrue(
                                        "Non-finite list item in $key on ${look.id} at $strength",
                                        f.isFinite()
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                }

                styled.nodes.firstOrNull { it.kind == EditNodeKind.CURVE }?.let { curveNode ->
                    for (channel in CurveChannel.entries) {
                        val pts = ToneCurveEngine.decodePoints(curveNode.floatListParam(channel.paramKey))
                        assertTrue(pts.size >= 2)
                        for (i in pts.indices) {
                            assertTrue(pts[i].x in 0f..1f)
                            assertTrue(pts[i].y in 0f..1f)
                            if (i > 0) {
                                assertTrue("Curve inverted on ${look.id}", pts[i].x >= pts[i - 1].x)
                            }
                        }
                    }
                    val inBlack = curveNode.floatParam(EditGraph.PARAM_LEVELS_IN_BLACK, 0f)
                    val inWhite = curveNode.floatParam(EditGraph.PARAM_LEVELS_IN_WHITE, 1f)
                    val gamma = curveNode.floatParam(EditGraph.PARAM_LEVELS_GAMMA, 1f)
                    val outBlack = curveNode.floatParam(EditGraph.PARAM_LEVELS_OUT_BLACK, 0f)
                    val outWhite = curveNode.floatParam(EditGraph.PARAM_LEVELS_OUT_WHITE, 1f)
                    assertTrue(inWhite > inBlack)
                    assertTrue(gamma in LevelsParams.MIN_GAMMA..LevelsParams.MAX_GAMMA)
                    assertTrue(outBlack in 0f..1f && outWhite in 0f..1f && outWhite >= outBlack)
                }

                styled.nodes.firstOrNull { it.kind == EditNodeKind.HSL_MIXER }?.let { hslNode ->
                    val bands = hslNode.floatListParam(EditGraph.PARAM_HSL_BANDS)
                    if (!bands.isNullOrEmpty()) {
                        assertEquals(HslBand.entries.size * 3, bands.size)
                        bands.forEach { v -> assertTrue(v in -1f..1f) }
                    }
                }
            }
        }
    }

    @Test
    fun sanitizePresetAndDecodeClampCorruptFloatValuesCleanly() {
        val corruptHsl = List(HslBand.entries.size * 3) { idx ->
            when (idx % 3) {
                0 -> 9.5f
                1 -> -8.0f
                else -> Float.NaN
            }
        }
        val corruptPreset = StudioLookPreset(
            id = "custom_corrupt",
            name = "   ",
            subtitle = "Corrupt Range Test",
            category = LookPackCategory.CUSTOM,
            isBuiltIn = false,
            swatch = LookPreviewSwatch(0xFF101010, 0xFF777777, 0xFFEEEEEE),
            nodeRecipes = mapOf(
                EditNodeKind.EXPOSURE_TONE to LookNodeRecipe(
                    kind = EditNodeKind.EXPOSURE_TONE,
                    opacity = 4.5f,
                    parameters = mapOf(
                        EditGraph.PARAM_EXPOSURE_EV to NodeParamValue.FloatValue(99f),
                        EditGraph.PARAM_CONTRAST to NodeParamValue.FloatValue(Float.NEGATIVE_INFINITY)
                    )
                ),
                EditNodeKind.CURVE to LookNodeRecipe(
                    kind = EditNodeKind.CURVE,
                    parameters = mapOf(
                        EditGraph.PARAM_LEVELS_IN_BLACK to NodeParamValue.FloatValue(0.95f),
                        EditGraph.PARAM_LEVELS_IN_WHITE to NodeParamValue.FloatValue(0.10f),
                        EditGraph.PARAM_LEVELS_GAMMA to NodeParamValue.FloatValue(42f)
                    )
                ),
                EditNodeKind.HSL_MIXER to LookNodeRecipe(
                    kind = EditNodeKind.HSL_MIXER,
                    parameters = mapOf(EditGraph.PARAM_HSL_BANDS to NodeParamValue.FloatListValue(corruptHsl))
                ),
                EditNodeKind.FILM_GRAIN to LookNodeRecipe(
                    kind = EditNodeKind.FILM_GRAIN,
                    parameters = mapOf(EditGraph.PARAM_GRAIN_AMOUNT to NodeParamValue.FloatValue(5.0f))
                )
            )
        )

        val sanitized = StudioLookEngine.sanitizePreset(corruptPreset)
        assertEquals("Custom Preset", sanitized.name)

        val expRecipe = sanitized.nodeRecipes[EditNodeKind.EXPOSURE_TONE]!!
        assertEquals(1f, expRecipe.opacity, 0.0001f)
        assertEquals(4f, (expRecipe.parameters[EditGraph.PARAM_EXPOSURE_EV] as NodeParamValue.FloatValue).value, 0.0001f)
        assertEquals(0f, (expRecipe.parameters[EditGraph.PARAM_CONTRAST] as NodeParamValue.FloatValue).value, 0.0001f)

        val curveRecipe = sanitized.nodeRecipes[EditNodeKind.CURVE]!!
        val inBlack = (curveRecipe.parameters[EditGraph.PARAM_LEVELS_IN_BLACK] as NodeParamValue.FloatValue).value
        val inWhite = (curveRecipe.parameters[EditGraph.PARAM_LEVELS_IN_WHITE] as NodeParamValue.FloatValue).value
        val gamma = (curveRecipe.parameters[EditGraph.PARAM_LEVELS_GAMMA] as NodeParamValue.FloatValue).value
        assertTrue(inWhite > inBlack)
        assertEquals(LevelsParams.MAX_GAMMA, gamma, 0.0001f)

        val hslBands = (sanitized.nodeRecipes[EditNodeKind.HSL_MIXER]!!.parameters[EditGraph.PARAM_HSL_BANDS] as NodeParamValue.FloatListValue).values
        hslBands.forEach { v -> assertTrue(v.isFinite() && v in -1f..1f) }

        val grain = (sanitized.nodeRecipes[EditNodeKind.FILM_GRAIN]!!.parameters[EditGraph.PARAM_GRAIN_AMOUNT] as NodeParamValue.FloatValue).value
        assertEquals(1f, grain, 0.0001f)

        // JSON decode of an out-of-range encoded preset also runs sanitizePreset()
        val encodedCorrupt = StudioLookCodec.encode(
            corruptPreset.copy(
                name = "Extreme External",
                nodeRecipes = mapOf(
                    EditNodeKind.EXPOSURE_TONE to LookNodeRecipe(
                        kind = EditNodeKind.EXPOSURE_TONE,
                        parameters = mapOf(EditGraph.PARAM_EXPOSURE_EV to NodeParamValue.FloatValue(-22f))
                    ),
                    EditNodeKind.FILM_GRAIN to LookNodeRecipe(
                        kind = EditNodeKind.FILM_GRAIN,
                        parameters = mapOf(EditGraph.PARAM_GRAIN_AMOUNT to NodeParamValue.FloatValue(7.5f))
                    )
                )
            )
        )
        val decoded = StudioLookCodec.decode(encodedCorrupt) as AppResult.Success
        assertEquals(
            -4f,
            (decoded.data.nodeRecipes[EditNodeKind.EXPOSURE_TONE]!!.parameters[EditGraph.PARAM_EXPOSURE_EV] as NodeParamValue.FloatValue).value,
            0.0001f
        )
        assertEquals(
            1f,
            (decoded.data.nodeRecipes[EditNodeKind.FILM_GRAIN]!!.parameters[EditGraph.PARAM_GRAIN_AMOUNT] as NodeParamValue.FloatValue).value,
            0.0001f
        )
    }

    @Test
    fun historyManagerCommitsActiveLookMetadataAndSupportsUndoRedoAndPxeRoundTrip() {
        val initial = EditGraph.defaultStudioGraph("content://photo/p7s3_3")
        val manager = EditGraphHistoryManager(initial)

        val portra = StudioLookCatalog.findBuiltIn("film_portra_400")!!
        val styled = StudioLookEngine.applyLook(initial, portra, 0.85f)
        val afterApply = manager.commit(styled, "Look: Portra 400")
        assertTrue(afterApply.canUndo)
        assertEquals("film_portra_400", afterApply.currentGraph.activeLook?.lookId)

        // Metadata-only custom preset attribution (nodes unchanged, activeLook changed) must commit to Undo stack
        val attributed = styled.withActiveLook(
            ActiveLookMetadata(lookId = "custom_warm_portra", lookName = "Warm Portra", strength = 1.0f)
        )
        val afterAttribution = manager.commit(attributed, "Save Custom Preset")
        assertEquals(2, afterAttribution.undoDepth)
        assertEquals("custom_warm_portra", afterAttribution.currentGraph.activeLook?.lookId)

        // Unlinking deleted preset also commits cleanly and supports undo/redo
        val afterUnlink = manager.commit(attributed.withActiveLook(null), "Unlink Deleted Preset")
        assertEquals(3, afterUnlink.undoDepth)
        assertNull(afterUnlink.currentGraph.activeLook)

        val undone = manager.undo()
        assertEquals("custom_warm_portra", undone.currentGraph.activeLook?.lookId)
        val redone = manager.redo()
        assertNull(redone.currentGraph.activeLook)

        // Restore attribution and verify snapshot capture/restore + .pxe round-trip
        val restoredAttr = manager.undo()
        val (snap, _) = manager.createSnapshot("Warm Variant")
        assertEquals("custom_warm_portra", snap.graph.activeLook?.lookId)

        val clearedState = manager.commit(StudioLookEngine.clearLook(restoredAttr.currentGraph), "Clear Look")
        assertNull(clearedState.currentGraph.activeLook)

        val restoredSnapState = manager.restoreSnapshot(snap.id)
        assertEquals("custom_warm_portra", restoredSnapState.currentGraph.activeLook?.lookId)

        val pxeJson = PxeRecipeCodec.encode(
            graph = restoredSnapState.currentGraph,
            snapshots = restoredSnapState.snapshots,
            pretty = false
        )
        val decodedDoc = (PxeRecipeCodec.decode(pxeJson) as AppResult.Success).data
        assertEquals("custom_warm_portra", decodedDoc.graph.activeLook?.lookId)
        assertEquals("Warm Portra", decodedDoc.graph.activeLook?.lookName)
        assertEquals(1, decodedDoc.snapshots.size)
        assertEquals("custom_warm_portra", decodedDoc.snapshots.first().graph.activeLook?.lookId)
    }

    @Test
    fun packVersioningMonotonicGenerationAndTileGridSafety() {
        val futurePackJson = """
            {
              "format": "${StudioLookPackCodec.FORMAT_TAG}",
              "packVersion": 99,
              "minAppSchemaVersion": 1,
              "presets": []
            }
        """.trimIndent()
        val futurePackResult = StudioLookPackCodec.decodePackOrSinglePreset(futurePackJson)
        assertTrue(futurePackResult is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (futurePackResult as AppResult.Error).reason)

        val futureSchemaJson = """
            {
              "format": "${StudioLookPackCodec.FORMAT_TAG}",
              "packVersion": 1,
              "minAppSchemaVersion": 999,
              "presets": []
            }
        """.trimIndent()
        val futureSchemaResult = StudioLookPackCodec.decodePackOrSinglePreset(futureSchemaJson)
        assertTrue(futureSchemaResult is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (futureSchemaResult as AppResult.Error).reason)

        val gen = MonotonicGeneration()
        val firstToken = gen.advance()
        val secondToken = gen.advance()
        assertFalse(gen.isCurrent(firstToken))
        assertTrue(gen.isCurrent(secondToken))

        val retiredValues = mutableListOf<String>()
        val leaseMgr = ResourceLeaseManager<String>(onRetire = { retiredValues.add(it) })
        leaseMgr.replace("proxy_v1")
        val lease = leaseMgr.acquireLease()!!
        leaseMgr.replace("proxy_v2")
        // Still leased, so proxy_v1 must not retire early
        assertTrue(retiredValues.isEmpty())
        leaseMgr.releaseLease(lease)
        assertEquals(listOf("proxy_v1"), retiredValues)

        val profiles = listOf(
            // Low-RAM constrained GPU (small texture size)
            GpuCapabilityProfile(
                glEsVersionString = "OpenGL ES 3.2",
                glEsMajorVersion = 3,
                glEsMinorVersion = 2,
                supportsGlEs32 = true,
                maxTextureSize = 2048,
                supportsTextureFloat = true,
                supportsColorBufferHalfFloat = true,
                supportsColorBufferFloat = false,
                glRenderer = "Test Low GPU",
                glVendor = "Test",
                vulkan = VulkanSupportInfo(false, 0, 0, 0)
            ) to MemoryProfile(
                totalRamBytes = 2L * 1024 * 1024 * 1024,
                availableRamBytes = 512L * 1024 * 1024,
                lowMemoryThresholdBytes = 256L * 1024 * 1024,
                isLowMemory = true,
                recommendedTileSizePx = 512
            ),
            // High-RAM wide GPU
            GpuCapabilityProfile(
                glEsVersionString = "OpenGL ES 3.2",
                glEsMajorVersion = 3,
                glEsMinorVersion = 2,
                supportsGlEs32 = true,
                maxTextureSize = 8192,
                supportsTextureFloat = true,
                supportsColorBufferHalfFloat = true,
                supportsColorBufferFloat = true,
                glRenderer = "Test Pro GPU",
                glVendor = "Test",
                vulkan = VulkanSupportInfo(true, 1, 1, 3)
            ) to MemoryProfile(
                totalRamBytes = 12L * 1024 * 1024 * 1024,
                availableRamBytes = 6L * 1024 * 1024 * 1024,
                lowMemoryThresholdBytes = 512L * 1024 * 1024,
                isLowMemory = false,
                recommendedTileSizePx = 2048
            )
        )

        for ((gpu, mem) in profiles) {
            val budget = TilePyramidScheduler.computeBudget(gpu, mem)
            assertTrue(budget.tileSizePx + 2 * budget.overlapHaloPx <= gpu.maxTextureSize)
            val plan = TilePyramidScheduler.buildTileGridPlan(
                imageWidth = 8192,
                imageHeight = 6144,
                tileSizePx = budget.tileSizePx,
                overlapHaloPx = budget.overlapHaloPx
            )
            assertTrue(plan.tileCount > 0)
            for (tile in plan.tiles) {
                assertTrue(tile.paddedRect.width <= gpu.maxTextureSize)
                assertTrue(tile.paddedRect.height <= gpu.maxTextureSize)
            }
        }
    }

    @Test
    fun dirtyTrackerReusesUpstreamCacheAcrossLookAndCustomPresetSwitches() {
        val tracker = EditGraphDirtyTracker<String>()
        val crop = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("node_crop"))
        val heal = EditGraph.defaultNodeForKind(EditNodeKind.HEAL_RETOUCH, EditNodeId("node_heal"))
        val base = EditGraph.defaultStudioGraph("content://photo/p7s3_5")
            .addNode(crop, 0)
            .addNode(heal, 1)

        val initDiff = tracker.evaluateDiff(base)
        val cropFp = initDiff.cumulativeFingerprints[EditNodeId("node_crop")]!!
        val healFp = initDiff.cumulativeFingerprints[EditNodeId("node_heal")]!!
        tracker.putCachedOutput(cropFp, "cached_crop")
        tracker.putCachedOutput(healFp, "cached_heal")

        // Apply built-in look
        val cinestill = StudioLookCatalog.findBuiltIn("film_cinestill_800t")!!
        val look1Graph = StudioLookEngine.applyLook(base, cinestill, 1.0f)
        val diff1 = tracker.evaluateDiff(look1Graph)
        assertTrue(diff1.cleanNodeIds.contains(EditNodeId("node_crop")))
        assertTrue(diff1.cleanNodeIds.contains(EditNodeId("node_heal")))
        assertEquals("cached_crop", tracker.getCachedOutput(diff1.cumulativeFingerprints[EditNodeId("node_crop")]!!))
        assertEquals("cached_heal", tracker.getCachedOutput(diff1.cumulativeFingerprints[EditNodeId("node_heal")]!!))

        // Capture & apply custom look, then round-trip through .pxe
        val custom = StudioLookEngine.captureCustomPreset(look1Graph, "custom_cinestill_mix", "Cinestill Mix")
        val customGraph = StudioLookEngine.applyLook(look1Graph, custom, 0.65f)
        val decodedRoundTrip = (PxeRecipeCodec.decode(PxeRecipeCodec.encode(customGraph, pretty = false)) as AppResult.Success).data.graph
        val diff2 = tracker.evaluateDiff(decodedRoundTrip)
        assertTrue(diff2.cleanNodeIds.contains(EditNodeId("node_crop")))
        assertTrue(diff2.cleanNodeIds.contains(EditNodeId("node_heal")))
        assertNotNull(tracker.getCachedOutput(diff2.cumulativeFingerprints[EditNodeId("node_heal")]!!))
    }
}
