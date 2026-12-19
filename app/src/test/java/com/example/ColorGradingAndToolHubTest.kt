package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.AutoWhiteBalanceSuggestion
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.HslBand
import com.example.core.imaging.HslBandAdjustment
import com.example.core.imaging.LuminanceHistogram
import com.example.core.imaging.StudioMaskPreset
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorGraphMutations
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.ToolHubCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ColorGradingAndToolHubTest {

    @Test
    fun colorWheelTintPreservesZeroRec709LuminanceBiasAndHandlesEdgeCases() {
        // Zero saturation must produce exact neutral tint
        val zero = ColorGradingEngine.computeWheelTintRgb(120f, 0f)
        assertEquals(0f, zero[0], 1e-6f)
        assertEquals(0f, zero[1], 1e-6f)
        assertEquals(0f, zero[2], 1e-6f)

        // Non-zero saturation across full 360-degree sweep must have zero Rec.709 luminance bias
        for (deg in listOf(0f, 45f, 120f, 215f, 300f, -60f, 750f)) {
            val tint = ColorGradingEngine.computeWheelTintRgb(deg, 0.75f)
            val lumaBias = 0.2126f * tint[0] + 0.7152f * tint[1] + 0.0722f * tint[2]
            assertEquals("Zero Rec.709 luma bias at $deg°", 0f, lumaBias, 1e-5f)
            assertTrue(tint.all { it.isFinite() })
        }

        // NaN/Inf inputs sanitize cleanly without propagating NaN
        val nanTint = ColorGradingEngine.computeWheelTintRgb(Float.NaN, Float.POSITIVE_INFINITY)
        assertTrue(nanTint.all { it.isFinite() })
    }

    @Test
    fun hslLut256BakesSmoothCircularWrapAndIsolatedBandDeltas() {
        // Neutral bands produce exact 0.5 mid-point LUT (0 delta)
        val neutralLut = ColorGradingEngine.bakeHslLut256(ColorGradingEngine.decodeHslBands(null))
        assertEquals(ColorGradingEngine.HSL_LUT_SIZE * 4, neutralLut.size)
        for (i in 0 until ColorGradingEngine.HSL_LUT_SIZE) {
            assertEquals(0.5f, neutralLut[i * 4], 1e-5f)
            assertEquals(0.5f, neutralLut[i * 4 + 1], 1e-5f)
            assertEquals(0.5f, neutralLut[i * 4 + 2], 1e-5f)
            assertEquals(1f, neutralLut[i * 4 + 3], 1e-5f)
        }

        // Adjusting RED (centered at 0°/360°) wraps cleanly across both index 0 and index 255
        val bands = MutableList(HslBand.entries.size) { HslBandAdjustment() }
        bands[HslBand.RED.ordinal] = HslBandAdjustment(hue = 0.5f, saturation = 0.8f, luminance = -0.4f)
        val redLut = ColorGradingEngine.bakeHslLut256(bands)
        assertTrue(redLut.all { it.isFinite() && it in 0f..1f })
        assertTrue("Index 0 (0°) receives red sat boost", redLut[1] > 0.85f)
        assertTrue("Index 255 (~358.6°) wraps seamlessly", redLut[255 * 4 + 1] > 0.80f)
        // Opposite hue (Aqua ~180°, index 128) remains completely untouched
        assertEquals(0.5f, redLut[128 * 4], 1e-4f)
        assertEquals(0.5f, redLut[128 * 4 + 1], 1e-4f)
        assertEquals(0.5f, redLut[128 * 4 + 2], 1e-4f)
    }

    @Test
    fun autoWhiteBalanceDetectsWarmCoolAndGreenCastsDeterministically() {
        val neutral = ColorGradingEngine.analyzeAutoWhiteBalanceFromMeans(0.5f, 0.5f, 0.5f)
        assertEquals(0f, neutral.temperature, 1e-3f)
        assertEquals(0f, neutral.tint, 1e-3f)

        // Warm cast (high R, low B) -> negative temperature to cool image
        val warmCast = ColorGradingEngine.analyzeAutoWhiteBalanceFromMeans(0.70f, 0.50f, 0.32f)
        assertTrue("Warm cast requires cooling (temp < 0)", warmCast.temperature < -0.25f)

        // Cool cast (low R, high B) -> positive temperature to warm image
        val coolCast = ColorGradingEngine.analyzeAutoWhiteBalanceFromMeans(0.32f, 0.50f, 0.70f)
        assertTrue("Cool cast requires warming (temp > 0)", coolCast.temperature > 0.25f)

        // Green cast (high G relative to R/B) -> positive magenta tint correction
        val greenCast = ColorGradingEngine.analyzeAutoWhiteBalanceFromMeans(0.42f, 0.68f, 0.42f)
        assertTrue("Green cast requires magenta tint (> 0)", greenCast.tint > 0.20f)
    }

    @Test
    fun gpuBridgeCompilesThreeWayWheelsHslLutAndNodeMasksWithDirtyTracking() {
        val tracker = EditGraphDirtyTracker<Unit>()
        val base = EditGraph.defaultStudioGraph("content://photo/grade")

        // Neutral default graph skips all no-op GPU passes cleanly
        val emptyPlan = EditGraphGpuBridge.compile(base, showBeforeOriginal = false, dirtyTracker = tracker)
        assertTrue(emptyPlan.activeNodes.isEmpty())

        val colorId = EditNodeId("node_color_grade")
        val hslId = EditNodeId("node_hsl_mixer")
        val edited = base
            .updateParameter(colorId, ColorWheelZone.SHADOWS.hueParamKey, NodeParamValue.FloatValue(215f))
            .updateParameter(colorId, ColorWheelZone.SHADOWS.satParamKey, NodeParamValue.FloatValue(0.35f))
            .updateParameter(colorId, ColorWheelZone.HIGHLIGHTS.lumParamKey, NodeParamValue.FloatValue(0.20f))
            .let { g ->
                EditorGraphMutations.setNodeMask(
                    graph = g,
                    nodeId = colorId,
                    preset = StudioMaskPreset.RADIAL_CENTER,
                    inverted = true,
                    feather = 0.75f
                )
            }
            .updateParameter(
                hslId,
                EditGraph.PARAM_HSL_BANDS,
                NodeParamValue.FloatListValue(
                    ColorGradingEngine.updateHslBand(null, HslBand.BLUE) { it.copy(saturation = 0.6f) }
                )
            )

        val plan = EditGraphGpuBridge.compile(edited, showBeforeOriginal = false, dirtyTracker = tracker)
        assertEquals(2, plan.activeNodes.size)

        val gradeNode = plan.activeNodes[0]
        assertEquals(EditGraphGpuBridge.SHADER_KIND_COLOR_GRADE, gradeNode.shaderKindId)
        assertNotNull(gradeNode.colorWheels)
        assertEquals(0.20f, gradeNode.colorWheels!!.highlightsRgba[3], 1e-5f)
        assertEquals(StudioMaskPreset.RADIAL_CENTER.shaderMaskType, gradeNode.mask.maskType)
        assertEquals(1f, gradeNode.mask.inverted, 1e-5f)
        assertEquals(0.75f, gradeNode.mask.feather, 1e-5f)

        val hslNode = plan.activeNodes[1]
        assertEquals(EditGraphGpuBridge.SHADER_KIND_HSL_MIXER, hslNode.shaderKindId)
        assertNotNull(hslNode.curveLut)
        assertEquals(ColorGradingEngine.HSL_LUT_SIZE * 4, hslNode.curveLut!!.rgba256.size)

        // Modifying ONLY HSL leaves Exposure, Curve, WB, and Color Grade clean in dirty diff
        val hslOnlyEdit = edited.updateParameter(
            hslId,
            EditGraph.PARAM_HSL_BANDS,
            NodeParamValue.FloatListValue(
                ColorGradingEngine.updateHslBand(null, HslBand.BLUE) { it.copy(saturation = -0.3f) }
            )
        )
        val plan2 = EditGraphGpuBridge.compile(hslOnlyEdit, showBeforeOriginal = false, dirtyTracker = tracker)
        assertEquals(4, plan2.dirtyDiff.dirtyFromIndex)
        assertTrue(EditNodeId("node_color_grade") in plan2.dirtyDiff.cleanNodeIds)
        assertTrue(hslId in plan2.dirtyDiff.dirtyNodeIds)
    }

    @Test
    fun pxeRecipeCodecRoundTripsColorWheelsHslBandsAndMasks() {
        val base = EditGraph.defaultStudioGraph("content://photo/pxe_p2s2")
        val colorId = EditNodeId("node_color_grade")
        val hslId = EditNodeId("node_hsl_mixer")
        val edited = base
            .updateParameter(colorId, ColorWheelZone.MIDTONES.hueParamKey, NodeParamValue.FloatValue(35f))
            .updateParameter(colorId, ColorWheelZone.MIDTONES.satParamKey, NodeParamValue.FloatValue(0.42f))
            .updateParameter(colorId, EditGraph.PARAM_GRADE_BALANCE, NodeParamValue.FloatValue(-0.25f))
            .let { g ->
                EditorGraphMutations.setNodeMask(g, colorId, StudioMaskPreset.LUMA_HIGHLIGHTS, inverted = false, feather = 0.5f)
            }
            .updateParameter(
                hslId,
                EditGraph.PARAM_HSL_BANDS,
                NodeParamValue.FloatListValue(
                    ColorGradingEngine.updateHslBand(null, HslBand.GREEN) {
                        it.copy(hue = -0.3f, saturation = 0.45f, luminance = 0.2f)
                    }
                )
            )

        val json = PxeRecipeCodec.encode(edited)
        val decoded = PxeRecipeCodec.decode(json)
        assertTrue(decoded is AppResult.Success)
        val restored = (decoded as AppResult.Success).data.graph

        val restoredColor = restored.findNode(colorId)!!
        assertEquals(35f, restoredColor.floatParam(ColorWheelZone.MIDTONES.hueParamKey), 1e-4f)
        assertEquals(0.42f, restoredColor.floatParam(ColorWheelZone.MIDTONES.satParamKey), 1e-4f)
        assertEquals(-0.25f, restoredColor.floatParam(EditGraph.PARAM_GRADE_BALANCE), 1e-4f)
        assertEquals(StudioMaskPreset.LUMA_HIGHLIGHTS, StudioMaskPreset.fromMaskReference(restoredColor.maskRef))

        val restoredHsl = ColorGradingEngine.decodeHslBands(
            restored.findNode(hslId)!!.floatListParam(EditGraph.PARAM_HSL_BANDS)
        )
        assertEquals(-0.3f, restoredHsl[HslBand.GREEN.ordinal].hue, 1e-4f)
        assertEquals(0.45f, restoredHsl[HslBand.GREEN.ordinal].saturation, 1e-4f)
        assertEquals(0.2f, restoredHsl[HslBand.GREEN.ordinal].luminance, 1e-4f)
    }

    @Test
    fun toolHubCatalogFilteringAndAutoNodeMutationsWorkCleanly() {
        assertEquals(17, StudioToolCatalog.filter(ToolHubCategory.ALL, "").size)
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.STYLE, "").any { it.kind == EditNodeKind.COLOR_GRADE_LUT })
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.FIX, "").any { it.kind == EditNodeKind.WHITE_BALANCE })
        assertEquals(
            listOf(EditNodeKind.HSL_MIXER),
            StudioToolCatalog.filter(ToolHubCategory.ALL, "magenta").map { it.kind }
        )

        // Selecting an uninserted tool (Detail & Clarity) appends it cleanly; re-selecting reuses it
        val base = EditGraph.defaultStudioGraph("content://photo/hub")
        val (withDetail, detailId) = EditorGraphMutations.selectOrInsertToolNode(base, EditNodeKind.SHARPEN_DETAIL)
        assertEquals(7, withDetail.nodes.size)
        assertNotNull(withDetail.findNode(detailId))

        val (reused, reusedId) = EditorGraphMutations.selectOrInsertToolNode(withDetail, EditNodeKind.SHARPEN_DETAIL)
        assertEquals(7, reused.nodes.size)
        assertEquals(detailId, reusedId)

        // Auto action on White Balance applies deterministic WB suggestion
        val wbNode = reused.findNode(EditNodeId("node_white_balance"))!!
        val (afterAutoWb, msg) = EditorGraphMutations.applyAutoForNode(
            graph = reused,
            node = wbNode,
            histogram = LuminanceHistogram(IntArray(256) { if (it in 60..200) 10 else 0 }, 1410),
            wbSuggestion = AutoWhiteBalanceSuggestion(temperature = 0.28f, tint = -0.12f)
        )
        assertTrue(msg.contains("White Balance"))
        assertEquals(0.28f, afterAutoWb.findNode(wbNode.id)!!.floatParam(EditGraph.PARAM_TEMPERATURE), 1e-4f)
        assertEquals(-0.12f, afterAutoWb.findNode(wbNode.id)!!.floatParam(EditGraph.PARAM_TINT), 1e-4f)

        // Gesture parameter mapping exposes 3-way wheels & 8-band HSL cleanly
        val colorNode = afterAutoWb.findNode(EditNodeId("node_color_grade"))!!
        val wheelSpecs = EditorGestureEngine.paramsForNode(colorNode, wheelZone = ColorWheelZone.HIGHLIGHTS)
        assertEquals("HIGH Hue", wheelSpecs[0].label)
        assertEquals("215°", EditorGestureEngine.formatParamValue(wheelSpecs[0], 215f))

        val hslNode = afterAutoWb.findNode(EditNodeId("node_hsl_mixer"))!!
        val hslSpecs = EditorGestureEngine.paramsForNode(hslNode, hslBand = HslBand.AQUA)
        assertEquals("Aqua Hue", hslSpecs[0].label)
        val afterHslGesture = EditorGraphMutations.applyParamValue(
            graph = afterAutoWb,
            node = hslNode,
            spec = hslSpecs[1],
            curveChannel = com.example.core.imaging.CurveChannel.MASTER,
            value = 0.55f
        )
        assertEquals(
            0.55f,
            EditorGestureEngine.readParamValue(afterHslGesture.findNode(hslNode.id)!!, hslSpecs[1]),
            1e-4f
        )

        // Clearing mask returns null MaskReference cleanly
        val masked = EditorGraphMutations.setNodeMask(afterHslGesture, colorNode.id, StudioMaskPreset.LINEAR_TOP, false, 0.5f)
        assertNotNull(masked.findNode(colorNode.id)!!.maskRef)
        val cleared = EditorGraphMutations.setNodeMask(masked, colorNode.id, StudioMaskPreset.NONE, false, 0.5f)
        assertNull(cleared.findNode(colorNode.id)!!.maskRef)
        assertFalse(abs(EditorGestureEngine.readParamValue(cleared.findNode(hslNode.id)!!, hslSpecs[1]) - 0.55f) > 1e-4f)
    }
}
