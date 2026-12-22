package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.TonalContrastEngine
import com.example.core.imaging.TonalContrastParams
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorGraphMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Phase3TonalContrastTest {

    @Test
    fun zeroParamsProduceExactIdentity() {
        val neutral = TonalContrastParams(highTones = 0f, midTones = 0f, lowTones = 0f)
        assertTrue(neutral.isNeutral())
        val sample = floatArrayOf(0.18f, 0.42f, 0.77f)
        val out = TonalContrastEngine.applyPixelReference(sample, 0.1f, neutral)
        for (c in 0..2) {
            assertEquals(sample[c], out[c], 0f)
        }
    }

    @Test
    fun bandSeparationIsolatesLowMidAndHighTonesOnGradient() {
        val dark = floatArrayOf(0.05f, 0.05f, 0.05f)
        val mid = floatArrayOf(0.28f, 0.28f, 0.28f)
        val bright = floatArrayOf(0.88f, 0.88f, 0.88f)

        val lowOnly = TonalContrastParams(lowTones = 0.8f, protectShadows = 0f, protectHighlights = 0f)
        val dLow = abs(TonalContrastEngine.applyPixelReference(dark, 0.02f, lowOnly)[0] - dark[0])
        val hLow = abs(TonalContrastEngine.applyPixelReference(bright, 0.72f, lowOnly)[0] - bright[0])
        assertTrue("Low tones should move shadows more than highlights (dLow=$dLow, hLow=$hLow)", dLow > hLow * 2f)

        val highOnly = TonalContrastParams(highTones = 0.8f, protectShadows = 0f, protectHighlights = 0f)
        val dHigh = abs(TonalContrastEngine.applyPixelReference(dark, 0.02f, highOnly)[0] - dark[0])
        val hHigh = abs(TonalContrastEngine.applyPixelReference(bright, 0.72f, highOnly)[0] - bright[0])
        assertTrue("High tones should move highlights more than shadows (hHigh=$hHigh, dHigh=$dHigh)", hHigh > dHigh * 2f)

        val midOnly = TonalContrastParams(midTones = 0.8f, protectShadows = 0f, protectHighlights = 0f)
        val mMid = abs(TonalContrastEngine.applyPixelReference(mid, 0.18f, midOnly)[0] - mid[0])
        assertTrue("Mid tones should move midtone detail (mMid=$mMid)", mMid > 0.01f)
    }

    @Test
    fun tileBoundaryEvaluationMatchesFullImageReference() {
        val w = 32
        val h = 16
        val full = FloatArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val base = 0.08f + (x / (w - 1f)) * 0.75f
            val texture = if ((x + y) % 2 == 0) 0.06f else -0.06f
            (base + texture).coerceIn(0.01f, 0.99f)
        }
        val params = TonalContrastParams(highTones = 0.55f, midTones = 0.75f, lowTones = -0.35f)
        val fullOut = TonalContrastEngine.evalTileReference(full, w, h, 0, 0, w, h, params)
        val leftTile = TonalContrastEngine.evalTileReference(full, w, h, 0, 0, w / 2, h, params)
        val rightTile = TonalContrastEngine.evalTileReference(full, w, h, w / 2, 0, w / 2, h, params)

        for (y in 0 until h) {
            for (x in 0 until w / 2) {
                assertEquals(fullOut[y * w + x], leftTile[y * (w / 2) + x], 1e-6f)
                assertEquals(fullOut[y * w + (w / 2 + x)], rightTile[y * (w / 2) + x], 1e-6f)
            }
        }
    }

    @Test
    fun tonalContrastSupportsLayersGpuCompilationAndRecipeRoundTrip() {
        assertFalse(EditLayer.isGlobalOnly(EditNodeKind.TONAL_CONTRAST))
        var graph = EditGraph.defaultStudioGraph("content://photo/tonal")
        val (next, id) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.TONAL_CONTRAST)
        graph = next
            .updateParameter(id, EditGraph.PARAM_TONAL_HIGH, NodeParamValue.FloatValue(0.45f))
            .updateParameter(id, EditGraph.PARAM_TONAL_MID, NodeParamValue.FloatValue(0.30f))
            .updateParameter(id, EditGraph.PARAM_TONAL_LOW, NodeParamValue.FloatValue(-0.15f))
            .updateParameter(id, EditGraph.PARAM_TONAL_PROTECT_SHADOWS, NodeParamValue.FloatValue(0.6f))
            .updateParameter(id, EditGraph.PARAM_TONAL_PROTECT_HIGHLIGHTS, NodeParamValue.FloatValue(0.7f))

        val specs = EditorGestureEngine.paramsForNode(graph.findNode(id)!!)
        assertEquals(
            listOf("High tones", "Mid tones", "Low tones", "Protect shadows", "Protect highlights", "Opacity"),
            specs.map { it.label }
        )

        val plan = EditGraphGpuBridge.compile(graph, showBeforeOriginal = false, dirtyTracker = EditGraphDirtyTracker())
        assertTrue(plan.activeNodes.any { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_TONAL_CONTRAST })

        val decoded = PxeRecipeCodec.decode(PxeRecipeCodec.encode(graph))
        assertTrue(decoded is AppResult.Success)
        val restoredNode = (decoded as AppResult.Success).data.graph.findNode(id)
        assertNotNull(restoredNode)
        val restored = TonalContrastParams.fromNode(restoredNode!!)
        assertEquals(0.45f, restored.highTones, 1e-4f)
        assertEquals(0.30f, restored.midTones, 1e-4f)
        assertEquals(-0.15f, restored.lowTones, 1e-4f)
        assertEquals(0.6f, restored.protectShadows, 1e-4f)
        assertEquals(0.7f, restored.protectHighlights, 1e-4f)
    }
}
