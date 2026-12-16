package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeKind
import com.example.core.graph.MaskReference
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.StudioMaskPreset
import com.example.ui.editor.EditorMaskMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for Step P4S1 selective masking engine:
 * - Radial gradient falloff, aspect-ratio isotropy, rotation, invert, and NaN/Inf clamping.
 * - Linear gradient falloff, feather width, invert, and degenerate endpoint sanitization.
 * - Freehand brush & eraser point simplification, rasterization, and tile-window parity.
 * - Multi-component boolean compositing (Add / Subtract / Intersect), bypass, global invert/opacity.
 * - Dirty-node invalidation, GPU bridge compilation, undo/redo history, and backward-compatible .pxe round-trip.
 */
class MaskEngineTest {

    @Test
    fun radialGradientFalloff_monotonicIsotropicRotatedAndInverted() {
        val radial = MaskComponent.RadialGradient(
            id = "rad_1",
            centerX = 0.5f,
            centerY = 0.5f,
            radiusX = 0.40f,
            radiusY = 0.20f,
            rotationDeg = 0f,
            feather = 0.5f,
            inverted = false
        )

        // Center is 1.0, outer edge is 0.0, monotonic along +X axis
        val centerW = MaskEngine.evaluateRadialWeight(radial, 0.5f, 0.5f, imageAspect = 1f)
        val innerW = MaskEngine.evaluateRadialWeight(radial, 0.65f, 0.5f, imageAspect = 1f)
        val midW = MaskEngine.evaluateRadialWeight(radial, 0.80f, 0.5f, imageAspect = 1f)
        val outsideW = MaskEngine.evaluateRadialWeight(radial, 0.95f, 0.5f, imageAspect = 1f)
        assertEquals(1f, centerW, 1e-4f)
        assertEquals(1f, innerW, 1e-4f) // within inner plateau (0.4 * 0.5 = 0.2 -> u <= 0.70)
        assertTrue("Expected smooth falloff between plateau and edge, got $midW", midW in 0.4f..0.6f)
        assertEquals(0f, outsideW, 1e-4f)

        // 90 degree rotation swaps horizontal and vertical radii
        val rotated90 = radial.copy(rotationDeg = 90f)
        val rotX = MaskEngine.evaluateRadialWeight(rotated90, 0.5f + 0.30f, 0.5f, imageAspect = 1f)
        val rotY = MaskEngine.evaluateRadialWeight(rotated90, 0.5f, 0.5f + 0.30f, imageAspect = 1f)
        assertEquals(0f, rotX, 1e-4f) // radius along X is now 0.20 < 0.30
        assertEquals(midW, rotY, 1e-3f) // radius along Y is now 0.40

        // Non-square aspect ratio (2:1 landscape) keeps circles isotropic in image metric space
        val circle = radial.copy(radiusX = 0.30f, radiusY = 0.30f)
        val landscapeX = MaskEngine.evaluateRadialWeight(circle, 0.5f + 0.15f, 0.5f, imageAspect = 2f)
        val landscapeY = MaskEngine.evaluateRadialWeight(circle, 0.5f, 0.5f + 0.30f, imageAspect = 2f)
        assertEquals(landscapeX, landscapeY, 1e-4f)

        // Invert flips weight exactly (1 - w)
        val inv = radial.copy(inverted = true)
        assertEquals(1f - midW, MaskEngine.evaluateRadialWeight(inv, 0.80f, 0.5f, imageAspect = 1f), 1e-4f)

        // NaN / Inf / out-of-range inputs sanitize safely without NaN output
        val hostile = MaskComponent.RadialGradient(
            centerX = Float.NaN,
            centerY = Float.POSITIVE_INFINITY,
            radiusX = -5f,
            radiusY = Float.NaN,
            rotationDeg = 720f,
            feather = Float.NEGATIVE_INFINITY,
            opacity = 9f
        ).sanitized()
        assertTrue(hostile.centerX in 0f..1f)
        assertTrue(hostile.centerY in 0f..1f)
        assertTrue(hostile.radiusX >= MaskComponent.MIN_RADIAL_RADIUS)
        assertTrue(hostile.feather in MaskComponent.MIN_FEATHER..1f)
        val safeW = MaskEngine.evaluateRadialWeight(hostile, 0.5f, 0.5f, imageAspect = 1.5f)
        assertTrue(safeW.isFinite() && safeW in 0f..1f)
    }

