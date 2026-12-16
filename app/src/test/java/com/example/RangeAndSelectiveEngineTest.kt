package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SelectiveControlPoint
import com.example.core.imaging.SelectiveControlPointEngine
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorGraphMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-JVM unit tests for Step P4S2:
 * - OKLab perceptual color space conversion, neutrality, and chromatic separation.
 * - Color Range mask targeting, tolerance/smoothness/luma-link weighting, invert, and NaN/Inf clamping.
 * - Dual-ramp Luminance Range mask (Shadows / Midtones / Highlights / HDR > 1.0) and boolean stack compositing.
 * - U-Point Selective Control Points spatial falloff + OKLab edge affinity, 13-float codec, pixel math, and mutations.
 * - GPU bridge compilation (`SHADER_KIND_SELECTIVE_POINTS = 16`), dirty tracking, and backward-compatible `.pxe` round-trip.
 */
class RangeAndSelectiveEngineTest {

    @Test
    fun okLabConversion_preservesGrayNeutralityAndSeparatesPrimaries() {
        for (v in listOf(0f, 0.02f, 0.18f, 0.5f, 1.0f, 1.8f)) {
            val (l, a, b) = MaskEngine.linearRgbToOkLab(v, v, v)
            assertTrue("Expected finite OKLab L for v=$v, got $l", l.isFinite() && l >= 0f)
            assertEquals("Neutral gray $v should have ~0 OKLab a", 0f, a, 1e-4f)
            assertEquals("Neutral gray $v should have ~0 OKLab b", 0f, b, 1e-4f)
        }

        val (rL, rA, rB) = MaskEngine.linearRgbToOkLab(0.9f, 0.05f, 0.05f)
        val (gL, gA, gB) = MaskEngine.linearRgbToOkLab(0.05f, 0.9f, 0.05f)
        val (bL, bA, bB) = MaskEngine.linearRgbToOkLab(0.05f, 0.05f, 0.9f)

        assertTrue("Red must have positive a*, got $rA", rA > 0.15f)
        assertTrue("Green must have negative a*, got $gA", gA < -0.15f)
        assertTrue("Blue must have negative b*, got $bB", bB < -0.15f)
        assertTrue(rL > 0f && gL > 0f && bL > 0f && rB.isFinite() && gB.isFinite() && bA.isFinite())

        val rgDist = hypot(rA - gA, rB - gB)
        val rbDist = hypot(rA - bA, rB - bB)
        assertTrue("Primaries must be well separated in OKLab ($rgDist, $rbDist)", rgDist > 0.3f && rbDist > 0.3f)
    }

    @Test
    fun colorRangeMask_matchesTargetRejectsOrthogonalSmoothnessLumaInvertAndNaNSafety() {
        val skyBlue = Triple(0.08f, 0.34f, 0.85f)
        val nearBlue = Triple(0.10f, 0.37f, 0.80f)
        val darkBlue = Triple(0.01f, 0.05f, 0.14f)
        val warmRed = Triple(0.75f, 0.08f, 0.06f)
        val midGray = Triple(0.25f, 0.25f, 0.25f)

        val mask = MaskComponent.ColorRange(
            id = "cr_sky",
            targetR = skyBlue.first,
            targetG = skyBlue.second,
            targetB = skyBlue.third,
            colorTolerance = 0.08f,
            smoothness = 0.35f,
            lumaWeight = 0.35f,
            inverted = false
        )

        val exactW = MaskEngine.evaluateColorRangeWeight(mask, skyBlue.first, skyBlue.second, skyBlue.third)
        val nearW = MaskEngine.evaluateColorRangeWeight(mask, nearBlue.first, nearBlue.second, nearBlue.third)
        val redW = MaskEngine.evaluateColorRangeWeight(mask, warmRed.first, warmRed.second, warmRed.third)
        val grayW = MaskEngine.evaluateColorRangeWeight(mask, midGray.first, midGray.second, midGray.third)

        assertEquals(1f, exactW, 1e-4f)
        assertTrue("Expected near-blue match > 0.70, got $nearW", nearW > 0.70f)
        assertEquals("Orthogonal warm red must be rejected", 0f, redW, 1e-4f)
        assertEquals("Neutral gray must be rejected for tight saturated blue target", 0f, grayW, 1e-4f)

        // Increasing smoothness/tolerance widens transition for shifted colors
        val wider = mask.copy(colorTolerance = 0.28f, smoothness = 0.90f, lumaWeight = 0.05f)
        val shiftedBlueW = MaskEngine.evaluateColorRangeWeight(mask, darkBlue.first, darkBlue.second, darkBlue.third)
        val widerDarkBlueW = MaskEngine.evaluateColorRangeWeight(wider, darkBlue.first, darkBlue.second, darkBlue.third)
        assertTrue(
            "Low lumaWeight + wider tolerance should accept dark same-hue blue more ($widerDarkBlueW vs $shiftedBlueW)",
            widerDarkBlueW > shiftedBlueW
        )

        // Invert produces exact complement 1 - w
        val inv = mask.copy(inverted = true)
        assertEquals(1f - nearW, MaskEngine.evaluateColorRangeWeight(inv, nearBlue.first, nearBlue.second, nearBlue.third), 1e-4f)

        // NaN / Inf clamping
        val hostile = MaskComponent.ColorRange(
            sampleX = Float.NaN,
            sampleY = Float.POSITIVE_INFINITY,
            targetR = Float.NaN,
            targetG = -2f,
            targetB = Float.POSITIVE_INFINITY,
            colorTolerance = Float.NaN,
            smoothness = Float.NEGATIVE_INFINITY,
            lumaWeight = 99f
        ).sanitized()
        assertTrue(hostile.colorTolerance in MaskComponent.MIN_COLOR_TOLERANCE..MaskComponent.MAX_COLOR_TOLERANCE)
        assertTrue(hostile.smoothness in MaskComponent.MIN_FEATHER..1f)
        assertTrue(hostile.lumaWeight in 0f..1f)
        val safeW = MaskEngine.evaluateColorRangeWeight(hostile, Float.NaN, 0.2f, 0.3f)
        assertTrue(safeW.isFinite() && safeW in 0f..1f)
    }

