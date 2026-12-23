package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.HdrScapeCatalog
import com.example.core.imaging.HdrScapeEngine
import com.example.core.imaging.HdrScapeParams
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Phase1HdrScapeTest {

    @Test
    fun identityAtZeroStrengthEvenForHdrHighlightsAboveOne() {
        val style = HdrScapeCatalog.styleById("hdr_strong")
        val zeroParams = HdrScapeParams(styleId = style.id, strength = 0f, brightness = 0f, saturation = 0f)
        assertTrue(zeroParams.isNeutral())

        val hdrPixels = listOf(
            floatArrayOf(0f, 0f, 0f),
            floatArrayOf(0.18f, 0.22f, 0.14f),
            floatArrayOf(0.8f, 0.55f, 0.42f),
            floatArrayOf(1.6f, 2.1f, 1.35f)
        )
        hdrPixels.forEach { rgb ->
            val out = HdrScapeEngine.applyPixelReference(
                rgb = rgb,
                fineBaseLinLuma = 0.25f,
                medBaseLinLuma = 0.35f,
                coarseBaseLinLuma = 0.45f,
                style = style,
                params = zeroParams
            )
            assertEquals(rgb[0], out[0], 0f)
            assertEquals(rgb[1], out[1], 0f)
            assertEquals(rgb[2], out[2], 0f)
        }
    }

    @Test
    fun monotonicToneBehaviourOnSyntheticGradientAndPreservesHdrHeadroom() {
        val style = HdrScapeCatalog.styleById("hdr_strong")
        val params = HdrScapeParams(styleId = style.id, strength = 0.85f)

        var prev = -1f
        for (i in 0..40) {
            val v = i * 0.05f // 0.0 .. 2.0 (includes HDR > 1.0)
            val out = HdrScapeEngine.applyPixelReference(
                rgb = floatArrayOf(v, v, v),
                fineBaseLinLuma = v,
                medBaseLinLuma = v,
                coarseBaseLinLuma = v,
                style = style,
                params = params
            )[0]
            assertTrue("Expected monotonic output at v=$v (prev=$prev, out=$out)", out >= prev - 1e-5f)
            prev = out
        }
        // Highlight above 1.0 remains > 1.0 in the linear pipeline
        val hiOut = HdrScapeEngine.applyPixelReference(
            rgb = floatArrayOf(2.0f, 2.0f, 2.0f),
            fineBaseLinLuma = 2.0f,
            medBaseLinLuma = 2.0f,
            coarseBaseLinLuma = 2.0f,
            style = style,
            params = params
        )[0]
        assertTrue("Expected HDR highlight > 1.0 to stay above 1.0, got $hiOut", hiOut > 1.0f)
    }

    @Test
    fun stepEdgeHasNoExcessiveHaloOvershoot() {
        val style = HdrScapeCatalog.styleById("hdr_strong")
        val params = HdrScapeParams(styleId = style.id, strength = 1.0f)
        val w = 32
        val h = 16
        val img = FloatArray(w * h) { idx ->
            val x = idx % w
            if (x < w / 2) 0.12f else 0.88f
        }
        val out = HdrScapeEngine.evalTileReference(img, w, h, 0, 0, w, h, style, params)

        // Compare edge pixels against far interior pixels of the same half (halo overshoot check)
        val farDark = out[8 * w + 1]
        val edgeDark = out[8 * w + (w / 2 - 1)]
        val farBright = out[8 * w + (w - 2)]
        val edgeBright = out[8 * w + (w / 2)]

        val stepAmp = abs(farBright - farDark).coerceAtLeast(0.1f)
        val darkUndershoot = (farDark - edgeDark) / stepAmp
        val brightOvershoot = (edgeBright - farBright) / stepAmp
        assertTrue("Dark-side halo undershoot too large: $darkUndershoot", darkUndershoot < 0.18f)
        assertTrue("Bright-side halo overshoot too large: $brightOvershoot", brightOvershoot < 0.18f)
    }

    @Test
    fun peopleStyleProtectsSkinTonesMoreThanStrongStyle() {
        val people = HdrScapeCatalog.styleById("hdr_people")
        val strong = HdrScapeCatalog.styleById("hdr_strong")
        val skinRgb = floatArrayOf(0.55f, 0.34f, 0.24f)
        assertTrue(HdrScapeEngine.skinLikelihood(skinRgb[0], skinRgb[1], skinRgb[2]) > 0.5f)

        val pOut = HdrScapeEngine.applyPixelReference(
            rgb = skinRgb,
            fineBaseLinLuma = 0.28f,
            medBaseLinLuma = 0.24f,
            coarseBaseLinLuma = 0.24f,
            style = people,
            params = HdrScapeParams(people.id, strength = 0.85f)
        )
        val sOut = HdrScapeEngine.applyPixelReference(
            rgb = skinRgb,
            fineBaseLinLuma = 0.28f,
            medBaseLinLuma = 0.24f,
            coarseBaseLinLuma = 0.24f,
            style = strong,
            params = HdrScapeParams(strong.id, strength = 0.85f)
        )
        val pDelta = abs(pOut[0] - skinRgb[0])
        val sDelta = abs(sOut[0] - skinRgb[0])
        assertTrue("People style should be gentler on skin ($pDelta vs $sDelta)", pDelta < sDelta)
    }

    @Test
    fun tileBoundaryOutputMatchesFullImageExactly() {
        val style = HdrScapeCatalog.styleById("hdr_fine")
        val params = HdrScapeParams(style.id, strength = 0.8f, brightness = 0.1f, saturation = 0.15f)
        val w = 24
        val h = 24
        val img = FloatArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            (0.15f + 0.6f * (x.toFloat() / w) + 0.15f * ((x * 7 + y * 3) % 5) / 5f).coerceIn(0.01f, 1.4f)
        }
        val full = HdrScapeEngine.evalTileReference(img, w, h, 0, 0, w, h, style, params)
        val left = HdrScapeEngine.evalTileReference(img, w, h, 0, 0, 12, h, style, params)
        val right = HdrScapeEngine.evalTileReference(img, w, h, 12, 0, 12, h, style, params)

        for (y in 0 until h) {
            for (x in 0 until 12) {
                assertEquals(full[y * w + x], left[y * 12 + x], 1e-6f)
                assertEquals(full[y * w + (12 + x)], right[y * 12 + x], 1e-6f)
            }
        }
    }

    @Test
    fun hdrScapeSupportsMasksLayersRecipeV7RoundTripAndLoadsV1ToV6() {
        assertEquals(8, EditGraph.CURRENT_SCHEMA_VERSION)
        assertFalse(EditLayer.isGlobalOnly(EditNodeKind.HDR_SCAPE))

        val baseNode = EditGraph.defaultNodeForKind(EditNodeKind.HDR_SCAPE, EditNodeId("hdr_1")).copy(
            parameters = HdrScapeParams("hdr_people", strength = 0.72f, brightness = 0.12f, saturation = -0.08f).toNodeParameters(),
            maskStack = NodeMaskStack(
                components = listOf(
                    MaskComponent.RadialGradient(
                        id = "m_hdr",
                        label = "Radial",
                        isEnabled = true,
                        combineMode = MaskCombineMode.ADD,
                        centerX = 0.5f,
                        centerY = 0.5f,
                        radiusX = 0.4f,
                        radiusY = 0.4f
                    )
                )
            )
        )
        val graph = EditGraph.defaultStudioGraph("content://photo/1").copy(nodes = listOf(baseNode))
        val compiled = EditGraphGpuBridge.compile(graph, showBeforeOriginal = false, dirtyTracker = EditGraphDirtyTracker())
        val gpuNode = compiled.activeNodes.firstOrNull { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_HDR_SCAPE }
        assertNotNull(gpuNode)
        assertTrue(gpuNode!!.mask.maskType != 0 || gpuNode.mask.hasMaskStack)

        val encoded = PxeRecipeCodec.encode(graph)
        assertTrue(encoded.contains("\"schemaVersion\":8") || encoded.contains("\"schemaVersion\": 8"))
        val decoded = PxeRecipeCodec.decode(encoded)
        assertTrue(decoded is AppResult.Success)
        val restored = (decoded as AppResult.Success).data.graph.nodes.first()
        assertEquals(EditNodeKind.HDR_SCAPE, restored.kind)
        assertEquals(0.72f, HdrScapeParams.fromNode(restored).strength, 1e-4f)
        assertEquals("hdr_people", HdrScapeParams.fromNode(restored).styleId)

        // Verify legacy v1..v6 recipes still load unchanged
        val legacyBase = PxeRecipeCodec.encode(EditGraph.defaultStudioGraph("content://legacy/1"))
        for (v in 1..6) {
            val legacyJson = legacyBase
                .replace("\"schemaVersion\":8", "\"schemaVersion\":$v")
                .replace("\"schemaVersion\": 8", "\"schemaVersion\": $v")
            val res = PxeRecipeCodec.decode(legacyJson)
            assertTrue("Expected schema v$v to load", res is AppResult.Success)
            assertEquals(v, (res as AppResult.Success).data.schemaVersion)
        }
    }
}