    @Test
    fun linearGradientFalloff_endpointsFeatherInvertAndDegenerateSanitization() {
        val linear = MaskComponent.LinearGradient(
            id = "lin_1",
            startX = 0.5f,
            startY = 0.2f,
            endX = 0.5f,
            endY = 0.8f,
            feather = 0.8f,
            inverted = false
        )

        val topW = MaskEngine.evaluateLinearWeight(linear, 0.5f, 0.1f, imageAspect = 1.5f)
        val midW = MaskEngine.evaluateLinearWeight(linear, 0.5f, 0.5f, imageAspect = 1.5f)
        val botW = MaskEngine.evaluateLinearWeight(linear, 0.5f, 0.9f, imageAspect = 1.5f)
        assertEquals(1f, topW, 1e-4f)
        assertEquals(0.5f, midW, 1e-4f)
        assertEquals(0f, botW, 1e-4f)

        // Tight feather narrows transition band cleanly
        val sharp = linear.copy(feather = 0.10f)
        assertEquals(1f, MaskEngine.evaluateLinearWeight(sharp, 0.5f, 0.35f, imageAspect = 1f), 1e-4f)
        assertEquals(0f, MaskEngine.evaluateLinearWeight(sharp, 0.5f, 0.65f, imageAspect = 1f), 1e-4f)

        // Invert flips weights cleanly
        val inv = linear.copy(inverted = true)
        assertEquals(0f, MaskEngine.evaluateLinearWeight(inv, 0.5f, 0.1f, imageAspect = 1f), 1e-4f)
        assertEquals(1f, MaskEngine.evaluateLinearWeight(inv, 0.5f, 0.9f, imageAspect = 1f), 1e-4f)

        // Coincident start/end endpoints sanitize to a valid non-zero span
        val collapsed = MaskComponent.LinearGradient(
            startX = 0.5f,
            startY = 0.5f,
            endX = 0.5f,
            endY = 0.5f
        ).sanitized()
        val span = kotlin.math.hypot(collapsed.endX - collapsed.startX, collapsed.endY - collapsed.startY)
        assertTrue("Expected sanitized span >= MIN_LINEAR_SPAN, got $span", span >= MaskComponent.MIN_LINEAR_SPAN - 1e-4f)
    }

    @Test
    fun brushAndEraserRasterization_simplificationEraserAndTileWindowParity() {
        // Point simplification preserves endpoints and drops dense duplicates
        val dense = (0..60).map { i -> MaskBrushPoint(0.2f + i * 0.001f, 0.4f) }
        val simplified = MaskEngine.simplifyStrokePoints(dense, minSpacingUv = 0.01f)
        assertTrue("Expected simplified polyline < dense, got ${simplified.size}", simplified.size < 12)
        assertEquals(dense.first().x, simplified.first().x, 1e-5f)
        assertEquals(dense.last().x, simplified.last().x, 1e-5f)

        val paintStroke = MaskBrushStroke(
            id = "s_paint",
            points = listOf(MaskBrushPoint(0.30f, 0.30f), MaskBrushPoint(0.70f, 0.70f)),
            size = 0.12f,
            feather = 0.5f,
            flow = 0.9f,
            opacity = 1f,
            isEraser = false
        )
        val eraseStroke = MaskBrushStroke(
            id = "s_erase",
            points = listOf(MaskBrushPoint(0.50f, 0.50f)),
            size = 0.08f,
            feather = 0.3f,
            flow = 1f,
            opacity = 1f,
            isEraser = true
        )

        val strokes = listOf(paintStroke, eraseStroke)
        val fullW = 128
        val fullH = 96
        val aspect = fullW.toFloat() / fullH.toFloat()

        // Full-frame rasterization
        val fullRaster = MaskEngine.rasterizeBrushLayer(
            strokes = strokes,
            width = fullW,
            height = fullH,
            fullImageAspect = aspect
        )

        // Point along painted diagonal should be strongly masked; erased center should drop near 0
        val paintedIdx = (0.30f * fullH).toInt() * fullW + (0.30f * fullW).toInt()
        val erasedIdx = (0.50f * fullH).toInt() * fullW + (0.50f * fullW).toInt()
        val emptyIdx = (0.10f * fullH).toInt() * fullW + (0.90f * fullW).toInt()
        assertTrue("Expected painted point > 0.75, got ${fullRaster[paintedIdx]}", fullRaster[paintedIdx] > 0.75f)
        assertTrue("Expected erased center < 0.05, got ${fullRaster[erasedIdx]}", fullRaster[erasedIdx] < 0.05f)
        assertEquals(0f, fullRaster[emptyIdx], 1e-4f)

        // Tile-window parity: rasterizing the bottom-right 2x2 tile quadrant (64x48) must match
        // full-frame rasterized pixels identically at every pixel coordinate (zero tile seams!)
        val tileW = fullW / 2
        val tileH = fullH / 2
        val tileRaster = MaskEngine.rasterizeBrushLayer(
            strokes = strokes,
            width = tileW,
            height = tileH,
            fullImageAspect = aspect,
            uvLeft = 0.5f,
            uvTop = 0.5f,
            uvWidth = 0.5f,
            uvHeight = 0.5f
        )
        for (ty in 0 until tileH) {
            for (tx in 0 until tileW) {
                val fullVal = fullRaster[(ty + tileH) * fullW + (tx + tileW)]
                val tileVal = tileRaster[ty * tileW + tx]
                assertEquals("Tile seam mismatch at ($tx, $ty)", fullVal, tileVal, 1e-5f)
            }
        }
    }

