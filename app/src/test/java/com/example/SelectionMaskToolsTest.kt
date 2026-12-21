package com.example

import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeId
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskShapeKind
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SelectionMaskEngine
import com.example.core.imaging.SubjectSegmentationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionMaskToolsTest {

    @Test
    fun lassoPolygonFillHandlesSquareAndConcaveShapesWithFeather() {
        val square = MaskComponent.Lasso(
            id = "lasso_sq",
            points = listOf(
                MaskBrushPoint(0.2f, 0.2f),
                MaskBrushPoint(0.8f, 0.2f),
                MaskBrushPoint(0.8f, 0.8f),
                MaskBrushPoint(0.2f, 0.8f)
            ),
            feather = 0f
        )
        assertEquals(1f, SelectionMaskEngine.evaluateLassoWeight(square, 0.5f, 0.5f, 1f), 1e-4f)
        assertEquals(0f, SelectionMaskEngine.evaluateLassoWeight(square, 0.1f, 0.5f, 1f), 1e-4f)
        assertEquals(0f, SelectionMaskEngine.evaluateLassoWeight(square, 0.9f, 0.9f, 1f), 1e-4f)

        val lShape = MaskComponent.Lasso(
            id = "lasso_l",
            points = listOf(
                MaskBrushPoint(0.1f, 0.1f),
                MaskBrushPoint(0.9f, 0.1f),
                MaskBrushPoint(0.9f, 0.4f),
                MaskBrushPoint(0.4f, 0.4f),
                MaskBrushPoint(0.4f, 0.9f),
                MaskBrushPoint(0.1f, 0.9f)
            ),
            feather = 0f
        )
        assertEquals(1f, SelectionMaskEngine.evaluateLassoWeight(lShape, 0.25f, 0.25f, 1f), 1e-4f)
        assertEquals(1f, SelectionMaskEngine.evaluateLassoWeight(lShape, 0.25f, 0.75f, 1f), 1e-4f)
        assertEquals(1f, SelectionMaskEngine.evaluateLassoWeight(lShape, 0.75f, 0.25f, 1f), 1e-4f)
        assertEquals(0f, SelectionMaskEngine.evaluateLassoWeight(lShape, 0.70f, 0.70f, 1f), 1e-4f)

        val feathered = square.copy(feather = 0.25f)
        val onEdge = SelectionMaskEngine.evaluateLassoWeight(feathered, 0.2f, 0.5f, 1f)
        val justInside = SelectionMaskEngine.evaluateLassoWeight(feathered, 0.22f, 0.5f, 1f)
        val justOutside = SelectionMaskEngine.evaluateLassoWeight(feathered, 0.18f, 0.5f, 1f)
        assertTrue("Edge alpha should be smooth mid-value, got $onEdge", onEdge in 0.35f..0.65f)
        assertTrue("Inside should exceed edge ($justInside vs $onEdge)", justInside > onEdge)
        assertTrue("Outside should be below edge ($justOutside vs $onEdge)", justOutside < onEdge)

        // Verify ADD / SUB / INT combination with another mask via MaskEngine
        val subBox = MaskComponent.Shape(
            id = "sub_box",
            combineMode = MaskCombineMode.SUBTRACT,
            shapeKind = MaskShapeKind.RECTANGLE,
            centerX = 0.5f,
            centerY = 0.5f,
            halfWidth = 0.15f,
            halfHeight = 0.15f,
            feather = 0f
        )
        val subStack = NodeMaskStack(components = listOf(square, subBox))
        assertEquals(0f, MaskEngine.evaluateStackAt(subStack, 0.5f, 0.5f, 1f), 1e-4f)
        assertEquals(1f, MaskEngine.evaluateStackAt(subStack, 0.28f, 0.5f, 1f), 1e-4f)

        val intStack = NodeMaskStack(
            components = listOf(square, subBox.copy(combineMode = MaskCombineMode.INTERSECT))
        )
        assertEquals(1f, MaskEngine.evaluateStackAt(intStack, 0.5f, 0.5f, 1f), 1e-4f)
        assertEquals(0f, MaskEngine.evaluateStackAt(intStack, 0.28f, 0.5f, 1f), 1e-4f)
    }

    @Test
    fun shapeRasterizationHandlesRectEllipseRotationFeatherAndTiling() {
        val rect = MaskComponent.Shape(
            id = "shape_rect",
            shapeKind = MaskShapeKind.RECTANGLE,
            centerX = 0.5f,
            centerY = 0.5f,
            halfWidth = 0.25f,
            halfHeight = 0.25f,
            rotationDeg = 0f,
            feather = 0f
        )
        assertEquals(1f, SelectionMaskEngine.evaluateShapeWeight(rect, 0.5f, 0.5f, 1f), 1e-4f)
        assertEquals(1f, SelectionMaskEngine.evaluateShapeWeight(rect, 0.72f, 0.72f, 1f), 1e-4f)
        assertEquals(0f, SelectionMaskEngine.evaluateShapeWeight(rect, 0.80f, 0.5f, 1f), 1e-4f)

        val ellipse = rect.copy(shapeKind = MaskShapeKind.ELLIPSE)
        assertEquals(1f, SelectionMaskEngine.evaluateShapeWeight(ellipse, 0.5f, 0.5f, 1f), 1e-4f)
        // Diagonal corner (0.22, 0.22) is inside bounding square (0.25, 0.25) but outside ellipse
        assertEquals(0f, SelectionMaskEngine.evaluateShapeWeight(ellipse, 0.72f, 0.72f, 1f), 1e-4f)

        // Rotated 45° narrow rectangle selects diagonal arm and rejects horizontal arm
        val rotated = MaskComponent.Shape(
            id = "shape_rot",
            shapeKind = MaskShapeKind.RECTANGLE,
            centerX = 0.5f,
            centerY = 0.5f,
            halfWidth = 0.30f,
            halfHeight = 0.06f,
            rotationDeg = 45f,
            feather = 0f
        )
        assertEquals(1f, SelectionMaskEngine.evaluateShapeWeight(rotated, 0.65f, 0.65f, 1f), 1e-4f)
        assertEquals(0f, SelectionMaskEngine.evaluateShapeWeight(rotated, 0.72f, 0.5f, 1f), 1e-4f)

        // Feather transition is strictly monotonic going outward
        val softEllipse = ellipse.copy(feather = 0.5f)
        val aInner = SelectionMaskEngine.evaluateShapeWeight(softEllipse, 0.50f, 0.50f, 1f)
        val aMid = SelectionMaskEngine.evaluateShapeWeight(softEllipse, 0.75f, 0.50f, 1f)
        val aOuter = SelectionMaskEngine.evaluateShapeWeight(softEllipse, 0.92f, 0.50f, 1f)
        assertTrue("Expected monotonic feather falloff: $aInner > $aMid > $aOuter", aInner > aMid && aMid > aOuter)

        // Tile-seamless rasterization: bottom-right tile matches bottom-right quadrant of full frame
        val full = SelectionMaskEngine.rasterizeShapeMask(
            comp = softEllipse,
            width = 64,
            height = 64,
            fullImageAspect = 1f,
            uvLeft = 0f,
            uvTop = 0f,
            uvWidth = 1f,
            uvHeight = 1f
        )
        val tile = SelectionMaskEngine.rasterizeShapeMask(
            comp = softEllipse,
            width = 32,
            height = 32,
            fullImageAspect = 1f,
            uvLeft = 0.5f,
            uvTop = 0.5f,
            uvWidth = 0.5f,
            uvHeight = 0.5f
        )
        for (y in 0 until 32) {
            for (x in 0 until 32) {
                val fullVal = full[(y + 32) * 64 + (x + 32)]
                val tileVal = tile[y * 32 + x]
                assertEquals("Mismatch at tile ($x, $y)", fullVal, tileVal, 1e-4f)
            }
        }
    }

    @Test
    fun magicWandRespectsContiguousModeAndToleranceMonotonicity() {
        val w = 32
        val h = 16
        val rgb = FloatArray(w * h * 3)
        // Left & right halves are identical blue sky; center vertical stripe is a red wall
        for (y in 0 until h) {
            for (x in 0 until w) {
                val o = (y * w + x) * 3
                if (x in 14..17) {
                    rgb[o] = 0.85f
                    rgb[o + 1] = 0.12f
                    rgb[o + 2] = 0.12f
                } else {
                    rgb[o] = 0.18f
                    rgb[o + 1] = 0.45f
                    rgb[o + 2] = 0.88f
                }
            }
        }

        val contig = SelectionMaskEngine.computeMagicWandMask(
            rgb = rgb,
            width = w,
            height = h,
            seedU = 0.15f,
            seedV = 0.5f,
            tolerance = 0.18f,
            contiguous = true
        )
        assertTrue("Left region should be selected", contig.alphaGrid[8 * w + 4] > 0.9f)
        assertEquals("Red wall should NOT be selected", 0f, contig.alphaGrid[8 * w + 15], 1e-4f)
        assertEquals("Right separated region should NOT be selected in contiguous mode", 0f, contig.alphaGrid[8 * w + 26], 1e-4f)

        val global = SelectionMaskEngine.computeMagicWandMask(
            rgb = rgb,
            width = w,
            height = h,
            seedU = 0.15f,
            seedV = 0.5f,
            tolerance = 0.18f,
            contiguous = false
        )
        assertTrue("Left region should be selected", global.alphaGrid[8 * w + 4] > 0.9f)
        assertEquals("Red wall should NOT be selected", 0f, global.alphaGrid[8 * w + 15], 1e-4f)
        assertTrue("Right separated region SHOULD be selected in global mode", global.alphaGrid[8 * w + 26] > 0.9f)

        // Verify compressed matte round-trip
        val decoded = SubjectSegmentationEngine.decodeAlphaB64(contig.alphaB64, w, h)
        assertNotNull("MagicWand alphaB64 should decode cleanly", decoded)
        assertEquals(1f, decoded!![8 * w + 4], 0.02f)
        assertEquals(0f, decoded[8 * w + 26], 0.02f)

        // Tolerance monotonicity on smooth horizontal gradient
        val grad = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val lum = x.toFloat() / (w - 1).toFloat()
                val o = (y * w + x) * 3
                grad[o] = lum
                grad[o + 1] = lum
                grad[o + 2] = lum
            }
        }
        val lowTol = SelectionMaskEngine.computeMagicWandMask(grad, w, h, 0.5f, 0.5f, tolerance = 0.08f, contiguous = true)
        val midTol = SelectionMaskEngine.computeMagicWandMask(grad, w, h, 0.5f, 0.5f, tolerance = 0.30f, contiguous = true)
        val highTol = SelectionMaskEngine.computeMagicWandMask(grad, w, h, 0.5f, 0.5f, tolerance = 0.70f, contiguous = true)
        assertTrue(
            "Expected selection fraction to grow with tolerance: ${lowTol.selectedFraction} < ${midTol.selectedFraction} < ${highTol.selectedFraction}",
            lowTol.selectedFraction < midTol.selectedFraction && midTol.selectedFraction < highTol.selectedFraction
        )
    }

    @Test
    fun pxeRecipeRoundTripsV2SelectionMasksAndLoadsLegacyV1Recipes() {
        val wandAlpha = FloatArray(16 * 16) { idx ->
            val x = idx % 16
            if (x < 8) 1f else 0f
        }
        val wandB64 = SubjectSegmentationEngine.encodeAlphaB64(wandAlpha)

        val lassoComp = MaskComponent.Lasso(
            id = "lasso_1",
            label = "Subject Outline",
            combineMode = MaskCombineMode.ADD,
            feather = 0.12f,
            isPolygonMode = true,
            points = listOf(
                MaskBrushPoint(0.15f, 0.20f),
                MaskBrushPoint(0.65f, 0.18f),
                MaskBrushPoint(0.70f, 0.80f),
                MaskBrushPoint(0.20f, 0.75f)
            )
        )
        val shapeComp = MaskComponent.Shape(
            id = "shape_1",
            label = "Spotlight",
            combineMode = MaskCombineMode.INTERSECT,
            shapeKind = MaskShapeKind.ELLIPSE,
            centerX = 0.48f,
            centerY = 0.52f,
            halfWidth = 0.30f,
            halfHeight = 0.22f,
            rotationDeg = 27.5f,
            feather = 0.18f,
            cornerRadius = 0.2f
        )
        val wandComp = MaskComponent.MagicWand(
            id = "wand_1",
            label = "Sky Wand",
            combineMode = MaskCombineMode.SUBTRACT,
            inverted = true,
            opacity = 0.85f,
            seedX = 0.33f,
            seedY = 0.22f,
            tolerance = 0.24f,
            contiguous = false,
            feather = 0.05f,
            maskWidth = 16,
            maskHeight = 16,
            alphaB64 = wandB64
        )

        val targetNodeId = EditNodeId("node_exposure")
        val stack = NodeMaskStack(components = listOf(lassoComp, shapeComp, wandComp))
        val graph = EditGraph.defaultStudioGraph("content://media/test/42")
            .setNodeMaskStack(targetNodeId, stack)

        val encoded = PxeRecipeCodec.encode(graph, pretty = true)
        val decodedRes = PxeRecipeCodec.decode(encoded)
        assertTrue("Expected v2 decode success, got $decodedRes", decodedRes is AppResult.Success)

        val doc = (decodedRes as AppResult.Success).data
        assertEquals(3, doc.schemaVersion)
        assertEquals(EditGraph.CURRENT_SCHEMA_VERSION, doc.schemaVersion)

        val decodedStack = doc.graph.findNode(targetNodeId)!!.effectiveMaskStack()!!
        assertEquals(3, decodedStack.components.size)

        val dLasso = decodedStack.components[0] as MaskComponent.Lasso
        assertEquals("Subject Outline", dLasso.label)
        assertTrue(dLasso.isPolygonMode)
        assertEquals(4, dLasso.points.size)
        assertEquals(0.12f, dLasso.feather, 1e-4f)

        val dShape = decodedStack.components[1] as MaskComponent.Shape
        assertEquals(MaskShapeKind.ELLIPSE, dShape.shapeKind)
        assertEquals(MaskCombineMode.INTERSECT, dShape.combineMode)
        assertEquals(27.5f, dShape.rotationDeg, 1e-3f)
        assertEquals(0.30f, dShape.halfWidth, 1e-4f)

        val dWand = decodedStack.components[2] as MaskComponent.MagicWand
        assertEquals(MaskCombineMode.SUBTRACT, dWand.combineMode)
        assertTrue(dWand.inverted)
        assertFalse(dWand.contiguous)
        assertEquals(0.24f, dWand.tolerance, 1e-4f)
        assertEquals(0.85f, dWand.opacity, 1e-4f)
        val dMatte = dWand.decodedAlphaOrNull()
        assertNotNull(dMatte)
        assertEquals(1f, dMatte!![2], 0.02f)
        assertEquals(0f, dMatte[12], 0.02f)

        // Legacy v1 recipe backward compatibility
        val legacyV1Json = """
            {
              "format": "pixeledge.pxe",
              "schemaVersion": 1,
              "sourceUri": "content://media/legacy/1",
              "nodes": [
                {
                  "id": "node_exposure",
                  "kind": "EXPOSURE_TONE",
                  "label": "Exposure",
                  "isEnabled": true,
                  "opacity": 1.0,
                  "blendMode": "NORMAL",
                  "parameters": {
                    "exposureEv": { "type": "float", "v": -0.5 }
                  },
                  "maskStack": {
                    "inverted": false,
                    "opacity": 1.0,
                    "components": [
                      {
                        "type": "radial",
                        "id": "rad_legacy",
                        "label": "Legacy Radial",
                        "isEnabled": true,
                        "combineMode": "ADD",
                        "inverted": false,
                        "opacity": 0.9,
                        "centerX": 0.5,
                        "centerY": 0.5,
                        "radiusX": 0.35,
                        "radiusY": 0.25,
                        "rotationDeg": 0.0,
                        "feather": 0.5
                      }
                    ]
                  }
                }
              ],
              "snapshots": []
            }
        """.trimIndent()
        val legacyRes = PxeRecipeCodec.decode(legacyV1Json)
        assertTrue("Expected legacy v1 decode success, got $legacyRes", legacyRes is AppResult.Success)
        val legacyDoc = (legacyRes as AppResult.Success).data
        assertEquals(1, legacyDoc.schemaVersion)
        val legacyComp = legacyDoc.graph.findNode(targetNodeId)!!.effectiveMaskStack()!!.components.single()
        assertTrue(legacyComp is MaskComponent.RadialGradient)
        assertEquals("Legacy Radial", legacyComp.label)
    }
}