    @Test
    fun luminanceRangeMask_presetsDualRampHdrAndStackIntersection() {
        val shadows = MaskComponent.LuminanceRange.shadowsPreset()
        val midtones = MaskComponent.LuminanceRange.midtonesPreset()
        val highlights = MaskComponent.LuminanceRange.highlightsPreset()

        // Shadows strongest at dark luma, 0 in bright highlights
        assertTrue(MaskEngine.evaluateLuminanceRangeWeight(shadows, 0.05f) > 0.9f)
        assertEquals(0f, MaskEngine.evaluateLuminanceRangeWeight(shadows, 0.90f), 1e-4f)

        // Midtones peaks in center [0.28..0.72] and tapers smoothly to 0 at 0.0 and 1.0
        assertEquals(1f, MaskEngine.evaluateLuminanceRangeWeight(midtones, 0.50f), 1e-4f)
        assertTrue(MaskEngine.evaluateLuminanceRangeWeight(midtones, 0.02f) < 0.05f)
        assertTrue(MaskEngine.evaluateLuminanceRangeWeight(midtones, 0.98f) < 0.05f)

        // Highlights captures brights including HDR scene values > 1.0 without overflow or NaN
        assertEquals(0f, MaskEngine.evaluateLuminanceRangeWeight(highlights, 0.15f), 1e-4f)
        assertTrue(MaskEngine.evaluateLuminanceRangeWeight(highlights, 0.96f) > 0.95f)
        val hdrW = MaskEngine.evaluateLuminanceRangeWeight(highlights, 1.45f)
        assertTrue("HDR highlight weight should clamp smoothly in [0.95..1.0], got $hdrW", hdrW in 0.95f..1f)

        // Combined Radial + Midtone Luma Intersect inside evaluateStackAt
        val stack = NodeMaskStack(
            components = listOf(
                MaskComponent.RadialGradient(
                    id = "r1",
                    centerX = 0.5f,
                    centerY = 0.5f,
                    radiusX = 0.35f,
                    radiusY = 0.35f,
                    feather = 0.25f,
                    combineMode = MaskCombineMode.ADD
                ),
                midtones.copy(id = "l1", combineMode = MaskCombineMode.INTERSECT)
            )
        )
        val insideMidtone = MaskEngine.evaluateStackAt(stack, u = 0.5f, v = 0.5f, imageAspect = 1f, perceptualLuma = 0.5f)
        val insideShadow = MaskEngine.evaluateStackAt(stack, u = 0.5f, v = 0.5f, imageAspect = 1f, perceptualLuma = 0.02f)
        val outsideMidtone = MaskEngine.evaluateStackAt(stack, u = 0.95f, v = 0.95f, imageAspect = 1f, perceptualLuma = 0.5f)
        assertEquals(1f, insideMidtone, 1e-4f)
        assertTrue(insideShadow < 0.05f)
        assertEquals(0f, outsideMidtone, 1e-4f)
    }