    @Test
    fun multiComponentBooleanCompositing_addSubtractIntersectBypassAndGlobalControls() {
        val leftRadial = MaskComponent.RadialGradient(
            id = "c1",
            centerX = 0.35f,
            centerY = 0.5f,
            radiusX = 0.25f,
            radiusY = 0.25f,
            feather = 0.2f,
            combineMode = MaskCombineMode.ADD
        )
        val rightRadialAdd = MaskComponent.RadialGradient(
            id = "c2",
            centerX = 0.65f,
            centerY = 0.5f,
            radiusX = 0.25f,
            radiusY = 0.25f,
            feather = 0.2f,
            combineMode = MaskCombineMode.ADD
        )

        val addStack = NodeMaskStack(components = listOf(leftRadial, rightRadialAdd))
        assertEquals(1f, MaskEngine.evaluateStackAt(addStack, 0.35f, 0.5f, 1f), 1e-3f)
        assertEquals(1f, MaskEngine.evaluateStackAt(addStack, 0.65f, 0.5f, 1f), 1e-3f)
        assertEquals(0f, MaskEngine.evaluateStackAt(addStack, 0.05f, 0.05f, 1f), 1e-3f)

        // Subtract punches a hole cleanly inside leftRadial
        val holeSub = MaskComponent.RadialGradient(
            id = "c_sub",
            centerX = 0.35f,
            centerY = 0.5f,
            radiusX = 0.10f,
            radiusY = 0.10f,
            feather = 0.1f,
            combineMode = MaskCombineMode.SUBTRACT
        )
        val subStack = NodeMaskStack(components = listOf(leftRadial, holeSub))
        assertEquals(0f, MaskEngine.evaluateStackAt(subStack, 0.35f, 0.5f, 1f), 1e-3f)
        assertTrue(MaskEngine.evaluateStackAt(subStack, 0.50f, 0.5f, 1f) > 0.8f)

        // Intersect keeps only overlapping region of two discs
        val overlapInt = MaskComponent.RadialGradient(
            id = "c_int",
            centerX = 0.50f,
            centerY = 0.5f,
            radiusX = 0.25f,
            radiusY = 0.25f,
            feather = 0.2f,
            combineMode = MaskCombineMode.INTERSECT
        )
        val intStack = NodeMaskStack(components = listOf(leftRadial, overlapInt))
        assertTrue(MaskEngine.evaluateStackAt(intStack, 0.45f, 0.5f, 1f) > 0.8f)
        assertEquals(0f, MaskEngine.evaluateStackAt(intStack, 0.15f, 0.5f, 1f), 1e-3f)

        // Disabling subtract component restores center coverage
        val bypassed = subStack.updateComponent("c_sub") { it.withEnabled(false) }
        assertEquals(1f, MaskEngine.evaluateStackAt(bypassed, 0.35f, 0.5f, 1f), 1e-3f)

        // Global invert & global opacity
        val globalScaled = NodeMaskStack(components = listOf(leftRadial), inverted = true, opacity = 0.5f)
        assertEquals(0f, MaskEngine.evaluateStackAt(globalScaled, 0.35f, 0.5f, 1f), 1e-3f)
        assertEquals(0.5f, MaskEngine.evaluateStackAt(globalScaled, 0.90f, 0.90f, 1f), 1e-3f)
    }

