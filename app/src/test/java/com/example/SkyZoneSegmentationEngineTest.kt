package com.example

import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SkyZoneSegmentationEngine
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SubjectSegmentationEngine
import com.example.ui.editor.EditorMaskMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Pure-JVM unit tests for Step P5S2:
 * - 100% offline deterministic Smart Sky & Upper-Horizon segmentation.
 * - Ridge/peak horizon exclusion + non-sky / uniform / empty graceful fallback (zero NaN/Inf).
 * - Multi-mask combining (Sky + Radial + Brush + Invert + P4S3 Refine) & seamless 50MP tiling.
 * - Generation-guarded async/draft tokens & lease-guarded bitmap retire safety.
 * - EditGraphDirtyTracker invalidation, Undo/Redo, and `.pxe` recipe round-trip for SKY.
 */
class SkyZoneSegmentationEngineTest {

    private fun buildMountainLandscape(w: Int = 96, h: Int = 96): IntArray {
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val v = (y + 0.5f) / h.toFloat()
            val rowOff = y * w
            for (x in 0 until w) {
                val u = (x + 0.5f) / w.toFloat()
                // Mountain peak jutting up to v = 0.24 around u = 0.50; horizon at 0.58 on sides
                val peak = 0.34f * (1f - (abs(u - 0.5f) / 0.24f).coerceIn(0f, 1f))
                val horizonV = 0.58f - peak
                pixels[rowOff + x] = if (v < horizonV) {
                    // Crisp azure daylight sky gradient
                    val r = (75 + (v * 90f).toInt()).coerceIn(0, 255)
                    val g = (145 + (v * 65f).toInt()).coerceIn(0, 255)
                    val b = (232 - (v * 15f).toInt()).coerceIn(0, 255)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    // Textured dark mountain rock & forest floor
                    val tex = ((x * 3 + y * 5) % 5) * 6
                    val r = (28 + tex).coerceIn(0, 255)
                    val g = (42 + tex).coerceIn(0, 255)
                    val b = (30 + tex / 2).coerceIn(0, 255)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        return pixels
    }

    private fun buildGoldenSunsetLandscape(w: Int = 96, h: Int = 96): IntArray {
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val v = (y + 0.5f) / h.toFloat()
            val rowOff = y * w
            for (x in 0 until w) {
                pixels[rowOff + x] = if (v < 0.52f) {
                    val warmT = (v / 0.52f).coerceIn(0f, 1f)
                    val r = (228 + warmT * 24f).toInt().coerceIn(0, 255)
                    val g = (145 + warmT * 45f).toInt().coerceIn(0, 255)
                    val b = (110 - warmT * 25f).toInt().coerceIn(0, 255)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    (0xFF shl 24) or (20 shl 16) or (22 shl 8) or 26
                }
            }
        }
        return pixels
    }

    @Test
    fun segmentSkyRgbPixels_isolatesDaylightSkyAndExcludesMountainPeak() {
        val pixels = buildMountainLandscape(96, 96)
        val res = SkyZoneSegmentationEngine.segmentSkyRgbPixels(pixels, 96, 96)

        assertFalse("Clear landscape sky must not use fallback", res.isFallback)
        assertTrue("Expected solid sky confidence (${res.confidence})", res.confidence >= 0.35f)
        assertTrue(res.alphaGrid.all { it.isFinite() && it in 0f..1f })

        val leftSky = SubjectSegmentationEngine.sampleAtUv(res.alphaGrid, res.width, res.height, 0.12f, 0.42f)
        val topSky = SubjectSegmentationEngine.sampleAtUv(res.alphaGrid, res.width, res.height, 0.85f, 0.15f)
        val peakInterior = SubjectSegmentationEngine.sampleAtUv(res.alphaGrid, res.width, res.height, 0.50f, 0.36f)
        val valleyTerrain = SubjectSegmentationEngine.sampleAtUv(res.alphaGrid, res.width, res.height, 0.25f, 0.82f)

        assertTrue(
            "Expected high sky weights ($leftSky, $topSky) vs low terrain/peak ($peakInterior, $valleyTerrain)",
            leftSky > 0.70f && topSky > 0.75f && peakInterior < 0.28f && valleyTerrain < 0.20f
        )
    }

    @Test
    fun segmentSkyRgbPixels_handlesGoldenHourSky() {
        val pixels = buildGoldenSunsetLandscape(96, 96)
        val res = SkyZoneSegmentationEngine.segmentSkyRgbPixels(pixels, 96, 96)

        assertTrue(res.alphaGrid.all { it.isFinite() && it in 0f..1f })
        val upperSky = SubjectSegmentationEngine.sampleAtUv(res.alphaGrid, res.width, res.height, 0.5f, 0.20f)
        val ground = SubjectSegmentationEngine.sampleAtUv(res.alphaGrid, res.width, res.height, 0.5f, 0.80f)
        assertTrue("Expected upper golden sky ($upperSky) > ground ($ground)", upperSky > 0.65f && ground < 0.22f)
    }

    @Test
    fun nonSkyUniformAndEmptyInputs_returnZeroNaNUpperHorizonFallback() {
        val empty = SkyZoneSegmentationEngine.segmentSkyRgbPixels(IntArray(0), 0, 0)
        assertTrue(empty.isFallback)
        assertEquals(SkyZoneSegmentationEngine.FALLBACK_GRID_SIZE, empty.width)
        assertTrue(empty.alphaGrid.all { it.isFinite() && it in 0f..1f })

        val uniform = IntArray(48 * 48) { (0xFF shl 24) or (90 shl 16) or (90 shl 8) or 90 }
        val flat = SkyZoneSegmentationEngine.segmentSkyRgbPixels(uniform, 48, 48)
        assertTrue("Uniform scene should return deterministic fallback", flat.isFallback)
        assertTrue(flat.alphaGrid.all { it.isFinite() && it in 0f..1f })

        // Dark forest top + bright sunlit concrete floor -> no sky in top band -> fallback
        val nonSky = IntArray(64 * 64) { idx ->
            val y = idx / 64
            if (y < 32) {
                (0xFF shl 24) or (18 shl 16) or (26 shl 8) or 14
            } else {
                (0xFF shl 24) or (190 shl 16) or (186 shl 8) or 180
            }
        }
        val nonSkyRes = SkyZoneSegmentationEngine.segmentSkyRgbPixels(nonSky, 64, 64)
        assertTrue(nonSkyRes.isFallback)
        val topFallback = SubjectSegmentationEngine.sampleAtUv(nonSkyRes.alphaGrid, nonSkyRes.width, nonSkyRes.height, 0.5f, 0.08f)
        val lowFallback = SubjectSegmentationEngine.sampleAtUv(nonSkyRes.alphaGrid, nonSkyRes.width, nonSkyRes.height, 0.5f, 0.85f)
        assertTrue("Fallback gradient must favor top horizon ($topFallback vs $lowFallback)", topFallback > 0.85f && lowFallback < 0.05f)
    }

    @Test
    fun combineInvertRefineAndTileSampling_areConsistentAndSeamless() {
        val pixels = buildMountainLandscape(96, 72)
        val skySeg = SkyZoneSegmentationEngine.segmentSkyRgbPixels(pixels, 96, 72)
        val skyComp = MaskComponent.SubjectSegmentation(
            id = "sky_main",
            target = SubjectMaskTarget.SKY,
            maskWidth = skySeg.width,
            maskHeight = skySeg.height,
            alphaB64 = skySeg.alphaB64,
            confidence = skySeg.confidence,
            isFallback = skySeg.isFallback
        )
        val radialCrop = MaskComponent.RadialGradient(
            id = "sky_center_lim",
            combineMode = MaskCombineMode.INTERSECT,
            centerX = 0.25f,
            centerY = 0.25f,
            radiusX = 0.30f,
            radiusY = 0.30f,
            feather = 0.35f
        )
        val subtractStroke = MaskComponent.BrushLayer(
            id = "sky_erase",
            combineMode = MaskCombineMode.SUBTRACT,
            strokes = listOf(
                MaskBrushStroke(
                    points = listOf(MaskBrushPoint(0.25f, 0.25f), MaskBrushPoint(0.26f, 0.25f)),
                    size = 0.07f,
                    feather = 0.2f,
                    flow = 1f,
                    opacity = 1f
                )
            )
        )
        val rawStack = NodeMaskStack(
            components = listOf(skyComp, radialCrop, subtractStroke)
        )
        val insideLeftSky = MaskEngine.evaluateStackAt(rawStack, 0.14f, 0.22f, 96f / 72f)
        val erasedHole = MaskEngine.evaluateStackAt(rawStack, 0.25f, 0.25f, 96f / 72f)
        val outsideIntersect = MaskEngine.evaluateStackAt(rawStack, 0.90f, 0.12f, 96f / 72f)
        val refinedErased = MaskEngine.evaluateStackAt(
            rawStack.copy(refinement = MaskRefinementParams(density = 0.80f)),
            0.25f,
            0.25f,
            96f / 72f
        )

        assertTrue("Combined sky + intersect near 0.14,0.22 should stay active ($insideLeftSky)", insideLeftSky > 0.80f)
        assertTrue("Brushed subtraction should punch hole ($erasedHole)", erasedHole < 0.05f)
        assertTrue("Outside radial intersect must drop to 0 ($outsideIntersect)", outsideIntersect < 0.02f)
        assertEquals(0.20f, refinedErased, 0.03f)

        // Seamless tile boundary sampling check across u = 0.50
        val leftTile = SubjectSegmentationEngine.sampleTileAlphaGrid(
            alphaGrid = skySeg.alphaGrid,
            gridWidth = skySeg.width,
            gridHeight = skySeg.height,
            targetWidth = 32,
            targetHeight = 32,
            uvLeft = 0f,
            uvTop = 0f,
            uvWidth = 0.5f,
            uvHeight = 1f
        )
        val rightTile = SubjectSegmentationEngine.sampleTileAlphaGrid(
            alphaGrid = skySeg.alphaGrid,
            gridWidth = skySeg.width,
            gridHeight = skySeg.height,
            targetWidth = 32,
            targetHeight = 32,
            uvLeft = 0.5f,
            uvTop = 0f,
            uvWidth = 0.5f,
            uvHeight = 1f
        )
        for (row in 0 until 32) {
            val lEdge = leftTile[row * 32 + 31]
            val rEdge = rightTile[row * 32]
            assertTrue("Adjacent tiles must agree across u=0.50 seam (diff=${abs(lEdge - rEdge)})", abs(lEdge - rEdge) < 0.12f)
        }
    }

    @Test
    fun generationGuardAndResourceLeaseManager_preventStaleUpdatesAndPrematureRetire() {
        val gen = MonotonicGeneration()
        val t1 = gen.advance()
        val t2 = gen.advance()
        assertFalse("Superseded generation token must fail check", gen.isCurrent(t1))
        assertTrue("Latest generation token must pass check", gen.isCurrent(t2))

        val retiredResources = mutableListOf<String>()
        val leaseMgr = ResourceLeaseManager<String>(onRetire = { retiredResources.add(it) })

        leaseMgr.replace("bitmap_v1")
        val lease1 = leaseMgr.acquireLease()
        assertNotNull(lease1)
        assertEquals("bitmap_v1", lease1!!.value)

        // Replace while worker still holds lease1 -> bitmap_v1 must NOT be retired yet
        leaseMgr.replace("bitmap_v2")
        assertTrue("Active lease must defer retirement", retiredResources.isEmpty())

        val lease2 = leaseMgr.acquireLease()
        assertNotNull(lease2)
        assertEquals("bitmap_v2", lease2!!.value)

        // Now release lease1 -> bitmap_v1 retires deterministically, bitmap_v2 stays alive
        leaseMgr.releaseLease(lease1)
        assertEquals(listOf("bitmap_v1"), retiredResources)

        leaseMgr.retireAll()
        assertEquals("bitmap_v2 still leased", listOf("bitmap_v1"), retiredResources)
        assertNull("After retireAll new leases fail", leaseMgr.acquireLease())

        leaseMgr.releaseLease(lease2)
        assertEquals(listOf("bitmap_v1", "bitmap_v2"), retiredResources)
    }

    @Test
    fun skyMask_supportsPxeRoundTripCrossFamilySwitchUndoRedoAndDirtyTracker() {
        val pixels = buildMountainLandscape(80, 80)
        val skySeg = SkyZoneSegmentationEngine.segmentSkyRgbPixels(pixels, 80, 80)
        val graph = EditGraph.defaultStudioGraph("content://sky-test")
        val upstreamNode = graph.nodes.first()
        val maskedNode = graph.nodes[1]
        val downstreamNode = graph.nodes.last()

        val history = EditGraphHistoryManager(graph)
        val (maskedGraph, compId) = EditorMaskMutations.upsertSubjectSegmentationMask(
            graph = graph,
            nodeId = maskedNode.id,
            target = SubjectMaskTarget.SKY,
            result = skySeg,
            preferredComponentId = null
        )
        assertNotNull(compId)
        history.commit(maskedGraph, "Apply Sky Mask")

        // Verify .pxe full round-trip + target switch matte invalidation
        val pxe = PxeRecipeCodec.encode(history.state().currentGraph)
        val decoded = (PxeRecipeCodec.decode(pxe) as AppResult.Success).data.graph
        val decodedSky = decoded.findNode(maskedNode.id)
            ?.effectiveMaskStack()
            ?.components
            ?.filterIsInstance<MaskComponent.SubjectSegmentation>()
            ?.firstOrNull()
        assertNotNull(decodedSky)
        assertEquals(SubjectMaskTarget.SKY, decodedSky?.target)
        assertEquals(MaskToolMode.SKY, EditorMaskMutations.toolModeForComponent(decodedSky))
        assertFalse(decodedSky!!.needsGeneration)

        val switchedToSubject = decodedSky.withTarget(SubjectMaskTarget.SUBJECT)
        assertEquals(SubjectMaskTarget.SUBJECT, switchedToSubject.target)
        assertTrue(
            "Crossing SKY -> SUBJECT matte boundary must clear stale sky matte",
            switchedToSubject.needsGeneration
        )

        // Portable recipe without alphaB64 also preserves SKY target and requests hydration
        val portablePxe = pxe.replace(Regex(",\\s*\"alphaB64\"\\s*:\\s*\"[^\"]*\""), "")
        val portableDecoded = (PxeRecipeCodec.decode(portablePxe) as AppResult.Success).data.graph
        val portableSky = portableDecoded.findNode(maskedNode.id)
            ?.effectiveMaskStack()
            ?.components
            ?.filterIsInstance<MaskComponent.SubjectSegmentation>()
            ?.firstOrNull()
        assertEquals(SubjectMaskTarget.SKY, portableSky?.target)
        assertTrue(portableSky?.needsGeneration == true)

        // Undo/Redo + DirtyTracker verification (upstream clean, masked + downstream dirty)
        val tracker = EditGraphDirtyTracker<String>()
        tracker.evaluateDiff(graph)
        val diff = tracker.evaluateDiff(history.state().currentGraph)
        assertFalse("Upstream node before masked node must remain clean", upstreamNode.id in diff.dirtyNodeIds)
        assertTrue("Masked node with new SKY mask must be dirty", maskedNode.id in diff.dirtyNodeIds)
        assertTrue("Downstream node after masked node must be dirty", downstreamNode.id in diff.dirtyNodeIds)

        val afterUndo = history.undo()
        assertTrue(afterUndo.canRedo)
        assertTrue(afterUndo.currentGraph.findNode(maskedNode.id)?.effectiveMaskStack() == null)
        val afterRedo = history.redo()
        assertTrue(afterRedo.canUndo)
        assertNotEquals(afterUndo.currentGraph, afterRedo.currentGraph)
        assertEquals(
            SubjectMaskTarget.SKY,
            afterRedo.currentGraph.findNode(maskedNode.id)?.effectiveMaskStack()?.components
                ?.filterIsInstance<MaskComponent.SubjectSegmentation>()?.firstOrNull()?.target
        )
    }

    @Test
    fun phase2_filterTopConnectedSkyComponents_rejectsIsolatedLowerBrightPatchAndTinyFlecks() {
        val w = 40
        val h = 40
        val grid = FloatArray(w * h)
        // Real sky block connected to top border (rows 0..10, full width -> 440 px >= 2%)
        for (y in 0..10) {
            for (x in 0 until w) {
                grid[y * w + x] = 0.9f
            }
        }
        // Large disconnected lower bright patch (rows 22..32, cols 10..28) -> MUST be rejected
        for (y in 22..32) {
            for (x in 10..28) {
                grid[y * w + x] = 0.95f
            }
        }
        // Tiny isolated fleck near bottom (3 pixels) -> MUST be rejected
        grid[38 * w + 5] = 0.85f
        grid[38 * w + 6] = 0.85f
        grid[39 * w + 5] = 0.85f

        val filtered = SkyZoneSegmentationEngine.filterTopConnectedSkyComponents(grid, w, h)
        assertEquals(0.9f, filtered[2 * w + 20], 0.001f)
        assertEquals("Disconnected lower bright patch must be zeroed", 0f, filtered[27 * w + 18], 0.001f)
        assertEquals("Tiny lower fleck must be zeroed", 0f, filtered[38 * w + 5], 0.001f)
    }

    @Test
    fun phase2_indoorSmallBrightLampNearTop_returnsHonestFallback() {
        val w = 64
        val h = 64
        val pixels = IntArray(w * h) { (0xFF shl 24) or (34 shl 16) or (30 shl 8) or 28 }
        // Small bright white lamp hanging near top border (~1.2% area)
        for (y in 4..9) {
            for (x in 28..35) {
                pixels[y * w + x] = (0xFF shl 24) or (250 shl 16) or (248 shl 8) or 240
            }
        }
        // Bright white window far below (disconnected from top border)
        for (y in 28..48) {
            for (x in 18..46) {
                pixels[y * w + x] = (0xFF shl 24) or (242 shl 16) or (244 shl 8) or 246
            }
        }
        val res = SkyZoneSegmentationEngine.segmentSkyRgbPixels(pixels, w, h)
        assertTrue("Indoor scene with lamp + disconnected window must fall back honestly", res.isFallback)
        assertTrue(res.alphaGrid.all { it.isFinite() && it in 0f..1f })
    }
}
