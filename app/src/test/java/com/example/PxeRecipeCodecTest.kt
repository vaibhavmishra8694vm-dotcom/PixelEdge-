package com.example

import com.example.core.common.AppResult
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.EditSnapshot
import com.example.core.graph.MaskReference
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PxeRecipeCodecTest {

    @Test
    fun pxeRecipeRoundTripPreservesAllNodeTypesParamsMasksAndSnapshots() {
        val sourceUri = "content://media/external/images/media/500?name=\"Sunset\\RAW\""
        val customNode = EditNode(
            id = EditNodeId("node_curve_1"),
            kind = EditNodeKind.CURVE,
            label = "Film \"S\" Curve",
            isEnabled = true,
            opacity = 0.72f,
            blendMode = BlendMode.LUMINOSITY,
            maskRef = MaskReference(maskId = "subject_mask_01", inverted = true, featherPx = 14.5f),
            parameters = mapOf(
                "points" to NodeParamValue.FloatListValue(listOf(0f, 0.22f, 0.55f, 0.85f, 1f)),
                "channel" to NodeParamValue.IntValue(3),
                "monotone" to NodeParamValue.BoolValue(true),
                "presetName" to NodeParamValue.StringValue("Kodak\\Portra 400")
            )
        )

        val graph = EditGraph.defaultStudioGraph(sourceUri)
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(-0.65f))
            .toggleNodeEnabled(EditNodeId("node_vignette"))
            .addNode(customNode)

        val snapshot = EditSnapshot(
            id = "snap-001",
            name = "Moody Evening",
            createdAtMillis = 1_750_000_000_000L,
            graph = graph
        )

        for (pretty in listOf(true, false)) {
            val encoded = PxeRecipeCodec.encode(graph, listOf(snapshot), pretty = pretty)
            val decodedResult = PxeRecipeCodec.decode(encoded)
            assertTrue("Expected decode success (pretty=$pretty), got $decodedResult", decodedResult is AppResult.Success)

            val doc = (decodedResult as AppResult.Success).data
            assertEquals(EditGraph.CURRENT_SCHEMA_VERSION, doc.schemaVersion)
            assertEquals(sourceUri, doc.graph.sourceUri)
            assertEquals(graph.nodes.size, doc.graph.nodes.size)
            assertEquals(false, doc.graph.findNode(EditNodeId("node_vignette"))!!.isEnabled)
            assertEquals(
                -0.65f,
                doc.graph.findNode(EditNodeId("node_exposure"))!!.floatParam(EditGraph.PARAM_EXPOSURE_EV),
                1e-5f
            )

            val decodedCurve = doc.graph.findNode(EditNodeId("node_curve_1"))!!
            assertEquals("Film \"S\" Curve", decodedCurve.label)
            assertEquals(0.72f, decodedCurve.opacity, 1e-5f)
            assertEquals(BlendMode.LUMINOSITY, decodedCurve.blendMode)
            assertEquals("subject_mask_01", decodedCurve.maskRef!!.maskId)
            assertTrue(decodedCurve.maskRef!!.inverted)
            assertEquals(14.5f, decodedCurve.maskRef!!.featherPx, 1e-5f)
            assertEquals(3, decodedCurve.intParam("channel"))
            assertTrue(decodedCurve.boolParam("monotone"))
            assertEquals("Kodak\\Portra 400", decodedCurve.stringParam("presetName"))
            val pts = (decodedCurve.parameters["points"] as NodeParamValue.FloatListValue).values
            assertEquals(listOf(0f, 0.22f, 0.55f, 0.85f, 1f), pts)

            assertEquals(1, doc.snapshots.size)
            assertEquals("snap-001", doc.snapshots.first().id)
            assertEquals("Moody Evening", doc.snapshots.first().name)
            assertEquals(graph.nodes.size, doc.snapshots.first().graph.nodes.size)
        }
    }

    @Test
    fun pxeRecipeDecoderRejectsMalformedAndCorruptedInputsCleanly() {
        val badInputs = listOf(
            "",
            "   ",
            "{not valid json",
            "[1, 2, 3]",
            """{"format":"other.app","schemaVersion":1,"sourceUri":"x","nodes":[]}""",
            """{"format":"pixeledge.pxe","schemaVersion":99,"sourceUri":"x","nodes":[]}""",
            """{"format":"pixeledge.pxe","schemaVersion":0,"sourceUri":"x","nodes":[]}""",
            """{"format":"pixeledge.pxe","schemaVersion":1,"sourceUri":"x"}""",
            """{"format":"pixeledge.pxe","schemaVersion":1,"sourceUri":"x","nodes":[{"id":"n1","kind":"NON_EXISTENT","isEnabled":true,"opacity":1.0}]}""",
            """{"format":"pixeledge.pxe","schemaVersion":1,"sourceUri":"x","nodes":[{"id":"n1","kind":"EXPOSURE_TONE","isEnabled":"yes","opacity":1.0}]}""",
            """{"format":"pixeledge.pxe","schemaVersion":1,"sourceUri":"x","nodes":[{"id":"n1","kind":"EXPOSURE_TONE","isEnabled":true,"opacity":1.0,"parameters":{"p":{"type":"float","v":"NaN"}}}]}""",
            """{"format":"pixeledge.pxe","schemaVersion":1,"sourceUri":"x","nodes":[],"snapshots":[{"id":"","name":"bad"}]}"""
        )

        for (bad in badInputs) {
            val result = PxeRecipeCodec.decode(bad)
            assertTrue("Expected AppResult.Error for malformed input: $bad", result is AppResult.Error)
        }
    }
}
