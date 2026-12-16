package com.example

import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.NodeMaskStack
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

/**
 * Pure-JVM unit tests for Step P5S1:
 * - 100% offline deterministic Subject / Background segmentation from ARGB pixels.
 * - Foreground vs. Background complement & invert XOR semantics.
 * - Graceful deterministic fallback for empty / uniform / corrupt inputs.
 * - Continuous tile sampling continuity across 50MP tile boundaries.
 * - Deflate+Base64 encode/decode resilience & `.pxe` recipe round-trip.
 * - Boolean compositing with Brush/Eraser + P4S3 Refine + EditGraphDirtyTracker invalidation.
 */
class SubjectSegmentationEngineTest {

    private fun buildSyntheticSubjectImage(w: Int = 96, h: Int = 96): IntArray {
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val ny = (y + 0.5f) / h.toFloat()
            val rowOff = y * w
            for (x in 0 until w) {
                val nx = (x + 0.5f) / w.toFloat()
                val inSubject = kotlin.math.hypot((nx - 0.5f) / 0.22f, (ny - 0.5f) / 0.26f) <= 1f
                pixels[rowOff + x] = if (inSubject) {
                    // Warm crisp patterned subject in center
                    val stripe = ((x + y) % 4) * 18
                    val r = (210 + stripe / 2).coerceIn(0, 255)
                    val g = (95 + stripe).coerceIn(0, 255)
                    val b = (55 + stripe / 2).coerceIn(0, 255)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    // Cool sky/studio backdrop along borders
                    (0xFF shl 24) or (40 shl 16) or (85 shl 8) or 165
                }
            }
        }
        return pixels
    }

    @Test
    fun segmentRgbPixels_isolatesCenterSubjectOverBorderBackground() {
        val pixels = buildSyntheticSubjectImage(96, 96)
        val result = SubjectSegmentationEngine.segmentRgbPixels(pixels, 96, 96)

        assertFalse("Clear subject scene must not use fallback", result.isFallback)
        assertTrue("Confidence should be meaningful (${result.confidence})", result.confidence >= 0.35f)
        assertTrue(result.alphaB64.isNotBlank())
        assertEquals(result.width * result.height, result.alphaGrid.size)

        val centerAlpha = SubjectSegmentationEngine.sampleAtUv(
            result.alphaGrid, result.width, result.height, 0.5f, 0.5f
        )
        val cornerAlpha = SubjectSegmentationEngine.sampleAtUv(
            result.alphaGrid, result.width, result.height, 0.04f, 0.04f
        )
        assertTrue(
            "Expected high center foreground alpha ($centerAlpha) vs low corner ($cornerAlpha)",
            centerAlpha > 0.70f && cornerAlpha < 0.25f
        )
    }

    @Test
    fun subjectAndBackgroundTargets_invertDeterministically() {
        val pixels = buildSyntheticSubjectImage(80, 80)
        val seg = SubjectSegmentationEngine.segmentRgbPixels(pixels, 80, 80)

        val subjectComp = MaskComponent.SubjectSegmentation(
            id = "subj_1",
            target = SubjectMaskTarget.SUBJECT,
            maskWidth = seg.width,
            maskHeight = seg.height,
            alphaB64 = seg.alphaB64,
            confidence = seg.confidence,
            isFallback = seg.isFallback
        )
        val bgComp = subjectComp.withTarget(SubjectMaskTarget.BACKGROUND)
        val invSubComp = subjectComp.withInverted(true)

        val wSubCenter = MaskEngine.evaluateSubjectWeight(subjectComp, 0.5f, 0.5f)
        val wBgCenter = MaskEngine.evaluateSubjectWeight(bgComp, 0.5f, 0.5f)
        val wInvSubCenter = MaskEngine.evaluateSubjectWeight(invSubComp, 0.5f, 0.5f)

        assertEquals(1f, wSubCenter + wBgCenter, 1e-4f)
        assertEquals(wBgCenter, wInvSubCenter, 1e-4f)
        assertTrue("Background at corner must be high ($wBgCenter -> corner)",
            MaskEngine.evaluateSubjectWeight(bgComp, 0.05f, 0.05f) > 0.70f)
    }

    @Test
    fun degenerateOrUniformInputs_gracefullyUseSoftFallback() {
        val empty = SubjectSegmentationEngine.segmentRgbPixels(IntArray(0), 0, 0)
        assertTrue(empty.isFallback)
        assertEquals(SubjectSegmentationEngine.FALLBACK_GRID_SIZE, empty.width)

        val uniform = IntArray(48 * 48) { (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128 }
        val flatRes = SubjectSegmentationEngine.segmentRgbPixels(uniform, 48, 48)
        assertTrue("Uniform image must return graceful fallback", flatRes.isFallback)
        val center = SubjectSegmentationEngine.sampleAtUv(flatRes.alphaGrid, flatRes.width, flatRes.height, 0.5f, 0.48f)
        val corner = SubjectSegmentationEngine.sampleAtUv(flatRes.alphaGrid, flatRes.width, flatRes.height, 0.01f, 0.01f)
        assertTrue("Fallback center ($center) > corner ($corner)", center > corner + 0.5f)

        assertNull(SubjectSegmentationEngine.decodeAlphaB64("not-valid-base64!!!", 32, 32))
    }

    @Test
    fun tileSampling_isSeamlessAcrossAdjacentTileBoundaries() {
        val pixels = buildSyntheticSubjectImage(96, 72)
        val seg = SubjectSegmentationEngine.segmentRgbPixels(pixels, 96, 72)

        val leftTile = SubjectSegmentationEngine.sampleTileAlphaGrid(
            alphaGrid = seg.alphaGrid,
            gridWidth = seg.width,
            gridHeight = seg.height,
            targetWidth = 64,
            targetHeight = 64,
            uvLeft = 0f,
            uvTop = 0f,
            uvWidth = 0.5f,
            uvHeight = 1f
        )
        val rightTile = SubjectSegmentationEngine.sampleTileAlphaGrid(
            alphaGrid = seg.alphaGrid,
            gridWidth = seg.width,
            gridHeight = seg.height,
            targetWidth = 64,
            targetHeight = 64,
            uvLeft = 0.5f,
            uvTop = 0f,
            uvWidth = 0.5f,
            uvHeight = 1f
        )

        val seamLeft = leftTile[32 * 64 + 63]
        val seamRight = rightTile[32 * 64 + 0]
        assertEquals(
            "Adjacent tile seam values must transition continuously ($seamLeft vs $seamRight)",
            seamLeft,
            seamRight,
            0.03f
        )
        val exactRightSample = SubjectSegmentationEngine.sampleAtUv(
            seg.alphaGrid, seg.width, seg.height,
            0.5f + (0.5f / 64f) * 0.5f,
            (32.5f / 64f)
        )
        assertEquals(exactRightSample, seamRight, 1e-5f)
    }

    @Test
    fun compositingBrushAndRefineWithSubjectMask_andDirtyTracking() {
        val pixels = buildSyntheticSubjectImage(96, 96)
        val seg = SubjectSegmentationEngine.segmentRgbPixels(pixels, 96, 96)

        val subjectComp = MaskComponent.SubjectSegmentation(
            id = "subj",
            target = SubjectMaskTarget.SUBJECT,
            maskWidth = seg.width,
            maskHeight = seg.height,
            alphaB64 = seg.alphaB64,
            confidence = seg.confidence
        )
        val eraserBrush = MaskComponent.BrushLayer(
            id = "brush_erase",
            combineMode = MaskCombineMode.SUBTRACT,
            strokes = listOf(
                MaskBrushStroke(
                    points = listOf(MaskBrushPoint(0.5f, 0.5f)),
                    size = 0.12f,
                    feather = 0.25f,
                    flow = 1f,
                    opacity = 1f
                )
            )
        )
        val stack = NodeMaskStack(
            components = listOf(subjectComp, eraserBrush),
            refinement = MaskRefinementParams(density = 0.80f)
        )

        // Center erased out by subtracted brush, but density 0.80 lifts minimum floor to 0.20
        val centerWeight = MaskEngine.evaluateStackAt(stack, 0.5f, 0.5f, imageAspect = 1f)
        assertEquals(0.20f, centerWeight, 0.03f)

        // Adjacent subject point outside eraser radius remains near 1.0
        val ringWeight = MaskEngine.evaluateStackAt(stack, 0.65f, 0.5f, imageAspect = 1f)
        assertTrue("Subject ring outside eraser should remain high ($ringWeight)", ringWeight > 0.70f)

        // Dirty tracking invalidates masked node + downstream on mask edit
        val baseGraph = EditGraph.defaultStudioGraph("content://sample/photo.jpg")
        val targetId = baseGraph.nodes.first().id
        val (maskedGraph, compId) = EditorMaskMutations.upsertSubjectSegmentationMask(
            graph = baseGraph,
            nodeId = targetId,
            target = SubjectMaskTarget.SUBJECT,
            result = seg,
            preferredComponentId = null
        )
        assertNotNull(compId)
        val tracker = EditGraphDirtyTracker<String>()
        tracker.evaluateDiff(baseGraph)
        val diff = tracker.evaluateDiff(maskedGraph)
        assertTrue(targetId in diff.dirtyNodeIds)
        assertEquals(0, diff.dirtyFromIndex)
    }

    @Test
    fun pxeRecipeCodec_roundTripsSubjectSegmentation_andHandlesCrossDeviceMissingAlpha() {
        val pixels = buildSyntheticSubjectImage(80, 80)
        val seg = SubjectSegmentationEngine.segmentRgbPixels(pixels, 80, 80)
        val baseGraph = EditGraph.defaultStudioGraph("content://sample/portrait.dng")
        val targetId = baseGraph.nodes.first().id

        val (maskedGraph, compId) = EditorMaskMutations.upsertSubjectSegmentationMask(
            graph = baseGraph,
            nodeId = targetId,
            target = SubjectMaskTarget.BACKGROUND,
            result = seg,
            preferredComponentId = null
        )
        assertNotNull(compId)

        val encoded = PxeRecipeCodec.encode(maskedGraph)
        val decodedRes = PxeRecipeCodec.decode(encoded)
        assertTrue(decodedRes is AppResult.Success)
        val decodedGraph = (decodedRes as AppResult.Success).data.graph
        val decodedSubj = decodedGraph.findNode(targetId)
            ?.effectiveMaskStack()
            ?.components
            ?.filterIsInstance<MaskComponent.SubjectSegmentation>()
            ?.firstOrNull()

        assertNotNull(decodedSubj)
        assertEquals(SubjectMaskTarget.BACKGROUND, decodedSubj?.target)
        assertEquals(seg.width, decodedSubj?.maskWidth)
        assertEquals(seg.height, decodedSubj?.maskHeight)
        assertEquals(seg.alphaB64, decodedSubj?.alphaB64)
        assertFalse(decodedSubj!!.needsGeneration)

        // Fingerprint remains deterministic and changes if target switches
        val flipped = EditorMaskMutations.setSubjectMaskTarget(decodedGraph, targetId, decodedSubj.id, SubjectMaskTarget.SUBJECT)
        assertNotEquals(
            MaskEngine.computeMaskStackFingerprint(decodedGraph.findNode(targetId)!!.effectiveMaskStack()!!),
            MaskEngine.computeMaskStackFingerprint(flipped.findNode(targetId)!!.effectiveMaskStack()!!)
        )

        // Cross-device recipe without embedded alphaB64 decodes cleanly and marks needsGeneration = true
        val strippedGraph = decodedGraph.setNodeMaskStack(
            targetId,
            decodedGraph.findNode(targetId)!!.effectiveMaskStack()!!.copy(
                components = listOf(decodedSubj.copy(alphaB64 = ""))
            )
        )
        val strippedJson = PxeRecipeCodec.encode(strippedGraph)
        val strippedDecoded = (PxeRecipeCodec.decode(strippedJson) as AppResult.Success).data.graph
            .findNode(targetId)!!.effectiveMaskStack()!!
            .components.first() as MaskComponent.SubjectSegmentation
        assertTrue(strippedDecoded.needsGeneration)
        assertEquals(SubjectMaskTarget.BACKGROUND, strippedDecoded.target)
    }
}