    @Test
    fun selectiveControlPoints_spatialAndOkLabAffinityCodecAndPixelEvaluation() {
        val foliageGreen = Triple(0.06f, 0.36f, 0.08f)
        val magentaFlower = Triple(0.68f, 0.09f, 0.42f)

        val pin = SelectiveControlPoint(
            centerX = 0.5f,
            centerY = 0.5f,
            radius = 0.25f,
            affinityStrength = 0.80f,
            sampleR = foliageGreen.first,
            sampleG = foliageGreen.second,
            sampleB = foliageGreen.third,
            brightness = 0.80f,
            contrast = 0.25f,
            saturation = 0.30f,
            structure = 0.40f,
            warmth = 0.25f,
            isEnabled = true
        )

        // 13-float codec round-trip + max cap + NaN sanitization
        val encoded = SelectiveControlPointEngine.encodePoints(listOf(pin))
        assertEquals(SelectiveControlPointEngine.FLOATS_PER_POINT, encoded.size)
        val decoded = SelectiveControlPointEngine.decodePoints(encoded)
        assertEquals(1, decoded.size)
        assertEquals(pin.centerX, decoded[0].centerX, 1e-5f)
        assertEquals(pin.affinityStrength, decoded[0].affinityStrength, 1e-5f)
        assertEquals(pin.sampleG, decoded[0].sampleG, 1e-5f)
        assertEquals(pin.brightness, decoded[0].brightness, 1e-5f)
        assertEquals(pin.warmth, decoded[0].warmth, 1e-5f)
        assertTrue(decoded[0].isEnabled)

        // Truncated/corrupted buffer safely ignores trailing partial floats
        assertEquals(0, SelectiveControlPointEngine.decodePoints(listOf(0.5f, 0.5f, 0.2f)).size)
        val oversized = List(20) { pin }
        assertEquals(SelectiveControlPointEngine.MAX_POINTS, SelectiveControlPointEngine.decodePoints(SelectiveControlPointEngine.encodePoints(oversized)).size)

        // Spatial + perceptual OKLab affinity weight behavior
        val matchAtCenter = SelectiveControlPointEngine.evaluatePinWeight(
            pin, u = 0.50f, v = 0.50f,
            linearR = foliageGreen.first, linearG = foliageGreen.second, linearB = foliageGreen.third,
            imageAspect = 1.5f
        )
        val contrastAtSamePoint = SelectiveControlPointEngine.evaluatePinWeight(
            pin, u = 0.50f, v = 0.50f,
            linearR = magentaFlower.first, linearG = magentaFlower.second, linearB = magentaFlower.third,
            imageAspect = 1.5f
        )
        val outsideRadius = SelectiveControlPointEngine.evaluatePinWeight(
            pin, u = 0.90f, v = 0.50f,
            linearR = foliageGreen.first, linearG = foliageGreen.second, linearB = foliageGreen.third,
            imageAspect = 1.5f
        )

        assertEquals(1f, matchAtCenter, 1e-4f)
        assertTrue("Contrasting color inside pin must be strongly attenuated ($contrastAtSamePoint)", contrastAtSamePoint < 0.10f)
        assertEquals(0f, outsideRadius, 1e-4f)

        // Pixel evaluation boosts matching foliage brightness/warmth while sparing outside/disabled
        val (outR, outG, outB) = SelectiveControlPointEngine.evaluatePixel(
            points = listOf(pin),
            u = 0.50f, v = 0.50f,
            linearR = foliageGreen.first, linearG = foliageGreen.second, linearB = foliageGreen.third,
            imageAspect = 1f,
            localStructureDelta = 0.05f
        )
        val inLum = 0.2126f * foliageGreen.first + 0.7152f * foliageGreen.second + 0.0722f * foliageGreen.third
        val outLum = 0.2126f * outR + 0.7152f * outG + 0.0722f * outB
        assertTrue("Expected boosted luma ($outLum > $inLum) and green ($outG > ${foliageGreen.second})", outLum > inLum && outG > foliageGreen.second)

        val warmGrayPin = pin.copy(sampleR = 0.18f, sampleG = 0.18f, sampleB = 0.18f, warmth = 0.50f, saturation = 0f, brightness = 0f, contrast = 0f, structure = 0f)
        val (wR, _, wB) = SelectiveControlPointEngine.evaluatePixel(
            points = listOf(warmGrayPin),
            u = 0.50f, v = 0.50f,
            linearR = 0.18f, linearG = 0.18f, linearB = 0.18f,
            imageAspect = 1f
        )
        assertTrue("Warmth pin should shift R > B ($wR vs $wB)", wR > 0.18f && wB < 0.18f && wR > wB)

        val disabled = SelectiveControlPointEngine.evaluatePixel(
            points = listOf(pin.copy(isEnabled = false)),
            u = 0.50f, v = 0.50f,
            linearR = foliageGreen.first, linearG = foliageGreen.second, linearB = foliageGreen.third,
            imageAspect = 1f
        )
        assertEquals(foliageGreen.first, disabled.first, 1e-5f)
        assertEquals(foliageGreen.second, disabled.second, 1e-5f)
        assertEquals(foliageGreen.third, disabled.third, 1e-5f)
    }

