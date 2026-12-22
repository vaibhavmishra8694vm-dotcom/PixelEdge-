package com.example

import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.BrushAdjustParams
import com.example.core.imaging.BrushAdjustPoint
import com.example.core.imaging.BrushAdjustStroke
import com.example.core.imaging.CanvasExpandEngine
import com.example.core.imaging.DoubleExposureParams
import com.example.core.imaging.ExpandFillMode
import com.example.core.imaging.ExpandParams
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportScaleMode
import com.example.core.imaging.HealStroke
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.LensBlurParams
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MotionBlurParams
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SelectiveControlPoint
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.core.imaging.TextOverlayCodec
import com.example.core.imaging.TextOverlayItem
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorInteractionMode
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.StudioToolId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3CanvasExpandTest {

    @Test
    fun computeExpandedSizeHandlesClampingAndAspectPresets() {
        val params = ExpandParams(leftPct = 0.25f, rightPct = 0.25f, topPct = 0.1f, bottomPct = 0.2f)
        val layout = CanvasExpandEngine.computeExpandedSize(100, 200, params, maxPixels = 1_000_000L)
        assertEquals(150, layout.newW)
        assertEquals(260, layout.newH)
        assertEquals(25, layout.offsetX)
        assertEquals(20, layout.offsetY)
        assertFalse(layout.wasClamped)

        val clamped = CanvasExpandEngine.computeExpandedSize(1000, 1000, ExpandParams(0.5f, 0.5f, 0.5f, 0.5f), maxPixels = 1_500_000L)
        assertTrue(clamped.wasClamped)
        assertTrue(clamped.newW.toLong() * clamped.newH.toLong() <= 1_500_000L)

        val sq = ExpandParams.forAspectPreset(1600, 900, 1f, ExpandParams())
        assertTrue(sq.topPct > 0f && sq.bottomPct > 0f)
        assertEquals(0f, sq.leftPct, 1e-4f)
    }

    @Test
    fun allFourFillModesPreserveOriginalInteriorVerbatimAndSmartFillIsDeterministic() {
        val w = 24
        val h = 18
        val src = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val r = (x * 10).coerceIn(0, 255)
            val g = (y * 13).coerceIn(0, 255)
            val b = ((x + y) * 5).coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        for (mode in ExpandFillMode.entries) {
            val params = ExpandParams(leftPct = 0.25f, topPct = 0.25f, rightPct = 0.25f, bottomPct = 0.25f, fillMode = mode, seed = 1337)
            val (layout, out) = CanvasExpandEngine.expandPixelsArgb(src, w, h, params)!!
            for (sy in 0 until h) {
                for (sx in 0 until w) {
                    val expected = src[sy * w + sx]
                    val actual = out[(layout.offsetY + sy) * layout.newW + (layout.offsetX + sx)]
                    assertEquals("Interior pixel mismatch for $mode at ($sx,$sy)", expected, actual)
                }
            }
        }

        val smartParams = ExpandParams(leftPct = 0.25f, topPct = 0.25f, rightPct = 0.25f, bottomPct = 0.25f, fillMode = ExpandFillMode.SMART, seed = 999)
        val (_, runA) = CanvasExpandEngine.expandPixelsArgb(src, w, h, smartParams)!!
        val (_, runB) = CanvasExpandEngine.expandPixelsArgb(src, w, h, smartParams)!!
        assertArrayEquals("Smart fill must be deterministic for the same seed", runA, runB)
    }

    @Test
    fun remapGraphLocksAllCoordinateBearingNodesToOriginalInterior() {
        val layout = CanvasExpandEngine.computeExpandedSize(
            srcW = 100,
            srcH = 100,
            params = ExpandParams(leftPct = 0.5f, rightPct = 0.5f, topPct = 0f, bottomPct = 0f)
        )
        // newW = 200, offsetX = 50 -> old u=0.5 maps to (50+50)/200=0.5; old u=0.0 maps to 0.25!
        val radial = MaskComponent.RadialGradient(id = "r1", centerX = 0.2f, centerY = 0.5f, radiusX = 0.2f, radiusY = 0.2f)
        val linear = MaskComponent.LinearGradient(id = "l1", startX = 0.0f, startY = 0.2f, endX = 1.0f, endY = 0.8f)
        val lasso = MaskComponent.Lasso(id = "la1", points = listOf(MaskBrushPoint(0.0f, 0.5f), MaskBrushPoint(1.0f, 0.5f)))
        val shape = MaskComponent.Shape(id = "s1", centerX = 0.25f, centerY = 0.5f, halfWidth = 0.2f, halfHeight = 0.2f)
        val stack = NodeMaskStack(components = listOf(radial, linear, lasso, shape))

        val expNode = EditGraph.defaultNodeForKind(EditNodeKind.EXPOSURE_TONE, EditNodeId("exp1")).copy(maskStack = stack)
        val selNode = EditGraph.defaultNodeForKind(EditNodeKind.SELECTIVE_POINTS, EditNodeId("sel1")).copy(
            parameters = mapOf(EditGraph.PARAM_SELECTIVE_POINTS to NodeParamValue.FloatListValue(com.example.core.imaging.SelectiveControlPointEngine.encodePoints(listOf(SelectiveControlPoint(centerX = 0.0f, centerY = 0.5f, radius = 0.2f)))))
        )
        val healNode = EditGraph.defaultNodeForKind(EditNodeKind.HEAL_RETOUCH, EditNodeId("h1")).copy(
            parameters = mapOf(EditGraph.PARAM_HEAL_STROKES to NodeParamValue.FloatListValue(com.example.core.imaging.HealingEngine.encodeStrokes(listOf(HealStroke(targetX = 0.0f, targetY = 0.5f, sourceOffsetX = 0.2f)))))
        )
        val brushNode = EditGraph.defaultNodeForKind(EditNodeKind.BRUSH_ADJUST, EditNodeId("b1")).copy(
            parameters = BrushAdjustParams(strokes = listOf(BrushAdjustStroke("bs", com.example.core.imaging.BrushAdjustMode.DODGE_BURN, 0.5f, 0.1f, 0.5f, 0.8f, listOf(BrushAdjustPoint(0.0f, 0.5f))))).toNodeParameters()
        )
        val lensNode = EditGraph.defaultNodeForKind(EditNodeKind.LENS_BLUR, EditNodeId("lb1")).copy(
            parameters = mapOf(
                EditGraph.PARAM_LENS_BLUR_AMOUNT to NodeParamValue.FloatValue(0.5f),
                EditGraph.PARAM_LENS_BLUR_CENTER_X to NodeParamValue.FloatValue(0.0f),
                EditGraph.PARAM_LENS_BLUR_CENTER_Y to NodeParamValue.FloatValue(0.5f)
            )
        )
        val motionNode = EditGraph.defaultNodeForKind(EditNodeKind.MOTION_BLUR, EditNodeId("mb1")).copy(
            parameters = mapOf(
                EditGraph.PARAM_MOTION_BLUR_STRENGTH to NodeParamValue.FloatValue(0.5f),
                EditGraph.PARAM_MOTION_BLUR_CENTER_X to NodeParamValue.FloatValue(1.0f),
                EditGraph.PARAM_MOTION_BLUR_CENTER_Y to NodeParamValue.FloatValue(0.5f)
            )
        )
        val dblNode = EditGraph.defaultNodeForKind(EditNodeKind.DOUBLE_EXPOSURE, EditNodeId("d1")).copy(
            parameters = DoubleExposureParams(assetId = "abcdef0123456789.jpg", centerX = 0.0f, centerY = 0.5f).toNodeParameters()
        )
        val textNode = EditGraph.defaultNodeForKind(EditNodeKind.TEXT_OVERLAY, EditNodeId("t1")).copy(
            parameters = TextOverlayCodec.toNodeParameters(listOf(TextOverlayItem(posX = 0.10f, posY = 0.5f)))
        )
        val layer = EditLayer(id = "layer1", name = "L1", order = 0, maskStack = NodeMaskStack(listOf(radial)))
        val graph = EditGraph.defaultStudioGraph("content://photo/1").copy(
            nodes = listOf(expNode, selNode, healNode, brushNode, lensNode, motionNode, dblNode, textNode),
            layers = listOf(layer)
        )

        val remapped = CanvasExpandEngine.remapGraphForCanvasExpand(graph, layout)
        val rMask = remapped.findNode(EditNodeId("exp1"))!!.maskStack!!.components
        assertEquals(0.35f, (rMask[0] as MaskComponent.RadialGradient).centerX, 1e-4f)
        assertEquals(0.10f, (rMask[0] as MaskComponent.RadialGradient).radiusX, 1e-4f)
        assertEquals(0.25f, (rMask[1] as MaskComponent.LinearGradient).startX, 1e-4f)
        assertEquals(0.75f, (rMask[1] as MaskComponent.LinearGradient).endX, 1e-4f)
        assertEquals(0.25f, (rMask[2] as MaskComponent.Lasso).points.first().x, 1e-4f)
        assertEquals(0.375f, (rMask[3] as MaskComponent.Shape).centerX, 1e-4f)

        assertEquals(0.25f, SelectivePointsNodeParams.fromNode(remapped.findNode(EditNodeId("sel1"))!!).points.first().centerX, 1e-4f)
        assertEquals(0.25f, HealingNodeParams.fromNode(remapped.findNode(EditNodeId("h1"))!!).strokes.first().targetX, 1e-4f)
        assertEquals(0.10f, HealingNodeParams.fromNode(remapped.findNode(EditNodeId("h1"))!!).strokes.first().sourceOffsetX, 1e-4f)
        assertEquals(0.25f, BrushAdjustParams.fromNode(remapped.findNode(EditNodeId("b1"))!!).strokes.first().points.first().u, 1e-4f)
        assertEquals(0.25f, LensBlurParams.fromNode(remapped.findNode(EditNodeId("lb1"))!!).centerX, 1e-4f)
        assertEquals(0.75f, MotionBlurParams.fromNode(remapped.findNode(EditNodeId("mb1"))!!).centerX, 1e-4f)
        assertEquals(0.25f, DoubleExposureParams.fromNode(remapped.findNode(EditNodeId("d1"))!!).centerX, 1e-4f)
        assertEquals(0.30f, TextOverlayCodec.decodeItems(remapped.findNode(EditNodeId("t1"))!!.stringParam(EditGraph.PARAM_TEXT_ITEMS_JSON)).first().posX, 1e-4f)
        assertEquals(0.35f, (remapped.layers.first().maskStack.components.first() as MaskComponent.RadialGradient).centerX, 1e-4f)
    }

    @Test
    fun expandIsGlobalOnlyUpdatesExportPlanAndRoundTripsV7Recipe() {
        assertTrue(EditLayer.isGlobalOnly(EditNodeKind.CANVAS_EXPAND))
        assertTrue(StudioToolCatalog.tools.any { it.id == StudioToolId.EXPAND })
        assertFalse(
            EditorGestureEngine.shouldAllowLongPressCompare(
                isMaskEditingMode = false,
                isComparingSnapshot = false,
                isGeneratingSmartMask = false,
                isAiRestoreRunning = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.CANVAS_EXPAND
            )
        )

        val params = ExpandParams(leftPct = 0.2f, rightPct = 0.2f, topPct = 0.1f, bottomPct = 0.1f, fillMode = ExpandFillMode.MIRROR, seed = 777)
        val node = EditGraph.defaultNodeForKind(EditNodeKind.CANVAS_EXPAND, EditNodeId("exp_node")).copy(parameters = params.toNodeParameters())
        val graph = EditGraph.defaultStudioGraph("content://photo/1").copy(nodes = listOf(node))

        val dimPlan = ExportPlanner.computeDimensionPlan(1000, 1000, graph, ExportScaleMode.ORIGINAL)
        assertEquals(1400, dimPlan.outputWidth)
        assertEquals(1200, dimPlan.outputHeight)

        val json = PxeRecipeCodec.encode(graph)
        val decoded = PxeRecipeCodec.decode(json) as AppResult.Success
        val out = ExpandParams.fromNode(decoded.data.graph.nodes.single())
        assertEquals(params.leftPct, out.leftPct, 1e-4f)
        assertEquals(params.fillMode, out.fillMode)
        assertEquals(params.seed, out.seed)
    }
}
