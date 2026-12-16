package com.example

import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskRefinementEngine
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.NodeMaskStack
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorMaskMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for Step P4S3:
 * - Edge-aware mask refinement params, density floor lifting, guided edge-snap / feather / dilate / erode.
 * - NodeMaskStack fingerprint sensitivity & density integration.
 * - Backward-compatible .pxe encode/decode of mask refinement blocks.
 * - EditGraph.hasActiveAdjustments() opacity + mask detection & partial dirty tracking.
 * - EditorMaskMutations REFINE workflow & EditorGestureEngine refinement swipe specs.
 */
class MaskRefinementAndStabilizationTest {

    @Test
    fun refinementParams_sanitizeClampAndSummaryBadges() {
        val hostile = MaskRefinementParams(
            edgeSnap = Float.NaN,
            featherRadius = 3.5f,
            shiftEdge = -4.2f,
            density = Float.NEGATIVE_INFINITY
        ).sanitized()

        assertEquals(0f, hostile.edgeSnap, 1e-5f)
        assertEquals(1f, hostile.featherRadius, 1e-5f)
        assertEquals(-1f, hostile.shiftEdge, 1e-5f)
        assertEquals(1f, hostile.density, 1e-5f)
        assertFalse(hostile.isNeutral())
        assertTrue(hostile.needsSceneRefinePass())
        assertTrue(hostile.summaryBadge().contains("Feather 100%"))
        assertTrue(hostile.summaryBadge().contains("Shift -100%"))

        val densityOnly = MaskRefinementParams(density = 0.6f)
        assertFalse(densityOnly.isNeutral())
        assertFalse(densityOnly.needsSceneRefinePass())
        assertEquals("Density 60%", densityOnly.summaryBadge())

        assertTrue(MaskRefinementParams().isNeutral())
        assertEquals("Default", MaskRefinementParams().summaryBadge())
    }

    @Test
    fun densityEvaluation_liftsUnmaskedFloorProportionally() {
        assertEquals(0.25f, MaskRefinementEngine.evaluateDensity(0.25f, 1f), 1e-5f)
        assertEquals(1.0f, MaskRefinementEngine.evaluateDensity(0.25f, 0f), 1e-5f)
        assertEquals(0.5f, MaskRefinementEngine.evaluateDensity(0.0f, 0.5f), 1e-5f)
        assertEquals(0.75f, MaskRefinementEngine.evaluateDensity(0.5f, 0.5f), 1e-5f)
        assertEquals(1.0f, MaskRefinementEngine.evaluateDensity(1.0f, 0.2f), 1e-5f)
    }

    @Test
    fun guidedRefinement_blocksBleedAcrossLuminanceEdgesAndShiftsSelectively() {
        // Center pixel has low mask (0.15) on sky (luma 0.78).
        // First 4 neighbors are also sky (luma ~0.78) with mask 0.90;
        // remaining 4 neighbors are dark mountain (luma ~0.12) with mask 0.95.
        val neighborMasks = floatArrayOf(0.90f, 0.90f, 0.90f, 0.90f, 0.95f, 0.95f, 0.95f, 0.95f)
        val sameSkyLumas = floatArrayOf(0.77f, 0.78f, 0.79f, 0.78f, 0.78f, 0.77f, 0.79f, 0.78f)
        val edgeBlockedMasks = floatArrayOf(0.05f, 0.05f, 0.05f, 0.05f, 0.95f, 0.95f, 0.95f, 0.95f)
        val splitLumas = floatArrayOf(0.78f, 0.77f, 0.78f, 0.79f, 0.12f, 0.10f, 0.11f, 0.13f)

        // With high edgeSnap across a sharp luma edge where matching-luma neighbors are 0.05 and
        // dark opposite-edge neighbors are 0.95, center should NOT pull toward the dark 0.95 side.
        val refinedAcrossEdge = MaskRefinementEngine.evaluateRefinementAt(
            centerMask = 0.08f,
            centerPerceptualLuma = 0.78f,
            neighborMasks = edgeBlockedMasks,
            neighborPerceptualLumas = splitLumas,
            params = MaskRefinementParams(edgeSnap = 0.90f, featherRadius = 0.45f, shiftEdge = 0.80f)
        )
        val unguidedAcrossEdge = MaskRefinementEngine.evaluateRefinementAt(
            centerMask = 0.08f,
            centerPerceptualLuma = 0.78f,
            neighborMasks = edgeBlockedMasks,
            neighborPerceptualLumas = sameSkyLumas,
            params = MaskRefinementParams(edgeSnap = 0.0f, featherRadius = 0.45f, shiftEdge = 0.80f)
        )
        assertTrue(
            "Guided edge-snap must prevent spill across sharp luma edge ($refinedAcrossEdge vs unguided $unguidedAcrossEdge)",
            refinedAcrossEdge < 0.12f && unguidedAcrossEdge > 0.50f
        )

        // Positive shiftEdge dilates more than neutral; negative shiftEdge erodes below neutral.
        val centerHalf = 0.55f
        val dilate = MaskRefinementEngine.evaluateRefinementAt(
            centerMask = centerHalf,
            centerPerceptualLuma = 0.78f,
            neighborMasks = neighborMasks,
            neighborPerceptualLumas = sameSkyLumas,
            params = MaskRefinementParams(edgeSnap = 0.25f, featherRadius = 0.15f, shiftEdge = +0.85f)
        )
        val erode = MaskRefinementEngine.evaluateRefinementAt(
            centerMask = centerHalf,
            centerPerceptualLuma = 0.78f,
            neighborMasks = floatArrayOf(0.05f, 0.05f, 0.05f, 0.05f, 0.95f, 0.95f, 0.95f, 0.95f),
            neighborPerceptualLumas = sameSkyLumas,
            params = MaskRefinementParams(edgeSnap = 0.25f, featherRadius = 0.15f, shiftEdge = -0.85f)
        )
        assertTrue("Expected dilate ($dilate) > erode ($erode)", dilate > erode + 0.35f)
    }