    @Test
    fun dirtyNodeInvalidation_gpuBridgeAndUndoRedoHistory() {
        val baseGraph = EditGraph.defaultStudioGraph("content://media/sample.jpg")
        val tracker = EditGraphDirtyTracker<String>()
        val initialDiff = tracker.evaluateDiff(baseGraph)
        assertFalse(initialDiff.isFullCacheHit)

        val targetIndex = 2
        val rawNode = baseGraph.nodes[targetIndex]
        val activeBaseGraph = baseGraph.updateNode(rawNode.id) { node ->
            val firstKey = node.parameters.keys.firstOrNull()
            if (firstKey != null) {
                node.copy(parameters = node.parameters + (firstKey to NodeParamValue.FloatValue(0.45f)))
            } else {
                node
            }
        }
        tracker.evaluateDiff(activeBaseGraph)
        val targetNode = activeBaseGraph.nodes[targetIndex]

        // Adding a mask component to node #2 keeps upstream nodes 0..1 clean and marks only 2+ dirty
        val (maskedGraph, compIdNullable) = EditorMaskMutations.addMaskComponent(
            graph = activeBaseGraph,
            nodeId = targetNode.id,
            toolMode = MaskToolMode.RADIAL
        )
        assertNotNull(compIdNullable)
        val compId = compIdNullable!!
        val maskDiff = tracker.evaluateDiff(maskedGraph)
        assertEquals(targetIndex, maskDiff.dirtyFromIndex)
        assertEquals(targetIndex, maskDiff.reusedUpstreamCount)
        assertEquals(activeBaseGraph.nodes.size - targetIndex, maskDiff.dirtyCount)

        // GPU bridge exposes maskStack payload and distinct fingerprint
        val gpuTracker = EditGraphDirtyTracker<Unit>()
        val compiledBase = EditGraphGpuBridge.compile(
            graph = activeBaseGraph,
            showBeforeOriginal = false,
            dirtyTracker = gpuTracker
        )
        val compiledMasked = EditGraphGpuBridge.compile(
            graph = maskedGraph,
            showBeforeOriginal = false,
            dirtyTracker = gpuTracker
        )
        val gpuBaseNode = compiledBase.activeNodes.first { it.nodeId == targetNode.id }
        val gpuMaskedNode = compiledMasked.activeNodes.first { it.nodeId == targetNode.id }
        assertFalse(gpuBaseNode.mask.hasMaskStack)
        assertTrue(gpuMaskedNode.mask.hasMaskStack)
        assertNotEquals(
            gpuBaseNode.mask.maskStackFingerprint,
            gpuMaskedNode.mask.maskStackFingerprint
        )

        // Mutating the radial center updates fingerprint and works cleanly with undo/redo history
        val history = EditGraphHistoryManager(activeBaseGraph)
        history.commit(maskedGraph, actionLabel = "Add Radial Mask")
        val movedGraph = EditorMaskMutations.updateRadialComponent(maskedGraph, targetNode.id, compId) {
            it.copy(centerX = 0.72f, centerY = 0.33f)
        }
        history.commit(movedGraph, actionLabel = "Move Radial Mask")
        assertTrue(history.state().canUndo)

        history.undo()
        val afterUndoCenter = (history.state().currentGraph.findNode(targetNode.id)
            ?.maskStack?.findComponent(compId) as? MaskComponent.RadialGradient)?.centerX
        assertEquals(0.5f, afterUndoCenter ?: -1f, 1e-4f)

        history.redo()
        val afterRedoCenter = (history.state().currentGraph.findNode(targetNode.id)
            ?.maskStack?.findComponent(compId) as? MaskComponent.RadialGradient)?.centerX
        assertEquals(0.72f, afterRedoCenter ?: -1f, 1e-4f)
    }