    @Test
    fun editGraphMutationsGpuBridgeDirtyTrackerAndPxeRoundTrip_workEndToEnd() {
        val baseGraph = EditGraph.defaultStudioGraph("content://media/external/images/media/902")
        val (withSelGraph, selId) = EditorGraphMutations.selectOrInsertToolNode(baseGraph, EditNodeKind.SELECTIVE_POINTS)
        assertNotNull(withSelGraph.findNode(selId))

        val pin1 = SelectiveControlPoint(
            centerX = 0.35f,
            centerY = 0.42f,
            radius = 0.22f,
            affinityStrength = 0.70f,
            sampleR = 0.12f,
            sampleG = 0.40f,
            sampleB = 0.78f,
            brightness = 0.55f,
            contrast = 0.18f,
            warmth = -0.15f
        )
        val (g1, idx1) = EditorGraphMutations.addSelectivePoint(withSelGraph, selId, pin1)
        assertEquals(0, idx1)

        // Verify gesture parameter specs & per-pin vertical/horizontal mutation
        val selNode = g1.findNode(selId)!!
        val specs = EditorGestureEngine.paramsForNode(selNode, selectivePointIndex = 0)
        assertEquals(8, specs.size)
        assertTrue(specs[0].label.startsWith("P1 "))

        val g2 = EditorGraphMutations.applyParamValue(
            graph = g1,
            node = selNode,
            spec = specs[0], // Brightness
            curveChannel = com.example.core.imaging.CurveChannel.MASTER,
            value = 0.90f,
            selectivePointIndex = 0
        )
        val updatedParams = SelectivePointsNodeParams.fromNode(g2.findNode(selId)!!)
        assertEquals(0.90f, updatedParams.points[0].brightness, 1e-4f)

        // Duplicate, toggle bypass, remove
        val (gDup, idxDup) = EditorGraphMutations.duplicateSelectivePoint(g2, selId, 0)
        assertEquals(1, idxDup)
        assertEquals(2, SelectivePointsNodeParams.fromNode(gDup.findNode(selId)!!).points.size)
        val gToggled = EditorGraphMutations.toggleSelectivePointEnabled(gDup, selId, 1)
        assertFalse(SelectivePointsNodeParams.fromNode(gToggled.findNode(selId)!!).points[1].isEnabled)
        val (gRemoved, nextSel) = EditorGraphMutations.removeSelectivePoint(gToggled, selId, 1)
        assertEquals(0, nextSel)
        assertEquals(1, SelectivePointsNodeParams.fromNode(gRemoved.findNode(selId)!!).points.size)

        // Attach a ColorRange + dual-ramp LuminanceRange MaskStack onto Selective node
        val exposureNode = gRemoved.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        val rangeStack = NodeMaskStack(
            components = listOf(
                MaskComponent.ColorRange(
                    id = "cr_1",
                    sampleX = 0.25f,
                    sampleY = 0.20f,
                    targetR = 0.10f,
                    targetG = 0.35f,
                    targetB = 0.85f,
                    colorTolerance = 0.22f,
                    smoothness = 0.55f,
                    lumaWeight = 0.25f
                ),
                MaskComponent.LuminanceRange.midtonesPreset().copy(
                    id = "lm_1",
                    combineMode = MaskCombineMode.INTERSECT
                )
            )
        )
        val gWithMask = gRemoved.setNodeMaskStack(exposureNode.id, rangeStack)
            .updateParameter(exposureNode.id, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.35f))