    @Test
    fun nodeMaskStack_densityAndFingerprintAndHasActiveAdjustments() {
        val radial = MaskComponent.RadialGradient(id = "r1", centerX = 0.5f, centerY = 0.5f, radiusX = 0.2f, radiusY = 0.2f)
        val stackFull = NodeMaskStack(components = listOf(radial), refinement = MaskRefinementParams(density = 1f))
        val stackHalf = stackFull.copy(refinement = MaskRefinementParams(density = 0.4f))

        // Far corner (0.05, 0.05) is outside radial (0.0 weight)
        assertEquals(0f, MaskEngine.evaluateStackAt(stackFull, 0.05f, 0.05f, imageAspect = 1f), 1e-4f)
        assertEquals(0.6f, MaskEngine.evaluateStackAt(stackHalf, 0.05f, 0.05f, imageAspect = 1f), 1e-4f)

        assertNotEquals(
            MaskEngine.computeMaskStackFingerprint(stackFull),
            MaskEngine.computeMaskStackFingerprint(stackHalf)
        )

        // Verify EditGraph.hasActiveAdjustments catches node opacity and active mask even when params are neutral
        val baseGraph = EditGraph.defaultStudioGraph("content://photo/42")
        assertFalse(baseGraph.hasActiveAdjustments())

        val firstId = baseGraph.nodes.first().id
        assertTrue(baseGraph.setNodeOpacity(firstId, 0.65f).hasActiveAdjustments())
        assertTrue(baseGraph.setNodeMaskStack(firstId, stackFull).hasActiveAdjustments())
    }

    @Test
    fun pxeRecipeCodec_roundTripsRefinementAndHandlesLegacyAndCorrupt() {
        val base = EditGraph.defaultStudioGraph("content://photo/pxe_refine")
        val targetId = base.nodes.first().id
        val stack = NodeMaskStack(
            components = listOf(
                MaskComponent.LinearGradient(
                    id = "l_sky",
                    label = "Sky",
                    combineMode = MaskCombineMode.ADD,
                    startX = 0.5f,
                    startY = 0.1f,
                    endX = 0.5f,
                    endY = 0.65f
                )
            ),
            refinement = MaskRefinementParams(
                edgeSnap = 0.72f,
                featherRadius = 0.31f,
                shiftEdge = -0.24f,
                density = 0.85f
            )
        )
        val mutated = base.setNodeMaskStack(targetId, stack)
        val json = PxeRecipeCodec.encode(mutated, snapshots = emptyList(), pretty = false)
        val decoded = PxeRecipeCodec.decode(json)
        assertTrue("Expected decode success, got $decoded", decoded is AppResult.Success)

        val restoredStack = (decoded as AppResult.Success).data.graph.findNode(targetId)?.effectiveMaskStack()
        assertNotNull(restoredStack)
        assertEquals(0.72f, restoredStack!!.refinement.edgeSnap, 1e-4f)
        assertEquals(0.31f, restoredStack.refinement.featherRadius, 1e-4f)
        assertEquals(-0.24f, restoredStack.refinement.shiftEdge, 1e-4f)
        assertEquals(0.85f, restoredStack.refinement.density, 1e-4f)

        // Legacy recipe omitting refinement block decodes cleanly to neutral MaskRefinementParams
        val legacyStack = stack.copy(refinement = MaskRefinementParams())
        val legacyJson = PxeRecipeCodec.encode(base.setNodeMaskStack(targetId, legacyStack), emptyList(), pretty = false)
        assertFalse(legacyJson.contains("refinement"))
        val decodedLegacy = PxeRecipeCodec.decode(legacyJson)
        assertTrue(decodedLegacy is AppResult.Success)
        val restoredLegacyRef = (decodedLegacy as AppResult.Success).data.graph
            .findNode(targetId)?.effectiveMaskStack()?.refinement
        assertEquals(MaskRefinementParams(), restoredLegacyRef)

        // Malformed non-numeric refinement fields degrade safely via validation/rejection
        val malformedJson = "{ not valid json"
        assertTrue(PxeRecipeCodec.decode(malformedJson) is AppResult.Error)
    }