    @Test
    fun pxeRecipeRoundTrip_preservesMultiComponentMaskStackAndLegacyCompatibility() {
        val base = EditGraph.defaultStudioGraph("content://media/mask_test.dng")
        val exposureNode = base.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        val richStack = NodeMaskStack(
            components = listOf(
                MaskComponent.RadialGradient(
                    id = "rad_a",
                    label = "Portrait Radial",
                    combineMode = MaskCombineMode.ADD,
                    centerX = 0.42f,
                    centerY = 0.38f,
                    radiusX = 0.28f,
                    radiusY = 0.36f,
                    rotationDeg = -18.5f,
                    feather = 0.62f,
                    opacity = 0.9f
                ),
                MaskComponent.LinearGradient(
                    id = "lin_b",
                    label = "Sky Linear",
                    combineMode = MaskCombineMode.SUBTRACT,
                    inverted = true,
                    startX = 0.5f,
                    startY = 0.1f,
                    endX = 0.5f,
                    endY = 0.55f,
                    feather = 0.75f
                ),
                MaskComponent.BrushLayer(
                    id = "brush_c",
                    label = "Detail Brush",
                    combineMode = MaskCombineMode.ADD,
                    strokes = listOf(
                        MaskBrushStroke(
                            id = "st_1",
                            points = listOf(MaskBrushPoint(0.2f, 0.2f), MaskBrushPoint(0.4f, 0.3f)),
                            size = 0.06f,
                            feather = 0.5f,
                            flow = 0.8f,
                            opacity = 0.95f,
                            isEraser = false
                        ),
                        MaskBrushStroke(
                            id = "st_2",
                            points = listOf(MaskBrushPoint(0.3f, 0.25f)),
                            size = 0.04f,
                            feather = 0.4f,
                            flow = 1f,
                            opacity = 1f,
                            isEraser = true
                        )
                    )
                ),
                MaskComponent.LuminanceRange(
                    id = "luma_d",
                    label = "Highlights Mask",
                    combineMode = MaskCombineMode.INTERSECT,
                    targetHighlights = true,
                    feather = 0.45f
                )
            ),
            inverted = true,
            opacity = 0.85f
        )

        val graphWithMasks = base.setNodeMaskStack(exposureNode.id, richStack)
        val encoded = PxeRecipeCodec.encode(graphWithMasks, pretty = true)
        val decodedRes = PxeRecipeCodec.decode(encoded)
        assertTrue("Expected Success decoding .pxe with maskStack, got $decodedRes", decodedRes is AppResult.Success)
        val decodedGraph = (decodedRes as AppResult.Success).data.graph
        val decodedStack = decodedGraph.findNode(exposureNode.id)?.maskStack
        assertNotNull(decodedStack)
        assertEquals(4, decodedStack!!.components.size)
        assertTrue(decodedStack.inverted)
        assertEquals(0.85f, decodedStack.opacity, 1e-4f)

        val decRad = decodedStack.components[0] as MaskComponent.RadialGradient
        assertEquals(-18.5f, decRad.rotationDeg, 1e-3f)
        assertEquals(0.42f, decRad.centerX, 1e-4f)

        val decLin = decodedStack.components[1] as MaskComponent.LinearGradient
        assertEquals(MaskCombineMode.SUBTRACT, decLin.combineMode)
        assertTrue(decLin.inverted)

        val decBrush = decodedStack.components[2] as MaskComponent.BrushLayer
        assertEquals(2, decBrush.strokes.size)
        assertFalse(decBrush.strokes[0].isEraser)
        assertTrue(decBrush.strokes[1].isEraser)
        assertEquals(2, decBrush.strokes[0].points.size)

        val decLuma = decodedStack.components[3] as MaskComponent.LuminanceRange
        assertEquals(MaskCombineMode.INTERSECT, decLuma.combineMode)
        assertTrue(decLuma.targetHighlights)

        // Legacy maskRef without maskStack still upgrades seamlessly via effectiveMaskStack()
        val legacyNode = exposureNode.copy(
            maskRef = MaskReference(maskId = StudioMaskPreset.RADIAL_CENTER.maskId, inverted = true, featherPx = 0.4f),
            maskStack = null
        )
        val upgraded = legacyNode.effectiveMaskStack()
        assertNotNull(upgraded)
        assertEquals(1, upgraded!!.components.size)
        assertTrue(upgraded.components.first() is MaskComponent.RadialGradient)
        assertTrue(upgraded.components.first().inverted)

        // Malformed maskStack payload must fail gracefully with AppResult.Error
        val corruptJson = encoded.replace(
            Regex("\"components\"\\s*:\\s*\\["),
            "\"components\": \"not_an_array\", \"x\": ["
        )
        assertNotEquals(encoded, corruptJson)
        val corruptRes = PxeRecipeCodec.decode(corruptJson)
        assertTrue("Expected malformed maskStack to return AppResult.Error", corruptRes is AppResult.Error)
    }
}