        // GPU Bridge compiles SHADER_KIND_SELECTIVE_POINTS + MaskStack cleanly
        val tracker = EditGraphDirtyTracker<Unit>()
        val plan1 = EditGraphGpuBridge.compile(gWithMask, showBeforeOriginal = false, dirtyTracker = tracker)
        val compiledSel = plan1.activeNodes.firstOrNull { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_SELECTIVE_POINTS }
        assertNotNull("Expected compiled SHADER_KIND_SELECTIVE_POINTS node", compiledSel)
        assertEquals(1, compiledSel!!.selectivePayload?.count)
        assertEquals(0.90f, compiledSel.selectivePayload!!.adjVec4[0], 1e-4f)

        val compiledExp = plan1.activeNodes.first { it.nodeId == exposureNode.id }
        assertTrue(compiledExp.mask.hasMaskStack)
        assertEquals(2, compiledExp.mask.maskStack!!.components.size)

        // Dirty tracker invalidates downstream selectively when selective pin changes
        val gMoved = EditorGraphMutations.updateSelectivePoint(gWithMask, selId, 0) {
            it.copy(radius = 0.34f)
        }
        val plan2 = EditGraphGpuBridge.compile(gMoved, showBeforeOriginal = false, dirtyTracker = tracker)
        assertFalse(plan2.dirtyDiff.isFullCacheHit)
        assertTrue(selId in plan2.dirtyDiff.dirtyNodeIds)
        assertNotEquals(
            compiledSel.cumulativeFingerprint,
            plan2.activeNodes.first { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_SELECTIVE_POINTS }.cumulativeFingerprint
        )

        // Full .pxe JSON round-trip preserves ColorRange, dual-ramp LuminanceRange, and SELECTIVE_POINTS
        val encodedJson = PxeRecipeCodec.encode(gMoved, snapshots = emptyList(), pretty = true)
        val decodedRes = PxeRecipeCodec.decode(encodedJson)
        assertTrue("Expected PxeRecipeCodec success, got $decodedRes", decodedRes is AppResult.Success)
        val decodedGraph = (decodedRes as AppResult.Success).data.graph

        val decodedSel = decodedGraph.findNode(selId)!!
        val decodedPins = SelectivePointsNodeParams.fromNode(decodedSel).points
        assertEquals(1, decodedPins.size)
        assertEquals(0.34f, decodedPins[0].radius, 1e-4f)
        assertEquals(0.90f, decodedPins[0].brightness, 1e-4f)
        assertEquals(0.78f, decodedPins[0].sampleB, 1e-4f)

        val decodedStack = decodedGraph.findNode(exposureNode.id)!!.maskStack!!
        val decodedCr = decodedStack.components[0] as MaskComponent.ColorRange
        val decodedLm = decodedStack.components[1] as MaskComponent.LuminanceRange
        assertEquals(0.22f, decodedCr.colorTolerance, 1e-4f)
        assertEquals(0.55f, decodedCr.smoothness, 1e-4f)
        assertEquals(0.28f, decodedLm.minLuminance, 1e-4f)
        assertEquals(0.72f, decodedLm.maxLuminance, 1e-4f)
        assertEquals(MaskCombineMode.INTERSECT, decodedLm.combineMode)

        // Backward compatibility: legacy `.pxe` v1 `luma` component without explicit min/max fields
        val legacyJson = """
            {
              "format": "pixeledge.pxe",
              "schemaVersion": 1,
              "sourceUri": "content://test/1",
              "nodes": [
                {
                  "id": "node_exposure",
                  "kind": "EXPOSURE_TONE",
                  "label": "Tune Image",
                  "isEnabled": true,
                  "opacity": 1.0,
                  "blendMode": "NORMAL",
                  "maskStack": {
                    "inverted": false,
                    "opacity": 1.0,
                    "components": [
                      {
                        "id": "old_luma",
                        "label": "Highlights",
                        "type": "luma",
                        "isEnabled": true,
                        "combineMode": "ADD",
                        "inverted": false,
                        "opacity": 1.0,
                        "targetHighlights": true,
                        "feather": 0.5
                      }
                    ]
                  },
                  "parameters": {}
                }
              ],
              "snapshots": []
            }
        """.trimIndent()
        val legacyDecoded = PxeRecipeCodec.decode(legacyJson)
        assertTrue("Legacy luma mask JSON should decode cleanly", legacyDecoded is AppResult.Success)
        val legacyLuma = (legacyDecoded as AppResult.Success).data.graph
            .findNode(EditNodeId("node_exposure"))!!
            .maskStack!!.components.first() as MaskComponent.LuminanceRange
        assertTrue(legacyLuma.targetHighlights)
        assertEquals(1.0f, legacyLuma.maxLuminance, 1e-4f)
        assertTrue(abs(legacyLuma.minLuminance - 0.83f) < 0.05f)
    }
}
