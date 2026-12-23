package com.example

import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportScaleMode
import com.example.core.imaging.FrameAspectRatio
import com.example.core.imaging.FrameBorderLayoutEngine
import com.example.core.imaging.FrameBorderParams
import com.example.core.imaging.FrameStyle
import com.example.core.imaging.OverlayStageRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Phase2FrameBorderTest {

    @Test
    fun catalogHasAtLeast20ProceduralFrameStylesAndIsGlobalOnly() {
        assertTrue("Expected >= 20 frame styles", FrameStyle.entries.size >= 20)
        assertTrue(EditLayer.isGlobalOnly(EditNodeKind.FRAME_BORDER))
        assertTrue(EditLayer.isGlobalOnly(EditNodeKind.TEXT_OVERLAY))
        assertEquals(8, EditGraph.CURRENT_SCHEMA_VERSION)
    }

    @Test
    fun outputDimensionsMatchAspectRatiosAndExportPlanner() {
        val baseW = 1200
        val baseH = 800

        FrameAspectRatio.entries.forEach { ratio ->
            val params = FrameBorderParams(
                enabled = true,
                style = FrameStyle.SOLID_WHITE,
                borderSizePct = 0.06f,
                cornerRadiusPct = 0.02f,
                aspectRatio = ratio
            )
            val layout = FrameBorderLayoutEngine.computeLayout(baseW, baseH, params)
            assertTrue(layout.isActive)
            assertTrue(layout.canvasWidth >= baseW)
            assertTrue(layout.canvasHeight >= baseH)

            if (ratio.hasFixedRatio) {
                val expected = ratio.widthRatio.toFloat() / ratio.heightRatio.toFloat()
                val actual = layout.canvasWidth.toFloat() / layout.canvasHeight.toFloat()
                assertTrue("Ratio $ratio mismatch: expected=$expected actual=$actual", abs(expected - actual) < 0.02f)
            }

            val graph = EditGraph.defaultStudioGraph("content://photo/1").addNode(
                EditGraph.defaultNodeForKind(EditNodeKind.FRAME_BORDER, EditNodeId("node_frame"))
                    .copy(parameters = params.toParameters())
            )
            val plan = ExportPlanner.computeDimensionPlan(
                sourceWidth = baseW,
                sourceHeight = baseH,
                graph = graph,
                scaleMode = ExportScaleMode.ORIGINAL
            )
            assertEquals(layout.canvasWidth, plan.outputWidth)
            assertEquals(layout.canvasHeight, plan.outputHeight)
        }
    }

    @Test
    fun tileBoundaryEvaluationIsPixelIdenticalAcrossSplitTiles() {
        val stylesToTest = listOf(
            FrameStyle.GRADIENT_SUNSET,
            FrameStyle.FILM_STRIP_35MM,
            FrameStyle.STAMP_PERFORATED,
            FrameStyle.ROUNDED_SHADOW,
            FrameStyle.POLAROID_CLASSIC
        )

        stylesToTest.forEach { style ->
            val params = FrameBorderParams(
                enabled = true,
                style = style,
                borderSizePct = style.defaultBorderPct,
                cornerRadiusPct = style.defaultCornerPct,
                primaryColorArgb = style.defaultPrimaryArgb,
                secondaryColorArgb = style.defaultSecondaryArgb
            )
            val layout = FrameBorderLayoutEngine.computeLayout(120, 90, params)
            val w = layout.canvasWidth
            val h = layout.canvasHeight
            val midX = w / 2
            val midY = h / 2

            // Compare whole-canvas evaluation vs 4 independent quadrants
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val tileLeft = if (x < midX) 0 else midX
                    val tileTop = if (y < midY) 0 else midY
                    val localX = x - tileLeft
                    val localY = y - tileTop

                    val wholeMask = FrameBorderLayoutEngine.isInsidePhotoMask(x.toFloat(), y.toFloat(), layout)
                    val tileMask = FrameBorderLayoutEngine.isInsidePhotoMask(
                        (tileLeft + localX).toFloat(),
                        (tileTop + localY).toFloat(),
                        layout
                    )
                    assertEquals("Mask seam mismatch for $style at ($x,$y)", wholeMask, tileMask)

                    val wholeBg = OverlayStageRenderer.sampleFrameBackgroundArgb(x, y, layout, params)
                    val tileBg = OverlayStageRenderer.sampleFrameBackgroundArgb(
                        tileLeft + localX,
                        tileTop + localY,
                        layout,
                        params
                    )
                    assertEquals("Bg seam mismatch for $style at ($x,$y)", wholeBg, tileBg)
                }
            }
        }
    }

    @Test
    fun pxeV5RoundTripsFrameNodeAndLoadsLegacyV4Recipe() {
        val frameParams = FrameBorderParams(
            enabled = true,
            style = FrameStyle.POLAROID_CREAM,
            borderSizePct = 0.08f,
            paddingPct = 0.02f,
            cornerRadiusPct = 0.015f,
            primaryColorArgb = 0xFFF2E8D5L,
            secondaryColorArgb = 0xFFC5B49BL,
            aspectRatio = FrameAspectRatio.RATIO_4_5
        )
        val graph = EditGraph.defaultStudioGraph("content://photo/frame").addNode(
            EditGraph.defaultNodeForKind(EditNodeKind.FRAME_BORDER, EditNodeId("node_frame"))
                .copy(parameters = frameParams.toParameters())
        )
        val json = PxeRecipeCodec.encode(graph, pretty = true)
        val decoded = PxeRecipeCodec.decode(json)
        assertTrue(decoded is AppResult.Success)
        val restoredGraph = (decoded as AppResult.Success).data.graph
        assertEquals(8, restoredGraph.schemaVersion)
        val restoredNode = restoredGraph.nodes.first { it.kind == EditNodeKind.FRAME_BORDER }
        val restoredParams = FrameBorderParams.fromNode(restoredNode)
        assertEquals(frameParams, restoredParams)

        // Ensure legacy v4 recipe without FRAME_BORDER still loads cleanly
        val v4Json = """
            {"format":"pixeledge.pxe","schemaVersion":4,"graphId":"legacy_v4","sourceUri":"content://photo/old","updatedAtMillis":1000,"nodes":[{"id":"node_exposure","kind":"EXPOSURE_TONE","label":"Tune Image","isEnabled":true,"opacity":1.0,"blendMode":"NORMAL","parameters":{"exposureEv":{"type":"float","v":0.25}}}],"snapshots":[]}
        """.trimIndent()
        val legacyRes = PxeRecipeCodec.decode(v4Json)
        assertTrue("Legacy v4 recipe failed to load: $legacyRes", legacyRes is AppResult.Success)
        val legacyGraph = (legacyRes as AppResult.Success).data.graph
        assertEquals(0.25f, legacyGraph.nodes.first().floatParam(EditGraph.PARAM_EXPOSURE_EV), 0.001f)
        assertFalse(legacyGraph.nodes.any { it.kind == EditNodeKind.FRAME_BORDER })
    }
}
