package com.example

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.ui.editor.AdjustableParamSpec
import com.example.ui.editor.CanvasViewportState
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorInteractionMode
import com.example.ui.editor.GestureAxisLock
import com.example.ui.editor.ParamValueFormat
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
    }

    @Test
    fun stepVerticalSelection_stepsDownUpAndClampsAtBounds() {
        // Below threshold -> no step, accumulates remainder
        val subThreshold = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 1,
            paramCount = 5,
            accumulatedDyPx = 30f,
            stepThresholdPx = 50f
        )
        assertFalse(subThreshold.stepped)
        assertEquals(1, subThreshold.newIndex)
        assertEquals(30f, subThreshold.remainingDyPx, 0.001f)

        // Single step down with remainder preserved
        val stepDown = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 1,
            paramCount = 5,
            accumulatedDyPx = 65f,
            stepThresholdPx = 50f
        )
        assertTrue(stepDown.stepped)
        assertEquals(2, stepDown.newIndex)
        assertEquals(15f, stepDown.remainingDyPx, 0.001f)

        // Multi-step upward fast flick clamped at index 0 with remainder cleared
        val clampedTop = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 2,
            paramCount = 5,
            accumulatedDyPx = -240f,
            stepThresholdPx = 50f
        )
        assertTrue(clampedTop.stepped)
        assertEquals(0, clampedTop.newIndex)
        assertEquals(0f, clampedTop.remainingDyPx, 0.001f)

        // Already at bottom bound -> no step
        val clampedBottom = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 4,
            paramCount = 5,
            accumulatedDyPx = 120f,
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

        // Sweep half the effective width (+410px of 1000px * 0.82 = 820px) => +2.5 EV from 0f
        val halfRight = EditorGestureEngine.computeHorizontalValue(
            startValue = 0f,
            totalDxPx = 410f,
            canvasWidthPx = 1000f,
            spec = evSpec
        )
        assertEquals(2.5f, halfRight, 0.01f)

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
}
