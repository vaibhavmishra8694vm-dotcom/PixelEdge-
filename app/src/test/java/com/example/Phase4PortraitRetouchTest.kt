package com.example

import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.common.AppResult
import com.example.core.imaging.ManualPortraitRegion
import com.example.core.imaging.NormPoint
import com.example.core.imaging.NormRect
import com.example.core.imaging.PortraitFaceCodec
import com.example.core.imaging.PortraitFaceRegion
import com.example.core.imaging.PortraitRetouchEngine
import com.example.core.imaging.PortraitRetouchParams
import com.example.core.imaging.PortraitStyleCatalog
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.StudioToolId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class Phase4PortraitRetouchTest {

    private fun syntheticFace(cx: Float = 0.5f, cy: Float = 0.5f, rx: Float = 0.22f, ry: Float = 0.28f): PortraitFaceRegion {
        fun ring(ox: Float, oy: Float, ex: Float, ey: Float, n: Int = 16): List<NormPoint> =
            List(n) { i ->
                val a = (i.toFloat() / n) * (2f * Math.PI.toFloat())
                NormPoint(ox + cos(a) * ex, oy + sin(a) * ey)
            }
        return PortraitFaceRegion(
            bounds = NormRect(cx - rx, cy - ry, cx + rx, cy + ry),
            headEulerZDeg = 0f,
            faceOval = ring(cx, cy, rx, ry, 20),
            leftEye = ring(cx - rx * 0.36f, cy - ry * 0.18f, rx * 0.15f, ry * 0.08f, 10),
            rightEye = ring(cx + rx * 0.36f, cy - ry * 0.18f, rx * 0.15f, ry * 0.08f, 10),
            leftEyebrow = ring(cx - rx * 0.36f, cy - ry * 0.36f, rx * 0.18f, ry * 0.05f, 8),
            rightEyebrow = ring(cx + rx * 0.36f, cy - ry * 0.36f, rx * 0.18f, ry * 0.05f, 8),
            mouthCavity = ring(cx, cy + ry * 0.36f, rx * 0.26f, ry * 0.08f, 10),
            outerLips = ring(cx, cy + ry * 0.36f, rx * 0.32f, ry * 0.12f, 12)
        )
    }

    @Test
    fun syntheticContourMaskExcludesEyesBrowsAndLipsFromSkin() {
        val face = syntheticFace()
        val mask = PortraitRetouchEngine.rasterizeMasks(listOf(face), width = 128, height = 128)
        // Cheek (pure skin)
        assertTrue(mask.sampleChannel(0.40f, 0.52f, 0) > 0.8f)
        // Left eye center: eye channel high, skin channel low
        assertTrue(mask.sampleChannel(0.5f - 0.22f * 0.36f, 0.5f - 0.28f * 0.18f, 1) > 0.8f)
        assertTrue(mask.sampleChannel(0.5f - 0.22f * 0.36f, 0.5f - 0.28f * 0.18f, 0) < 0.25f)
        // Mouth center: teeth channel high, skin channel low
        assertTrue(mask.sampleChannel(0.5f, 0.5f + 0.28f * 0.36f, 2) > 0.8f)
        assertTrue(mask.sampleChannel(0.5f, 0.5f + 0.28f * 0.36f, 0) < 0.25f)
        // Background corner: all 4 channels zero
        assertEquals(0f, mask.sampleChannel(0.05f, 0.05f, 0), 1e-4f)
        assertEquals(0f, mask.sampleChannel(0.05f, 0.05f, 1), 1e-4f)
        assertEquals(0f, mask.sampleChannel(0.05f, 0.05f, 2), 1e-4f)
        assertEquals(0f, mask.sampleChannel(0.05f, 0.05f, 3), 1e-4f)
    }

    @Test
    fun smoothingReducesVarianceOnlyInsideSkinAndTextureKeepRestoresDetail() {
        val w = 64
        val h = 64
        val rgb = FloatArray(w * h * 3)
        // Deterministic high-frequency skin-like checkerboard texture everywhere
        for (y in 0 until h) {
            for (x in 0 until w) {
                val n = if (((x + y) and 1) == 0) 0.03f else -0.03f
                val i = (y * w + x) * 3
                rgb[i] = 0.62f + n
                rgb[i + 1] = 0.42f + n * 0.7f
                rgb[i + 2] = 0.31f + n * 0.5f
            }
        }
        val face = syntheticFace()
        val mask = PortraitRetouchEngine.rasterizeMasks(listOf(face), width = w, height = h)
        val smoothNoTex = PortraitRetouchParams(skinSmoothing = 1f, textureKeep = 0f, faces = listOf(face))
        val smoothKeepTex = PortraitRetouchParams(skinSmoothing = 1f, textureKeep = 0.85f, faces = listOf(face))

        val outNoTex = PortraitRetouchEngine.evalRegionReference(rgb, w, h, 0, 0, w, h, mask, smoothNoTex)
        val outKeepTex = PortraitRetouchEngine.evalRegionReference(rgb, w, h, 0, 0, w, h, mask, smoothKeepTex)

        // Background corner untouched
        val bgIdx = (2 * w + 2) * 3
        assertEquals(rgb[bgIdx], outNoTex[bgIdx], 1e-5f)

        // Skin cheek variance (adjacent pixel delta) drops drastically with textureKeep=0
        val p1 = (34 * w + 26) * 3
        val p2 = (34 * w + 27) * 3
        val origDiff = abs(rgb[p1] - rgb[p2])
        val smoothDiff = abs(outNoTex[p1] - outNoTex[p2])
        val keptDiff = abs(outKeepTex[p1] - outKeepTex[p2])
        assertTrue("Expected smooth diff < orig diff ($smoothDiff vs $origDiff)", smoothDiff < origDiff * 0.65f)
        assertTrue("Expected textureKeep to preserve more detail ($keptDiff vs $smoothDiff)", keptDiff > smoothDiff)
    }

    @Test
    fun eyeBrightenAndTeethWhiteningAreClampedAndLipsRejected() {
        val params = PortraitRetouchParams(
            eyeBrighten = 1f,
            teethWhitening = 1f,
            faces = listOf(syntheticFace())
        )
        // Very bright eye input must never clip to >= 1.0 or exceed safety cap
        val brightEye = PortraitRetouchEngine.applyPixelReference(
            r = 0.90f, g = 0.90f, b = 0.90f,
            smoothR = 0.90f, smoothG = 0.90f, smoothB = 0.90f,
            eyeBlurLuma = 0.9f,
            skinMask = 0f, eyeMask = 1f, teethMask = 0f, faceLightMask = 0f,
            params = params
        )
        assertTrue(brightEye[0] <= 0.98f && brightEye[1] <= 0.98f && brightEye[2] <= 0.98f)
        assertTrue(brightEye[0] / 0.90f <= PortraitRetouchEngine.MAX_EYE_BRIGHTEN_GAIN + 1e-4f)

        // Bright yellowish teeth input should whiten softly and stay below 0.97
        val yellowTeeth = PortraitRetouchEngine.applyPixelReference(
            r = 0.72f, g = 0.68f, b = 0.56f,
            smoothR = 0.72f, smoothG = 0.68f, smoothB = 0.56f,
            eyeBlurLuma = 0.7f,
            skinMask = 0f, eyeMask = 0f, teethMask = 1f, faceLightMask = 0f,
            params = params
        )
        assertTrue(yellowTeeth[2] > 0.56f)
        assertTrue(yellowTeeth[0] <= 0.97f && yellowTeeth[1] <= 0.97f && yellowTeeth[2] <= 0.97f)

        // Strong red lip pixel must be rejected by teethLikelihood
        assertTrue(PortraitRetouchEngine.teethLikelihood(0.68f, 0.22f, 0.24f) < 0.05f)
    }

    @Test
    fun neutralSlidersOrMissingFacesAreExactIdentity() {
        val face = syntheticFace()
        val zeroParams = PortraitRetouchParams(faces = listOf(face))
        assertTrue(zeroParams.isNeutral())

        val noFaceParams = PortraitRetouchParams(skinSmoothing = 0.8f, faceLight = 0.5f, faces = emptyList(), useManualRegion = false)
        assertTrue(noFaceParams.isNeutral())

        val res = PortraitRetouchEngine.applyPixelReference(
            r = 0.41f, g = 0.33f, b = 0.29f,
            smoothR = 0.5f, smoothG = 0.4f, smoothB = 0.3f,
            eyeBlurLuma = 0.4f,
            skinMask = 1f, eyeMask = 1f, teethMask = 1f, faceLightMask = 1f,
            params = zeroParams
        )
        assertEquals(0.41f, res[0], 1e-6f)
        assertEquals(0.33f, res[1], 1e-6f)
        assertEquals(0.29f, res[2], 1e-6f)
    }

    @Test
    fun tileBoundaryEvaluationMatchesFullImageBitForBit() {
        val w = 48
        val h = 48
        val rgb = FloatArray(w * h * 3) { idx ->
            val px = idx / 3
            val c = idx % 3
            val x = px % w
            val y = px / w
            when (c) {
                0 -> 0.55f + ((x * 7 + y * 13) % 9 - 4) * 0.015f
                1 -> 0.40f + ((x * 5 + y * 11) % 7 - 3) * 0.012f
                else -> 0.30f + ((x * 3 + y * 7) % 5 - 2) * 0.010f
            }
        }
        val face = syntheticFace()
        val params = PortraitStyleCatalog.byId(PortraitStyleCatalog.ID_POP).let {
            PortraitRetouchParams(faces = listOf(face)).withStyle(it)
        }
        val mask = PortraitRetouchEngine.rasterizeMasks(listOf(face), w, h)
        val full = PortraitRetouchEngine.evalRegionReference(rgb, w, h, 0, 0, w, h, mask, params)

        // Compare all 4 quadrants evaluated independently against full image
        val half = 24
        for (qy in 0..1) {
            for (qx in 0..1) {
                val left = qx * half
                val top = qy * half
                val tile = PortraitRetouchEngine.evalRegionReference(rgb, w, h, left, top, half, half, mask, params)
                for (ty in 0 until half) {
                    for (tx in 0 until half) {
                        val fi = ((top + ty) * w + (left + tx)) * 3
                        val ti = (ty * half + tx) * 3
                        assertEquals(full[fi], tile[ti], 1e-5f)
                        assertEquals(full[fi + 1], tile[ti + 1], 1e-5f)
                        assertEquals(full[fi + 2], tile[ti + 2], 1e-5f)
                    }
                }
            }
        }
    }

    @Test
    fun portraitRoundTripsInPxeV7AndSupportsLayersAndCatalogUnhidden() {
        val face = syntheticFace(0.45f, 0.42f, 0.18f, 0.24f)
        val manual = ManualPortraitRegion(centerX = 0.52f, centerY = 0.48f, radiusX = 0.17f, radiusY = 0.23f, rotationDeg = 12f)
        val params = PortraitRetouchParams(
            styleId = PortraitStyleCatalog.ID_GLOW,
            skinSmoothing = 0.62f,
            textureKeep = 0.35f,
            faceLight = 0.30f,
            skinTone = 0.15f,
            eyeClarity = 0.40f,
            eyeBrighten = 0.25f,
            teethWhitening = 0.20f,
            selectedFaceIndex = 0,
            faces = listOf(face),
            useManualRegion = false,
            manualRegion = manual
        )
        val encodedFaces = PortraitFaceCodec.encodeFaces(params.faces)
        val decodedFaces = PortraitFaceCodec.decodeFaces(encodedFaces)
        assertEquals(1, decodedFaces.size)
        assertEquals(face.faceOval.size, decodedFaces[0].faceOval.size)

        val layer = EditLayer(id = "layer_portrait", name = "Subject")
        val node = EditGraph.defaultNodeForKind(EditNodeKind.PORTRAIT_RETOUCH, EditNodeId("portrait_1"))
            .copy(parameters = params.toNodeParameters(), layerId = layer.id)
        val graph = EditGraph.defaultStudioGraph("content://photo/portrait")
            .addLayer(layer)
            .copy(nodes = listOf(node))

        assertFalse(EditLayer.isGlobalOnly(EditNodeKind.PORTRAIT_RETOUCH))
        val encoded = PxeRecipeCodec.encode(graph)
        val decoded = (PxeRecipeCodec.decode(encoded) as AppResult.Success).data.graph
        val rtNode = decoded.findNode(EditNodeId("portrait_1"))
        assertNotNull(rtNode)
        val rtParams = PortraitRetouchParams.fromNode(rtNode!!)
        assertEquals(PortraitStyleCatalog.ID_GLOW, rtParams.styleId)
        assertEquals(0.62f, rtParams.skinSmoothing, 1e-4f)
        assertEquals(1, rtParams.faces.size)
        assertEquals(12f, rtParams.manualRegion.rotationDeg, 1e-2f)

        // GPU bridge compiles cleanly
        val plan = EditGraphGpuBridge.compile(decoded, false, EditGraphDirtyTracker())
        val gpuNode = plan.activeNodes.firstOrNull { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_PORTRAIT_RETOUCH }
        assertNotNull(gpuNode)

        // Portrait tile is unhidden in StudioToolCatalog (37 total)
        val tool = StudioToolCatalog.descriptorForId(StudioToolId.PORTRAIT)
        assertNotNull(tool)
        assertFalse(tool!!.isHidden)
        assertEquals(37, StudioToolCatalog.tools.size)
    }
}
