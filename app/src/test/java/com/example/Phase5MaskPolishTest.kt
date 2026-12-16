package com.example

import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskRefinementEngine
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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for Step P5S3 (Phase 5 Stabilization):
 * - Chromatic + luminance joint edge-stopping in MaskRefinementEngine.evaluateRefinementColorAt.
 * - Zero NaN/Inf/HDR blowup across refinement & segmentation grids.
 * - Multi-mask boolean combinations (Subject, Background, Sky, Radial, Linear, Brush, Invert).
 * - Preserving distinct smart mask families (Subject & Sky) on the same EditNode + .pxe round-trip.
 * - MonotonicGeneration single-flight cancellation & dirty-node invalidation.
 */
class Phase5MaskPolishTest {

    @Test
    fun colorGuidedRefinement_blocksBleedAcrossIsoluminantChromaticEdgesAndSanitizesHdrNan() {
        // Warm terracotta center (luma ~ 0.30): R=0.72, G=0.18, B=0.08
        val warmCenterRgb = floatArrayOf(0.72f, 0.18f, 0.08f)
        // Matched-luma cool teal vs warm terracotta neighbors:
        // 4 same warm neighbors have mask 0.06; 4 cool cyan neighbors (R=0.06, G=0.38, B=0.42, ~same perceptual luma) have mask 0.94
        val splitNeighborMasks = floatArrayOf(0.06f, 0.06f, 0.06f, 0.06f, 0.94f, 0.94f, 0.94f, 0.94f)
        val splitNeighborRgb = floatArrayOf(
            0.70f, 0.18f, 0.09f,
            0.73f, 0.17f, 0.08f,
            0.71f, 0.19f, 0.08f,
            0.72f, 0.18f, 0.07f,
            0.06f, 0.38f, 0.42f,
            0.05f, 0.39f, 0.43f,
            0.06f, 0.37f, 0.44f,
            0.07f, 0.38f, 0.41f
        )

        val params = MaskRefinementParams(edgeSnap = 0.92f, featherRadius = 0.45f, shiftEdge = 0.75f)
        val colorGuidedSnap = MaskRefinementEngine.evaluateRefinementColorAt(
            centerMask = 0.08f,
            centerLinearRgb = warmCenterRgb,
            neighborMasks = splitNeighborMasks,
            neighborLinearRgbFlat = splitNeighborRgb,
            params = params
        )
        // Compute perceptual lumas (~equal ~0.55) to verify luma-only refinement would bleed across isoluminant hue split
        val centerLuma = 0.564f
        val neighborLumas = floatArrayOf(0.56f, 0.56f, 0.56f, 0.56f, 0.543f, 0.543f, 0.543f, 0.543f)
        val lumaOnlySnap = MaskRefinementEngine.evaluateRefinementAt(
            centerMask = 0.08f,
            centerPerceptualLuma = centerLuma,
            neighborMasks = splitNeighborMasks,
            neighborPerceptualLumas = neighborLumas,
            params = params
        )

        assertTrue(
            "Chromatic+luma edge-snap ($colorGuidedSnap) must block isoluminant hue bleed that luma-only misses ($lumaOnlySnap)",
            colorGuidedSnap < 0.10f && lumaOnlySnap > 0.50f
        )

        // Adversarial NaN / Infinity / Negative / HDR inputs must never produce non-finite outputs
        val hostileMasks = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.9f)
        val hostileRgb = floatArrayOf(
            Float.NaN, 12.5f, Float.NEGATIVE_INFINITY,
            18.0f, Float.POSITIVE_INFINITY, -0.4f,
            0.5f, 0.5f, 0.5f,
            24.0f, 16.0f, 9.0f
        )
        val sanitized = MaskRefinementEngine.evaluateRefinementColorAt(
            centerMask = Float.NaN,
            centerLinearRgb = floatArrayOf(Float.POSITIVE_INFINITY, -2.0f, 25.0f),
            neighborMasks = hostileMasks,
            neighborLinearRgbFlat = hostileRgb,
            params = MaskRefinementParams(edgeSnap = 0.8f, featherRadius = 0.5f, shiftEdge = 0.5f)
        )
        assertTrue("Expected finite clamped output under NaN/HDR stress, got $sanitized", sanitized.isFinite() && sanitized in 0f..1f)
    }

    @Test
    fun segmentationGridAndSmoothing_sanitizeInjectedNonFiniteEntries() {
        val w = 8
        val h = 8
        val noisySrc = FloatArray(w * h) { 0.5f }
        noisySrc[0] = Float.NaN
        noisySrc[9] = Float.POSITIVE_INFINITY
        noisySrc[18] = Float.NEGATIVE_INFINITY
        val okL = FloatArray(w * h) { 0.5f }.also { it[9] = Float.NaN }
        val okA = FloatArray(w * h) { 0f }.also { it[0] = Float.POSITIVE_INFINITY }
        val okB = FloatArray(w * h) { 0f }.also { it[18] = Float.NEGATIVE_INFINITY }

        val smoothed = SubjectSegmentationEngine.jointBilateralSmooth(noisySrc, okL, okA, okB, w, h)
        assertTrue(smoothed.all { it.isFinite() && it in 0f..1f })

        val corruptedGrid = floatArrayOf(Float.NaN, 1.4f, Float.NEGATIVE_INFINITY, 0.6f)
        val sampled = SubjectSegmentationEngine.sampleAtUv(corruptedGrid, 2, 2, 0.5f, 0.5f)
        assertTrue(sampled.isFinite() && sampled in 0f..1f)
    }

    @Test
    fun multiSmartMaskBooleanAndPxeRoundTrip_preservesSubjectAndSkyCoexistence() {
        val base = EditGraph.defaultStudioGraph("content://photo/p5s3")
        val toneNodeId = base.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }.id
        val downstreamId = base.nodes.last().id

        val subj = SubjectSegmentationEngine.buildFallbackResult(32, 32)
        val sky = SkyZoneSegmentationEngine.buildSkyFallbackResult(32, 32)

        val subjectLayer = MaskComponent.SubjectSegmentation(
            id = "m_subj",
            label = "Subject",
            combineMode = MaskCombineMode.ADD,
            target = SubjectMaskTarget.SUBJECT,
            maskWidth = subj.width,
            maskHeight = subj.height,
            alphaB64 = subj.alphaB64,
            confidence = subj.confidence,
            isFallback = subj.isFallback
        )
        val skyLayer = MaskComponent.SubjectSegmentation(
            id = "m_sky",
            label = "Sky",
            combineMode = MaskCombineMode.ADD,
            target = SubjectMaskTarget.SKY,
            maskWidth = sky.width,
            maskHeight = sky.height,
            alphaB64 = sky.alphaB64,
            confidence = sky.confidence,
            isFallback = sky.isFallback
        )
        val radialIntersect = MaskComponent.RadialGradient(
            id = "m_rad",
            label = "Center Focus",
            combineMode = MaskCombineMode.INTERSECT,
            centerX = 0.5f,
            centerY = 0.5f,
            radiusX = 0.35f,
            radiusY = 0.35f
        )
        val brushSubtract = MaskComponent.BrushLayer(
            id = "m_brush",
            label = "Erase Edge",
            combineMode = MaskCombineMode.SUBTRACT,
            strokes = listOf(
                MaskBrushStroke(
                    size = 0.08f,
                    feather = 0.5f,
                    points = listOf(MaskBrushPoint(0.5f, 0.5f))
                )
            )
        )

        val compositeStack = NodeMaskStack(
            components = listOf(subjectLayer, skyLayer, radialIntersect, brushSubtract),
            inverted = false,
            refinement = MaskRefinementParams(edgeSnap = 0.72f, featherRadius = 0.25f, shiftEdge = -0.15f, density = 0.85f)
        )
        val maskedGraph = base.setNodeMaskStack(toneNodeId, compositeStack)

        // Switching Subject -> Background retargets Subject layer cleanly without clobbering Sky
        val bgRetargeted = EditorMaskMutations.setSubjectMaskTarget(
            maskedGraph,
            toneNodeId,
            componentId = "m_subj",
            target = SubjectMaskTarget.BACKGROUND
        )
        val bgStack = bgRetargeted.findNode(toneNodeId)!!.effectiveMaskStack()!!
        assertEquals(4, bgStack.components.size)
        val restoredSubj = bgStack.findComponent("m_subj") as MaskComponent.SubjectSegmentation
        val restoredSky = bgStack.findComponent("m_sky") as MaskComponent.SubjectSegmentation
        assertEquals(SubjectMaskTarget.BACKGROUND, restoredSubj.target)
        assertEquals(SubjectMaskTarget.SKY, restoredSky.target)

        // Mask weight changes accurately when inverted or refined with density < 1
        val normalWeight = MaskEngine.evaluateStackAt(compositeStack, 0.5f, 0.5f, imageAspect = 1.5f)
        val invertedStack = compositeStack.copy(inverted = true)
        val invertedWeight = MaskEngine.evaluateStackAt(invertedStack, 0.5f, 0.5f, imageAspect = 1.5f)
        assertTrue(normalWeight.isFinite() && normalWeight in 0f..1f)
        assertTrue(invertedWeight.isFinite() && invertedWeight in 0f..1f)
        assertNotEquals(normalWeight, invertedWeight, 1e-3f)

        // Full .pxe recipe round-trip preserves all 4 components & refinement params
        val encoded = PxeRecipeCodec.encode(bgRetargeted, snapshots = emptyList(), pretty = false)
        val decoded = PxeRecipeCodec.decode(encoded)
        assertTrue(decoded is AppResult.Success)
        val roundTripped = (decoded as AppResult.Success).data.graph.findNode(toneNodeId)!!.effectiveMaskStack()!!
        assertEquals(4, roundTripped.components.size)
        assertEquals(0.72f, roundTripped.refinement.edgeSnap, 1e-4f)
        assertEquals(0.85f, roundTripped.refinement.density, 1e-4f)

        // Partial dirty invalidation: mutating downstream node's mask keeps upstream toneNodeId clean
        val tracker = EditGraphDirtyTracker<Unit>()
        tracker.evaluateDiff(bgRetargeted)
        val downstreamEdited = EditorMaskMutations.addMaskComponent(bgRetargeted, downstreamId, MaskToolMode.SKY).first
        val dirtyPlan = tracker.evaluateDiff(downstreamEdited)
        assertTrue(dirtyPlan.cleanNodeIds.contains(toneNodeId))
        assertFalse(dirtyPlan.dirtyNodeIds.contains(toneNodeId))
        assertTrue(dirtyPlan.dirtyNodeIds.contains(downstreamId))
    }

    @Test
    fun monotonicGeneration_blocksStaleAsyncCommits() {
        val gen = MonotonicGeneration()
        val staleToken = gen.advance()
        val activeToken = gen.advance()

        assertFalse(gen.isCurrent(staleToken))
        assertTrue(gen.isCurrent(activeToken))

        // Clearing invalidates all previously issued tokens
        gen.advance()
        assertFalse(gen.isCurrent(activeToken))
    }
}
