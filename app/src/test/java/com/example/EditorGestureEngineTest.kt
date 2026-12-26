package com.example

import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.imaging.MaskToolMode
import com.example.ui.editor.AdjustableParamSpec
import com.example.ui.editor.CanvasViewportState
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorInteractionMode
import com.example.ui.editor.GestureAxisLock
import com.example.ui.editor.ParamValueFormat
import com.example.ui.editor.ParameterGestureMode
import com.example.ui.editor.StudioToolId
import com.example.ui.editor.toParameterGestureMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorGestureEngineTest {

    @Test
    fun determineAxisLock_requiresSlopAndLocksDominantAxis() {
        assertEquals(
            GestureAxisLock.NONE,
            EditorGestureEngine.determineAxisLock(dx = 8f, dy = 12f, slopPx = 18f)
        )
        assertEquals(
            GestureAxisLock.VERTICAL_SELECT,
            EditorGestureEngine.determineAxisLock(dx = 6f, dy = 28f, slopPx = 18f)
        )
        assertEquals(
            GestureAxisLock.HORIZONTAL_ADJUST,
            EditorGestureEngine.determineAxisLock(dx = -34f, dy = 10f, slopPx = 18f)
        )
        assertEquals(28f, EditorGestureEngine.DEFAULT_AXIS_SLOP_DP, 0.001f)
        assertEquals(110f, EditorGestureEngine.DEFAULT_VERTICAL_STEP_DP, 0.001f)
        assertEquals(1.8f, EditorGestureEngine.HORIZONTAL_SWEEP_FACTOR, 0.001f)
        assertEquals(ParameterGestureMode.UNDECIDED, GestureAxisLock.NONE.toParameterGestureMode())
        assertEquals(ParameterGestureMode.PARAMETER_SELECTION, GestureAxisLock.VERTICAL_SELECT.toParameterGestureMode())
        assertEquals(ParameterGestureMode.VALUE_ADJUSTMENT, GestureAxisLock.HORIZONTAL_ADJUST.toParameterGestureMode())
    }

    @Test
    fun selectIndexFromTotalDelta_reversedDirectionTruncatesAndClampsWithoutWrap() {
        // Sub-step movements stay at startIndex without accumulation drift
        assertEquals(2, EditorGestureEngine.selectIndexFromTotalDelta(2, 8, 109f, 110f))
        assertEquals(2, EditorGestureEngine.selectIndexFromTotalDelta(2, 8, -109f, 110f))

        // Swipe UP (negative dy) moves DOWN the list (next item: +1, +2)
        assertEquals(3, EditorGestureEngine.selectIndexFromTotalDelta(2, 8, -110f, 110f))
        assertEquals(4, EditorGestureEngine.selectIndexFromTotalDelta(2, 8, -290f, 110f))

        // Swipe DOWN (positive dy) moves UP the list (previous item: -1, -2)
        assertEquals(1, EditorGestureEngine.selectIndexFromTotalDelta(2, 8, 110f, 110f))
        assertEquals(0, EditorGestureEngine.selectIndexFromTotalDelta(2, 8, 290f, 110f))

        // Stop at first and last item, no wrap
        assertEquals(7, EditorGestureEngine.selectIndexFromTotalDelta(5, 8, -999f, 110f))
        assertEquals(7, EditorGestureEngine.selectIndexFromTotalDelta(7, 8, -150f, 110f))
        assertEquals(0, EditorGestureEngine.selectIndexFromTotalDelta(2, 8, 999f, 110f))
        assertEquals(0, EditorGestureEngine.selectIndexFromTotalDelta(0, 8, 150f, 110f))

        // Returning to start dy always restores startIndex (zero drift)
        assertEquals(3, EditorGestureEngine.selectIndexFromTotalDelta(3, 8, 0f, 110f))

        // Degenerate/non-finite inputs are handled safely
        assertEquals(0, EditorGestureEngine.selectIndexFromTotalDelta(0, 1, -500f, 110f))
        assertEquals(0, EditorGestureEngine.selectIndexFromTotalDelta(0, 8, Float.NaN, 110f))
        assertEquals(0, EditorGestureEngine.selectIndexFromTotalDelta(0, 8, -200f, 0f))
    }

    @Test
    fun stepVerticalSelection_reversedDirectionStepsAndClampsAtBounds() {
        // Below threshold -> no step, accumulates remainder
        val subThreshold = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 1,
            paramCount = 5,
            accumulatedDyPx = -30f,
            stepThresholdPx = 50f
        )
        assertFalse(subThreshold.stepped)
        assertEquals(1, subThreshold.newIndex)
        assertEquals(-30f, subThreshold.remainingDyPx, 0.001f)

        // Single swipe UP (-65px) moves DOWN the list (1 -> 2) with -15px remainder preserved
        val stepNext = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 1,
            paramCount = 5,
            accumulatedDyPx = -65f,
            stepThresholdPx = 50f
        )
        assertTrue(stepNext.stepped)
        assertEquals(2, stepNext.newIndex)
        assertEquals(-15f, stepNext.remainingDyPx, 0.001f)

        // Single swipe DOWN (+65px) moves UP the list (2 -> 1) with +15px remainder preserved
        val stepPrev = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 2,
            paramCount = 5,
            accumulatedDyPx = 65f,
            stepThresholdPx = 50f
        )
        assertTrue(stepPrev.stepped)
        assertEquals(1, stepPrev.newIndex)
        assertEquals(15f, stepPrev.remainingDyPx, 0.001f)

        // Multi-step downward fast flick clamped at index 0 with remainder cleared (no wrap)
        val clampedTop = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 2,
            paramCount = 5,
            accumulatedDyPx = 240f,
            stepThresholdPx = 50f
        )
        assertTrue(clampedTop.stepped)
        assertEquals(0, clampedTop.newIndex)
        assertEquals(0f, clampedTop.remainingDyPx, 0.001f)

        // Already at last item, swipe UP -> no step, no wrap
        val clampedBottom = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 4,
            paramCount = 5,
            accumulatedDyPx = -120f,
            stepThresholdPx = 50f
        )
        assertFalse(clampedBottom.stepped)
        assertEquals(4, clampedBottom.newIndex)
        assertEquals(0f, clampedBottom.remainingDyPx, 0.001f)
    }

    @Test
    fun computeHorizontalValue_mapsDeltaProportionallyAndClampsStrictly() {
        val evSpec = AdjustableParamSpec(
            key = EditGraph.PARAM_EXPOSURE_EV,
            label = "Exposure",
            min = -2.5f,
            max = 2.5f,
            defaultValue = 0f,
            format = ParamValueFormat.EV
        )

        // Sweep half the effective width (+900px of 1000px * 1.8 = 1800px) => +2.5 EV from 0f
        val halfRight = EditorGestureEngine.computeHorizontalValue(
            startValue = 0f,
            totalDxPx = 900f,
            canvasWidthPx = 1000f,
            spec = evSpec
        )
        assertEquals(2.5f, halfRight, 0.01f)

        // Check proportionality across different viewport widths
        val narrow = EditorGestureEngine.computeHorizontalValue(0f, 180f, 360f, evSpec)
        val wide = EditorGestureEngine.computeHorizontalValue(0f, 540f, 1080f, evSpec)
        assertEquals(narrow, wide, 0.001f)

        // Huge overshoot clamps strictly to spec.max
        val clampedHigh = EditorGestureEngine.computeHorizontalValue(
            startValue = 1.0f,
            totalDxPx = 2500f,
            canvasWidthPx = 1000f,
            spec = evSpec
        )
        assertEquals(2.5f, clampedHigh, 0.0001f)

        // Huge negative drag clamps strictly to spec.min
        val clampedLow = EditorGestureEngine.computeHorizontalValue(
            startValue = -0.5f,
            totalDxPx = -2500f,
            canvasWidthPx = 1000f,
            spec = evSpec
        )
        assertEquals(-2.5f, clampedLow, 0.0001f)

        // Zero canvas width safely uses minimum fallback divisor without NaN/Infinity
        val zeroWidthSafe = EditorGestureEngine.computeHorizontalValue(
            startValue = 0f,
            totalDxPx = 90f,
            canvasWidthPx = 0f,
            spec = evSpec
        )
        assertTrue(zeroWidthSafe.isFinite())
        assertTrue(zeroWidthSafe in evSpec.min..evSpec.max)
    }

    @Test
    fun crossedDefaultValue_detectsZeroDetentInBothDirections() {
        val contrastSpec = AdjustableParamSpec(
            key = EditGraph.PARAM_CONTRAST,
            label = "Contrast",
            min = -1f,
            max = 1f,
            defaultValue = 0f,
            format = ParamValueFormat.SIGNED_PERCENT
        )
        assertTrue(EditorGestureEngine.crossedDefaultValue(-0.08f, 0.02f, contrastSpec))
        assertTrue(EditorGestureEngine.crossedDefaultValue(0.05f, -0.01f, contrastSpec))
        assertFalse(EditorGestureEngine.crossedDefaultValue(0.10f, 0.25f, contrastSpec))
        assertFalse(EditorGestureEngine.crossedDefaultValue(-0.30f, -0.15f, contrastSpec))
    }

    @Test
    fun paramsForNode_exposesExpectedStudioParametersAndReadsValues() {
        val graph = EditGraph.defaultStudioGraph("content://media/external/images/media/99")
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(1.25f))
            .setNodeOpacity(EditNodeId("node_exposure"), 0.8f)

        val exposureNode = graph.findNode(EditNodeId("node_exposure"))!!
        val params = EditorGestureEngine.paramsForNode(exposureNode)
        assertEquals(
            listOf("Exposure", "Contrast", "Highlights", "Shadows", "Whites", "Blacks", "Tone Roll-off", "Opacity"),
            params.map { it.label }
        )
        assertEquals(1.25f, EditorGestureEngine.readParamValue(exposureNode, params[0]), 0.001f)
        assertEquals("+1.25 EV", EditorGestureEngine.formatParamValue(params[0], 1.25f))
        assertEquals(1.0f, EditorGestureEngine.readParamValue(exposureNode, params[6]), 0.001f)
        assertEquals(0.8f, EditorGestureEngine.readParamValue(exposureNode, params[7]), 0.001f)
        assertEquals("80%", EditorGestureEngine.formatParamValue(params[7], 0.8f))

        val curveNode = graph.findNode(EditNodeId("node_tone_curve"))!!
        val curveParams = EditorGestureEngine.paramsForNode(curveNode)
        assertTrue(curveParams.any { it.label == "RGB Midtones Pt" })
        assertTrue(curveParams.any { it.label == "In Black" })
        assertTrue(curveParams.any { it.label == "Mid Gamma" })

        val wbNode = graph.findNode(EditNodeId("node_white_balance"))!!
        assertEquals(listOf("Temperature", "Tint", "Opacity"), EditorGestureEngine.paramsForNode(wbNode).map { it.label })

        val vignetteNode = EditGraph.defaultNodeForKind(EditNodeKind.VIGNETTE_OPTICS, EditNodeId("v"))
        assertEquals(
            listOf("Vignette", "Midpoint", "Feather", "Roundness", "Highlight Prot.", "Opacity"),
            EditorGestureEngine.paramsForNode(vignetteNode).map { it.label }
        )
    }

    @Test
    fun viewportClampingAndInteractionModeSwitching_workWithoutGestureConflict() {
        val fit = CanvasViewportState()
        assertFalse(EditorGestureEngine.shouldSingleFingerPan(EditorInteractionMode.TUNE, fit))
        assertTrue(EditorGestureEngine.shouldSingleFingerPan(EditorInteractionMode.INSPECT, fit))

        // Double-tap zooms to 2.5x and switches single-finger drag cleanly into pan
        val zoomed = EditorGestureEngine.toggleDoubleTapZoom(fit)
        assertEquals(EditorGestureEngine.DOUBLE_TAP_ZOOM, zoomed.scale, 0.001f)
        assertTrue(EditorGestureEngine.shouldSingleFingerPan(EditorInteractionMode.TUNE, zoomed))

        // Pan clamps strictly to (canvasSize * (scale - 1)) / 2
        val panned = EditorGestureEngine.computeClampedViewport(
            current = zoomed,
            zoomFactor = 1f,
            panDeltaX = 5000f,
            panDeltaY = -5000f,
            canvasWidthPx = 1000f,
            canvasHeightPx = 2000f
        )
        assertEquals(750f, panned.panX, 0.01f)
        assertEquals(-1500f, panned.panY, 0.01f)

        // Zooming back to 1x resets pan to zero
        val reset = EditorGestureEngine.computeClampedViewport(
            current = panned,
            zoomFactor = 0.1f,
            panDeltaX = 50f,
            panDeltaY = 50f,
            canvasWidthPx = 1000f,
            canvasHeightPx = 2000f
        )
        assertEquals(1f, reset.scale, 0.001f)
        assertEquals(0f, reset.panX, 0.001f)
        assertEquals(0f, reset.panY, 0.001f)
        assertFalse(EditorGestureEngine.shouldSingleFingerPan(EditorInteractionMode.TUNE, reset))
    }

    @Test
    fun canStartParameterSwipe_enforcesGestureOwnershipMatrix() {
        // Allowed in Tune mode for Tune Image, Looks, Mask Refine, and Perspective
        assertTrue(
            EditorGestureEngine.canStartParameterSwipe(
                isMaskEditingMode = false,
                activeMaskTool = MaskToolMode.BRUSH,
                isLooksMode = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.EXPOSURE_TONE
            )
        )
        assertTrue(
            EditorGestureEngine.canStartParameterSwipe(
                isMaskEditingMode = false,
                activeMaskTool = MaskToolMode.BRUSH,
                isLooksMode = true,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.BRUSH_ADJUST
            )
        )
        assertTrue(
            EditorGestureEngine.canStartParameterSwipe(
                isMaskEditingMode = true,
                activeMaskTool = MaskToolMode.REFINE,
                isLooksMode = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.EXPOSURE_TONE
            )
        )
        assertTrue(
            EditorGestureEngine.canStartParameterSwipe(
                isMaskEditingMode = false,
                activeMaskTool = MaskToolMode.BRUSH,
                isLooksMode = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.CROP_TRANSFORM,
                activeToolId = StudioToolId.PERSPECTIVE,
                showCropFrameOverlay = true
            )
        )

        // Blocked in INSPECT mode, non-refine Mask mode, and interactive overlay tools
        assertFalse(
            EditorGestureEngine.canStartParameterSwipe(
                isMaskEditingMode = false,
                activeMaskTool = MaskToolMode.BRUSH,
                isLooksMode = false,
                interactionMode = EditorInteractionMode.INSPECT,
                selectedNodeKind = EditNodeKind.EXPOSURE_TONE
            )
        )
        assertFalse(
            EditorGestureEngine.canStartParameterSwipe(
                isMaskEditingMode = true,
                activeMaskTool = MaskToolMode.BRUSH,
                isLooksMode = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.EXPOSURE_TONE
            )
        )
        listOf(
            EditNodeKind.BRUSH_ADJUST,
            EditNodeKind.HEAL_RETOUCH,
            EditNodeKind.SELECTIVE_POINTS,
            EditNodeKind.DOUBLE_EXPOSURE,
            EditNodeKind.CANVAS_EXPAND,
            EditNodeKind.TEXT_OVERLAY
        ).forEach { kind ->
            assertFalse(
                "Expected swipe blocked for $kind",
                EditorGestureEngine.canStartParameterSwipe(
                    isMaskEditingMode = false,
                    activeMaskTool = MaskToolMode.BRUSH,
                    isLooksMode = false,
                    interactionMode = EditorInteractionMode.TUNE,
                    selectedNodeKind = kind
                )
            )
        }
        assertFalse(
            EditorGestureEngine.canStartParameterSwipe(
                isMaskEditingMode = false,
                activeMaskTool = MaskToolMode.BRUSH,
                isLooksMode = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.CROP_TRANSFORM,
                activeToolId = StudioToolId.CROP,
                showCropFrameOverlay = true
            )
        )
        assertFalse(
            EditorGestureEngine.canStartParameterSwipe(
                isMaskEditingMode = false,
                activeMaskTool = MaskToolMode.BRUSH,
                isLooksMode = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.PORTRAIT_RETOUCH,
                hasPortraitManualRegion = true
            )
        )
        assertTrue(
            EditorGestureEngine.canStartParameterSwipe(
                isMaskEditingMode = false,
                activeMaskTool = MaskToolMode.BRUSH,
                isLooksMode = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.PORTRAIT_RETOUCH,
                hasPortraitManualRegion = false
            )
        )
    }

    @Test
    fun formatParamValue_supportsAllConfiguredFormats() {
        assertEquals("+0.50 EV", EditorGestureEngine.formatParamValue(
            AdjustableParamSpec("e", "Exposure", -2.5f, 2.5f, 0f, ParamValueFormat.EV), 0.5f
        ))
        assertEquals("-25", EditorGestureEngine.formatParamValue(
            AdjustableParamSpec("c", "Contrast", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT), -0.25f
        ))
        assertEquals("75%", EditorGestureEngine.formatParamValue(
            AdjustableParamSpec("o", "Opacity", 0f, 1f, 1f, ParamValueFormat.UNSIGNED_PERCENT), 0.75f
        ))
        assertEquals("1.20", EditorGestureEngine.formatParamValue(
            AdjustableParamSpec("g", "Gamma", 0.2f, 3f, 1f, ParamValueFormat.GAMMA), 1.2f
        ))
        assertEquals("180°", EditorGestureEngine.formatParamValue(
            AdjustableParamSpec("a", "Angle", 0f, 360f, 0f, ParamValueFormat.DEGREES), 180f
        ))
        assertEquals("+2.5°", EditorGestureEngine.formatParamValue(
            AdjustableParamSpec("s", "Straighten", -45f, 45f, 0f, ParamValueFormat.STRAIGHTEN_DEG), 2.5f
        ))
        assertEquals("1.5 px", EditorGestureEngine.formatParamValue(
            AdjustableParamSpec("r", "Radius", 0.5f, 5f, 1f, ParamValueFormat.RADIUS), 1.5f
        ))
        assertEquals("#42", EditorGestureEngine.formatParamValue(
            AdjustableParamSpec("i", "Seed", 1f, 999f, 1f, ParamValueFormat.INTEGER, isIntParam = true), 42f
        ))
    }

    @Test
    fun cancelToolSessionPattern_restoresPreToolGraphViaHistory() {
        val base = EditGraph.defaultStudioGraph("content://photo/1")
        val manager = EditGraphHistoryManager(base)
        val preTool = manager.state().currentGraph

        val afterEv = preTool.updateParameter(
            EditNodeId("node_exposure"),
            EditGraph.PARAM_EXPOSURE_EV,
            NodeParamValue.FloatValue(1.5f)
        )
        manager.commit(afterEv, "Tune Image: Exposure")
        val afterContrast = afterEv.updateParameter(
            EditNodeId("node_exposure"),
            EditGraph.PARAM_CONTRAST,
            NodeParamValue.FloatValue(0.4f)
        )
        manager.commit(afterContrast, "Tune Image: Contrast")

        // Cancelling restores pre-tool snapshot cleanly via existing history stack
        manager.commit(preTool, "Cancel Tune Image")
        assertEquals(preTool, manager.state().currentGraph)
        assertTrue(manager.state().canUndo)
    }
}
