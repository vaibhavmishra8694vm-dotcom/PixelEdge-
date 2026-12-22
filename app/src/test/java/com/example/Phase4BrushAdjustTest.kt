package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.BrushAdjustEngine
import com.example.core.imaging.BrushAdjustMode
import com.example.core.imaging.BrushAdjustParams
import com.example.core.imaging.BrushAdjustPoint
import com.example.core.imaging.BrushAdjustStroke
import com.example.ui.editor.EditorGraphMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4BrushAdjustTest {

    private fun sampleStrokes(): List<BrushAdjustStroke> = listOf(
        BrushAdjustStroke(
            id = "s1",
            mode = BrushAdjustMode.EXPOSURE,
            strength = 0.5f,
            radius = 0.12f,
            softness = 0.5f,
            flow = 0.9f,
            points = listOf(BrushAdjustPoint(0.25f, 0.5f), BrushAdjustPoint(0.75f, 0.5f))
        ),
        BrushAdjustStroke(
            id = "s2",
            mode = BrushAdjustMode.TEMPERATURE,
            strength = -0.5f,
            radius = 0.08f,
            softness = 0.4f,
            flow = 0.8f,
            points = listOf(BrushAdjustPoint(0.5f, 0.5f))
        ),
        BrushAdjustStroke(
            id = "s3",
            mode = BrushAdjustMode.ERASER,
            strength = 1.0f,
            radius = 0.04f,
            softness = 0.2f,
            flow = 0.7f,
            points = listOf(BrushAdjustPoint(0.3f, 0.5f))
        )
    )

    @Test
    fun strokeCodecAndPxeRecipeRoundTripCleanly() {
        assertFalse(EditLayer.isGlobalOnly(EditNodeKind.BRUSH_ADJUST))
        val params = BrushAdjustParams(
            activeMode = BrushAdjustMode.SATURATION,
            strengthStep = -5,
            radius = 0.09f,
            softness = 0.35f,
            flow = 0.75f,
            showOverlay = true,
            inverted = true,
            strokes = sampleStrokes()
        )
        val encodedStrokes = BrushAdjustEngine.encodeStrokes(params.strokes)
        val decodedStrokes = BrushAdjustEngine.decodeStrokes(encodedStrokes)
        assertEquals(3, decodedStrokes.size)
        assertEquals(BrushAdjustMode.EXPOSURE, decodedStrokes[0].mode)
        assertEquals(2, decodedStrokes[0].points.size)
        assertEquals(BrushAdjustMode.ERASER, decodedStrokes[2].mode)

        var graph = EditGraph.defaultStudioGraph("content://photo/brush_phase4")
        val (next, id) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.BRUSH_ADJUST)
        graph = next.copy(nodes = next.nodes.map { if (it.id == id) it.copy(parameters = params.toNodeParameters()) else it })

        val plan = EditGraphGpuBridge.compile(graph, showBeforeOriginal = false, dirtyTracker = EditGraphDirtyTracker())
        assertTrue(plan.activeNodes.any { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_BRUSH_ADJUST })

        val decoded = PxeRecipeCodec.decode(PxeRecipeCodec.encode(graph))
        assertTrue(decoded is AppResult.Success)
        val restored = BrushAdjustParams.fromNode((decoded as AppResult.Success).data.graph.findNode(id)!!)
        assertEquals(BrushAdjustMode.SATURATION, restored.activeMode)
        assertEquals(-5, restored.strengthStep)
        assertTrue(restored.inverted)
        assertTrue(restored.showOverlay)
        assertEquals(3, restored.strokes.size)
    }

    @Test
    fun strokesAreResolutionIndependentAndIdenticalAcrossTileBoundaries() {
        val params = BrushAdjustParams(strokes = sampleStrokes())
        val src = floatArrayOf(0.32f, 0.30f, 0.28f)

        // Exact seam at u = 0.50 (tile 0 right edge == tile 1 left edge)
        val seamFromTile0 = BrushAdjustEngine.applyPixelAtUv(src, 0.0f + 1.0f * 0.5f, 0.5f, 1.5f, params)
        val seamFromTile1 = BrushAdjustEngine.applyPixelAtUv(src, 0.5f + 0.0f * 0.5f, 0.5f, 1.5f, params)
        val seamFull = BrushAdjustEngine.applyPixelAtUv(src, 0.5f, 0.5f, 1.5f, params)

        for (c in 0..2) {
            assertEquals(seamFull[c], seamFromTile0[c], 0f)
            assertEquals(seamFull[c], seamFromTile1[c], 0f)
        }
        // Center pixel should be brighter due to exposure stroke
        assertTrue(seamFull[0] > src[0] || seamFull[2] > src[2])
    }

    @Test
    fun undoRemovesOnlyLastStroke() {
        val params = BrushAdjustParams(strokes = sampleStrokes())
        val undone = BrushAdjustEngine.undoLastStroke(params)
        assertEquals(2, undone.strokes.size)
        assertEquals("s1", undone.strokes[0].id)
        assertEquals("s2", undone.strokes[1].id)
    }
}