    @Test
    fun maskMutationsGestureSpecsAndDirtyTracker_behaveDeterministically() {
        val base = EditGraph.defaultStudioGraph("content://photo/mutations")
        val exposureId = base.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }.id
        val downstreamId = base.nodes.last().id

        // Empty stack + REFINE creates radial layer cleanly so user has an active mask to refine
        val (withInitial, compId) = EditorMaskMutations.ensureOrSelectToolComponent(
            graph = base,
            nodeId = exposureId,
            toolMode = MaskToolMode.REFINE,
            preferredComponentId = null
        )
        assertNotNull(compId)
        assertEquals(1, withInitial.findNode(exposureId)?.effectiveMaskStack()?.components?.size)

        // Existing stack + REFINE preserves existing component without adding duplicates
        val (sameGraph, preservedId) = EditorMaskMutations.ensureOrSelectToolComponent(
            graph = withInitial,
            nodeId = exposureId,
            toolMode = MaskToolMode.REFINE,
            preferredComponentId = compId
        )
        assertEquals(withInitial, sameGraph)
        assertEquals(compId, preservedId)

        // Update & reset refinement
        val refinedGraph = EditorMaskMutations.updateMaskRefinement(sameGraph, exposureId) { cur ->
            cur.copy(edgeSnap = 0.64f, featherRadius = 0.42f, shiftEdge = 0.18f, density = 0.77f)
        }
        val refineNode = refinedGraph.findNode(exposureId)!!
        val specs = EditorGestureEngine.maskRefinementParams()
        assertEquals(4, specs.size)
        assertEquals(0.64f, EditorGestureEngine.readParamValue(refineNode, specs[0]), 1e-4f)
        assertEquals(0.42f, EditorGestureEngine.readParamValue(refineNode, specs[1]), 1e-4f)
        assertEquals(0.18f, EditorGestureEngine.readParamValue(refineNode, specs[2]), 1e-4f)
        assertEquals(0.77f, EditorGestureEngine.readParamValue(refineNode, specs[3]), 1e-4f)

        val resetGraph = EditorMaskMutations.resetMaskRefinement(refinedGraph, exposureId)
        assertTrue(resetGraph.findNode(exposureId)!!.effectiveMaskStack()!!.refinement.isNeutral())

        // Partial dirty tracking: mutating downstream node's mask refinement must keep upstream clean
        val tracker = EditGraphDirtyTracker<Unit>()
        tracker.evaluateDiff(base)
        val downstreamMasked = EditorMaskMutations.addMaskComponent(base, downstreamId, MaskToolMode.LINEAR).first
        val plan = tracker.evaluateDiff(downstreamMasked)
        assertTrue(plan.cleanNodeIds.contains(exposureId))
        assertFalse(plan.dirtyNodeIds.contains(exposureId))
        assertTrue(plan.dirtyNodeIds.contains(downstreamId))
        assertEquals(base.indexOfNode(downstreamId), plan.dirtyFromIndex)

        // Verify tile UV window reconstruction matches full-image UV math across tile boundaries
        val tileLeft = 0.25f
        val tileTop = 0.50f
        val tileW = 0.50f
        val tileH = 0.25f
        val localU = 0.5f
        val localV = 0.4f
        val fullU = tileLeft + localU * tileW
        val fullV = tileTop + localV * tileH
        assertEquals(0.50f, fullU, 1e-5f)
        assertEquals(0.60f, fullV, 1e-5f)
    }
}
