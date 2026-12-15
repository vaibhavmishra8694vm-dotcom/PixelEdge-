package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.AutoToneAnalyzer
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.CurvePoint
import com.example.core.imaging.LevelsParams
import com.example.core.imaging.ToneCurveEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToneCurveAndAutoToneTest {

    @Test
    fun monotoneSpline_interpolatesExactKnotsWithoutFoldingOrNan() {
        // Steep S-curve with non-finite/out-of-order inputs mixed in to test sanitization
        val rawPoints = listOf(
            CurvePoint(0.75f, 0.90f),
            CurvePoint(0.0f, 0.0f),
            CurvePoint(Float.NaN, 0.5f),
            CurvePoint(0.25f, 0.10f),
            CurvePoint(0.50f, 0.50f),
            CurvePoint(1.0f, 1.0f),
            CurvePoint(Float.POSITIVE_INFINITY, 1.0f)
        )
        val spline = ToneCurveEngine.buildSpline(rawPoints)

        // Exact knot interpolation
        assertEquals(0.00f, spline.evaluate(0.00f), 1e-4f)
        assertEquals(0.10f, spline.evaluate(0.25f), 1e-4f)
        assertEquals(0.50f, spline.evaluate(0.50f), 1e-4f)
        assertEquals(0.90f, spline.evaluate(0.75f), 1e-4f)
        assertEquals(1.00f, spline.evaluate(1.00f), 1e-4f)

        // Strict monotonicity across 256 samples (never folds or produces NaN/Inf)
        var prev = -1f
        for (i in 0..255) {
            val x = i / 255f
            val y = spline.evaluate(x)
            assertTrue("Non-finite output at x=$x", y.isFinite())
            assertTrue("Out-of-bounds output $y at x=$x", y in 0f..1f)
            assertTrue("Spline folded at x=$x: $y < $prev", y >= prev - 1e-5f)
            prev = y
        }
        assertEquals(0f, spline.evaluate(Float.NaN), 1e-5f)
    }

    @Test
    fun curvePointMutation_neverCrossesNeighborsOrRemovesEndpoints() {
        val base = ToneCurveEngine.defaultFivePointCurve()
        // Attempt to drag Shadows knot (index 1, x=0.25) past Midtones (x=0.50)
        val moved = ToneCurveEngine.movePoint(base, index = 1, newX = 0.85f, newY = 0.35f)
        assertTrue(moved[1].x < moved[2].x)
        assertEquals(0.35f, moved[1].y, 1e-4f)

        // Upsert new knot between 0.50 and 0.75
        val (withNew, insertedIdx) = ToneCurveEngine.upsertPoint(moved, x = 0.62f, y = 0.70f)
        assertEquals(6, withNew.size)
        assertEquals(0.62f, withNew[insertedIdx].x, 1e-3f)

        // Removing interior knot works; removing endpoints (0 or last) is ignored safely
        val afterRemove = ToneCurveEngine.removeInteriorPoint(withNew, insertedIdx)
        assertEquals(5, afterRemove.size)
        assertEquals(5, ToneCurveEngine.removeInteriorPoint(afterRemove, 0).size)
        assertEquals(5, ToneCurveEngine.removeInteriorPoint(afterRemove, 4).size)
    }

    @Test
    fun levelsParams_sanitizeDegenerateBoundsAndApplyGammaAccurately() {
        // Inverted/degenerate inputs must never divide by zero or emit NaN
        val degenerate = LevelsParams(
            inputBlack = 0.90f,
            inputWhite = 0.20f,
            midtoneGamma = -5f,
            outputBlack = Float.NaN,
            outputWhite = 2.0f
        ).sanitized()
        assertTrue(degenerate.inputWhite >= degenerate.inputBlack + LevelsParams.MIN_LEVEL_SPAN - 1e-5f)
        assertEquals(LevelsParams.MIN_GAMMA, degenerate.midtoneGamma, 1e-4f)
        assertEquals(0f, degenerate.outputBlack, 1e-4f)
        assertEquals(1f, degenerate.outputWhite, 1e-4f)

        // Midtone gamma = 2.0 brightens 0.25 input -> 0.50 output cleanly
        val gamma2 = LevelsParams(midtoneGamma = 2.0f)
        assertEquals(0.50f, ToneCurveEngine.evaluateLevel(0.25f, gamma2), 1e-3f)

        // Output black/white compression maps [0, 1] into [0.1, 0.9]
        val compressed = LevelsParams(outputBlack = 0.1f, outputWhite = 0.9f)
        assertEquals(0.1f, ToneCurveEngine.evaluateLevel(0f, compressed), 1e-4f)
        assertEquals(0.9f, ToneCurveEngine.evaluateLevel(1f, compressed), 1e-4f)
    }

    @Test
    fun autoToneAnalyzer_balancesDarkBrightAndLowContrastHistogramsDeterministically() {
        // Underexposed dark image (luma clustered around 0.14..0.28)
        val darkSamples = FloatArray(500) { i -> 0.12f + (i % 100) * 0.0018f }
        val darkHist = AutoToneAnalyzer.computeHistogramFromLumaSamples(darkSamples)
        val darkAuto = AutoToneAnalyzer.analyze(darkHist)
        val darkAutoRepeat = AutoToneAnalyzer.analyze(darkHist)
        assertEquals(darkAuto, darkAutoRepeat) // 100% deterministic
        assertTrue("Expected positive EV lift for dark photo, got ${darkAuto.exposureEv}", darkAuto.exposureEv > 0.3f)
        assertTrue("Expected positive whites expansion for dark photo", darkAuto.whites > 0f)

        // Overexposed bright image with clipped highlights (luma 0.78..1.0)
        val brightSamples = FloatArray(500) { i -> 0.78f + (i % 100) * 0.0022f }
        val brightHist = AutoToneAnalyzer.computeHistogramFromLumaSamples(brightSamples)
        val brightAuto = AutoToneAnalyzer.analyze(brightHist)
        assertTrue("Expected negative EV pull for overexposed photo, got ${brightAuto.exposureEv}", brightAuto.exposureEv < -0.25f)
        assertTrue("Expected highlight roll-off protection, got ${brightAuto.highlights}", brightAuto.highlights < 0f)
        assertTrue("Expected blacks anchor pull, got ${brightAuto.blacks}", brightAuto.blacks < 0f)

        // Flat mid-gray low-contrast image -> boosts contrast safely
        val flatSamples = FloatArray(500) { i -> 0.42f + (i % 40) * 0.002f }
        val flatAuto = AutoToneAnalyzer.analyze(AutoToneAnalyzer.computeHistogramFromLumaSamples(flatSamples))
        assertTrue("Expected positive contrast boost for flat histogram", flatAuto.contrast > 0.2f)
    }

    @Test
    fun curveAndToneEdits_triggerPreciseDirtyNodeInvalidationAndGpuLutCompilation() {
        val tracker = EditGraphDirtyTracker<Unit>()
        val g0 = EditGraph.defaultStudioGraph("content://photo/p2s1")

        // Identity graph compiles 0 active GPU passes (clean optimization)
        val plan0 = EditGraphGpuBridge.compile(g0, showBeforeOriginal = false, dirtyTracker = tracker)
        assertEquals(0, plan0.activeNodes.size)

        // Edit Red curve channel on node_tone_curve (index 1)
        val redBoost = listOf(
            CurvePoint(0f, 0f),
            CurvePoint(0.25f, 0.30f),
            CurvePoint(0.50f, 0.65f),
            CurvePoint(0.75f, 0.85f),
            CurvePoint(1f, 1f)
        )
        val g1 = g0.updateParameter(
            EditNodeId("node_tone_curve"),
            EditGraph.PARAM_CURVE_RED,
            NodeParamValue.FloatListValue(ToneCurveEngine.encodePoints(redBoost))
        )
        val plan1 = EditGraphGpuBridge.compile(g1, showBeforeOriginal = false, dirtyTracker = tracker)

        // Upstream node_exposure stays CLEAN; node_tone_curve & downstream become DIRTY
        assertEquals(listOf(EditNodeId("node_exposure")), plan1.dirtyDiff.cleanNodeIds)
        assertEquals(1, plan1.dirtyDiff.dirtyFromIndex)
        assertEquals(1, plan1.activeNodes.size)

        val compiledCurve = plan1.activeNodes.single()
        assertEquals(EditGraphGpuBridge.SHADER_KIND_CURVE_LEVELS, compiledCurve.shaderKindId)
        assertNotNull(compiledCurve.curveLut)
        val lut = compiledCurve.curveLut!!.rgba256
        assertEquals(ToneCurveEngine.LUT_SIZE * 4, lut.size)
        // Midtone entry (index 128): Red channel boosted (~0.65) while Green/Blue remain ~0.50
        val midBase = 128 * 4
        assertTrue(lut[midBase] > 0.60f)
        assertEquals(0.50f, lut[midBase + 1], 0.02f)
        assertEquals(0.50f, lut[midBase + 2], 0.02f)

        // Editing Whites on node_exposure invalidates from index 0
        val g2 = g1.updateParameter(
            EditNodeId("node_exposure"),
            EditGraph.PARAM_WHITES,
            NodeParamValue.FloatValue(0.35f)
        )
        val plan2 = EditGraphGpuBridge.compile(g2, showBeforeOriginal = false, dirtyTracker = tracker)
        assertEquals(0, plan2.dirtyDiff.dirtyFromIndex)
        assertEquals(2, plan2.activeNodes.size)
        assertEquals(0.35f, plan2.activeNodes[0].p4, 1e-4f)
        assertNotEquals(
            plan1.dirtyDiff.cumulativeFingerprints[EditNodeId("node_tone_curve")],
            plan2.dirtyDiff.cumulativeFingerprints[EditNodeId("node_tone_curve")]
        )
    }

    @Test
    fun pxeRecipeCodec_roundTripsCurvesLevelsWhitesBlacksAndDecodesLegacyV1Recipes() {
        val curvePts = listOf(0f, 0.05f, 0.30f, 0.22f, 0.60f, 0.72f, 1f, 0.96f)
        val graph = EditGraph.defaultStudioGraph("content://media/external/images/media/777")
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_WHITES, NodeParamValue.FloatValue(0.28f))
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_BLACKS, NodeParamValue.FloatValue(-0.18f))
            .updateParameter(EditNodeId("node_tone_curve"), EditGraph.PARAM_CURVE_MASTER, NodeParamValue.FloatListValue(curvePts))
            .updateParameter(EditNodeId("node_tone_curve"), EditGraph.PARAM_LEVELS_GAMMA, NodeParamValue.FloatValue(1.35f))

        val encoded = PxeRecipeCodec.encode(graph, pretty = true)
        val decoded = PxeRecipeCodec.decode(encoded)
        assertTrue(decoded is AppResult.Success)
        val restored = (decoded as AppResult.Success).data.graph
        assertEquals(0.28f, restored.findNode(EditNodeId("node_exposure"))!!.floatParam(EditGraph.PARAM_WHITES), 1e-5f)
        assertEquals(-0.18f, restored.findNode(EditNodeId("node_exposure"))!!.floatParam(EditGraph.PARAM_BLACKS), 1e-5f)
        assertEquals(1.35f, restored.findNode(EditNodeId("node_tone_curve"))!!.floatParam(EditGraph.PARAM_LEVELS_GAMMA), 1e-5f)
        assertEquals(curvePts, restored.findNode(EditNodeId("node_tone_curve"))!!.floatListParam(EditGraph.PARAM_CURVE_MASTER))

        // Backward compatibility: older P1S3 4-node .pxe JSON without whites/blacks/CURVE decodes cleanly
        val legacyP1S3Json = """
            {
              "format": "pixeledge.pxe",
              "schemaVersion": 1,
              "graphId": "legacy-p1s3",
              "sourceUri": "content://legacy/photo/1",
              "updatedAtMillis": 1740000000000,
              "nodes": [
                {
                  "id": "node_exposure",
                  "kind": "EXPOSURE_TONE",
                  "label": "Exposure & Tone",
                  "isEnabled": true,
                  "opacity": 1.0,
                  "blendMode": "NORMAL",
                  "parameters": {
                    "exposureEv": {"type": "float", "v": 0.75},
                    "contrast": {"type": "float", "v": 0.2}
                  }
                }
              ],
              "snapshots": []
            }
        """.trimIndent()

        val legacyDecoded = PxeRecipeCodec.decode(legacyP1S3Json)
        assertTrue("Expected legacy P1S3 recipe to decode cleanly", legacyDecoded is AppResult.Success)
        val legacyGraph = (legacyDecoded as AppResult.Success).data.graph
        val legacyExp = legacyGraph.findNode(EditNodeId("node_exposure"))!!
        assertEquals(0.75f, legacyExp.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-5f)
        assertEquals(0f, legacyExp.floatParam(EditGraph.PARAM_WHITES, 0f), 1e-5f)
        assertEquals(0f, legacyExp.floatParam(EditGraph.PARAM_BLACKS, 0f), 1e-5f)
    }
}
