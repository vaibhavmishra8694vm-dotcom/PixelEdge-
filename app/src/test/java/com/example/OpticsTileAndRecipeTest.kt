package com.example

import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.OpticalAndDenoiseEngine
import com.example.core.imaging.VignetteOpticsParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class OpticsTileAndRecipeTest {

    @Test
    fun `tiled distortion and vignetting match single pass across tile boundaries`() {
        val width = 64
        val height = 48
        val aspect = width.toFloat() / height.toFloat()
        val geomPayload = GeometryTransformEngine.compileForGpu(
            params = GeometryTransformParams(lensDistortion = 0.45f, autoCropFraming = true),
            inputWidth = width,
            inputHeight = height,
            applyCropWindow = true
        )
        val vigParams = VignetteOpticsParams(amount = 0.35f, midpoint = 0.45f, roundness = 0.5f, feather = 0.65f)

        fun evalSinglePass(x: Int, y: Int): Float {
            val uFull = (x + 0.5f) / width
            val vFull = (y + 0.5f) / height
            val mapped = GeometryTransformEngine.mapOutputUvToInputUv(uFull, vFull, geomPayload) ?: return 0f
            val mask = OpticalAndDenoiseEngine.computeVignetteMask(uFull, vFull, aspect, vigParams)
            val gain = 2.0.pow((vigParams.amount * 1.85f * mask).toDouble()).toFloat()
            val syntheticSample = mapped.first * 0.6f + mapped.second * 0.4f
            return syntheticSample * gain
        }

        // Evaluate the exact same image split into 4 tiles (2x2) with uTileUvWindow mapping
        val tileW = width / 2
        val tileH = height / 2
        for (ty in 0..1) {
            for (tx in 0..1) {
                val x0 = tx * tileW
                val y0 = ty * tileH
                val winLeft = x0.toFloat() / width
                val winTop = y0.toFloat() / height
                val winW = tileW.toFloat() / width
                val winH = tileH.toFloat() / height
                for (ly in 0 until tileH) {
                    for (lx in 0 until tileW) {
                        val uLocal = (lx + 0.5f) / tileW
                        val vLocal = (ly + 0.5f) / tileH
                        val uFull = winLeft + uLocal * winW
                        val vFull = winTop + vLocal * winH
                        val mapped = GeometryTransformEngine.mapOutputUvToInputUv(uFull, vFull, geomPayload)
                        val tiledVal = if (mapped == null) {
                            0f
                        } else {
                            val mask = OpticalAndDenoiseEngine.computeVignetteMask(uFull, vFull, aspect, vigParams)
                            val gain = 2.0.pow((vigParams.amount * 1.85f * mask).toDouble()).toFloat()
                            (mapped.first * 0.6f + mapped.second * 0.4f) * gain
                        }
                        val singleVal = evalSinglePass(x0 + lx, y0 + ly)
                        assertEquals(
                            "Mismatch at pixel (${x0 + lx}, ${y0 + ly})",
                            singleVal,
                            tiledVal,
                            1e-5f
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `pxe v3 recipe round-trips optics auto and profile flags`() {
        val base = EditGraph.defaultStudioGraph("content://sample/raw.dng")
        val opticsNode = EditGraph.defaultNodeForKind(
            EditNodeKind.CHROMATIC_ABERRATION,
            EditNodeId("node_optics")
        ).copy(
            parameters = mapOf(
                EditGraph.PARAM_CA_RED_CYAN to NodeParamValue.FloatValue(0.24f),
                EditGraph.PARAM_CA_BLUE_YELLOW to NodeParamValue.FloatValue(-0.18f),
                EditGraph.PARAM_CA_DEFRINGE to NodeParamValue.FloatValue(0.42f),
                EditGraph.PARAM_CA_AUTO_ENABLED to NodeParamValue.BoolValue(true),
                EditGraph.PARAM_OPTICS_PROFILE_ENABLED to NodeParamValue.BoolValue(true)
            )
        )
        val graph = base.addNode(opticsNode)
        val json = PxeRecipeCodec.encode(graph, emptyList(), pretty = false)
        assertTrue("Expected schemaVersion:5 in encoded JSON: $json", json.contains("\"schemaVersion\":5"))

        val decoded = PxeRecipeCodec.decode(json)
        assertTrue("Expected decode success, got $decoded", decoded is AppResult.Success)
        val loadedNode = (decoded as AppResult.Success).data.graph.findNode(EditNodeId("node_optics"))
        assertNotNull(loadedNode)
        loadedNode!!
        assertEquals(true, loadedNode.boolParam(EditGraph.PARAM_CA_AUTO_ENABLED, false))
        assertEquals(true, loadedNode.boolParam(EditGraph.PARAM_OPTICS_PROFILE_ENABLED, false))
        assertEquals(0.24f, loadedNode.floatParam(EditGraph.PARAM_CA_RED_CYAN, 0f), 1e-4f)
        assertEquals(-0.18f, loadedNode.floatParam(EditGraph.PARAM_CA_BLUE_YELLOW, 0f), 1e-4f)
        assertEquals(0.42f, loadedNode.floatParam(EditGraph.PARAM_CA_DEFRINGE, 0f), 1e-4f)
    }

    @Test
    fun `legacy v1 and v2 pxe recipes still decode cleanly with safe Optics defaults`() {
        val legacyCaNode = EditGraph.defaultNodeForKind(
            EditNodeKind.CHROMATIC_ABERRATION,
            EditNodeId("node_ca")
        ).copy(
            parameters = mapOf(
                EditGraph.PARAM_CA_RED_CYAN to NodeParamValue.FloatValue(0.15f),
                EditGraph.PARAM_CA_BLUE_YELLOW to NodeParamValue.FloatValue(-0.10f),
                EditGraph.PARAM_CA_DEFRINGE to NodeParamValue.FloatValue(0.30f)
            )
        )
        val encodedV4 = PxeRecipeCodec.encode(
            EditGraph.defaultStudioGraph("content://legacy/1.jpg").addNode(legacyCaNode),
            emptyList(),
            pretty = false
        )
        val legacyV1 = encodedV4.replace("\"schemaVersion\":5", "\"schemaVersion\":1")
        val legacyV2 = encodedV4.replace("\"schemaVersion\":5", "\"schemaVersion\":2")
        val legacyV3 = encodedV4.replace("\"schemaVersion\":5", "\"schemaVersion\":3")
        val legacyV4 = encodedV4.replace("\"schemaVersion\":5", "\"schemaVersion\":4")

        for (raw in listOf(legacyV1, legacyV2, legacyV3, legacyV4)) {
            val res = PxeRecipeCodec.decode(raw)
            assertTrue("Expected legacy recipe to load, got $res", res is AppResult.Success)
            val node = (res as AppResult.Success).data.graph.findNode(EditNodeId("node_ca"))
            assertNotNull(node)
            node!!
            assertEquals(false, node.boolParam(EditGraph.PARAM_CA_AUTO_ENABLED, false))
            assertEquals(false, node.boolParam(EditGraph.PARAM_OPTICS_PROFILE_ENABLED, false))
            assertEquals(0.15f, node.floatParam(EditGraph.PARAM_CA_RED_CYAN, 0f), 1e-4f)
        }
    }
}
