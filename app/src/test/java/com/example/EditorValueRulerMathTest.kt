package com.example

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.ui.editor.AdjustableParamSpec
import com.example.ui.editor.EditorAppliedEditsPolicy
import com.example.ui.editor.EditorValueRulerMath
import com.example.ui.editor.ParamValueFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorValueRulerMathTest {

    private val bipolarEvSpec = AdjustableParamSpec(
        key = EditGraph.PARAM_EXPOSURE_EV,
        label = "Exposure",
        min = -3f,
        max = 3f,
        defaultValue = 0f,
        format = ParamValueFormat.EV
    )

    private val unipolarStrengthSpec = AdjustableParamSpec(
        key = "strength",
        label = "Strength",
        min = 0f,
        max = 1f,
        defaultValue = 0f,
        format = ParamValueFormat.UNSIGNED_PERCENT
    )

    private fun nodeOf(kind: EditNodeKind): EditNode =
        EditGraph.defaultNodeForKind(kind = kind, id = EditNodeId("test_${kind.name}"))

    @Test
    fun isBipolar_detectsSignedAndUnsignedRanges() {
        assertTrue(EditorValueRulerMath.isBipolar(bipolarEvSpec))
        assertFalse(EditorValueRulerMath.isBipolar(unipolarStrengthSpec))
    }

    @Test
    fun normalizedPosition_mapsMinCenterMaxAndClamps() {
        assertEquals(0f, EditorValueRulerMath.normalizedPosition(bipolarEvSpec, -3f), 1e-4f)
        assertEquals(0.5f, EditorValueRulerMath.normalizedPosition(bipolarEvSpec, 0f), 1e-4f)
        assertEquals(1f, EditorValueRulerMath.normalizedPosition(bipolarEvSpec, 3f), 1e-4f)
        assertEquals(0f, EditorValueRulerMath.normalizedPosition(bipolarEvSpec, -99f), 1e-4f)
        assertEquals(1f, EditorValueRulerMath.normalizedPosition(bipolarEvSpec, 99f), 1e-4f)
    }

    @Test
    fun valueFromDragDelta_movesDialNaturallyAndClamps() {
        // Dragging ruler left (negative delta) increases value under fixed center needle
        val raised = EditorValueRulerMath.valueFromDragDelta(
            currentValue = 0f,
            deltaXPx = -100f,
            trackSpanPx = 300f,
            spec = bipolarEvSpec
        )
        assertEquals(2f, raised, 1e-3f)

        val clampedMax = EditorValueRulerMath.valueFromDragDelta(
            currentValue = 2.5f,
            deltaXPx = -300f,
            trackSpanPx = 300f,
            spec = bipolarEvSpec
        )
        assertEquals(3f, clampedMax, 1e-4f)

        val clampedMin = EditorValueRulerMath.valueFromDragDelta(
            currentValue = -2.5f,
            deltaXPx = 300f,
            trackSpanPx = 300f,
            spec = bipolarEvSpec
        )
        assertEquals(-3f, clampedMin, 1e-4f)
    }

    @Test
    fun snapToZeroIfClose_snapsBipolarAndReportsHapticOnce() {
        val snappedIn = EditorValueRulerMath.snapToZeroIfClose(
            previousValue = 0.4f,
            nextValue = 0.05f,
            spec = bipolarEvSpec
        )
        assertEquals(0f, snappedIn.value, 1e-5f)
        assertTrue(snappedIn.crossedOrSnappedZero)

        // Staying at zero should not keep firing haptics
        val stillZero = EditorValueRulerMath.snapToZeroIfClose(
            previousValue = 0f,
            nextValue = -0.02f,
            spec = bipolarEvSpec
        )
        assertEquals(0f, stillZero.value, 1e-5f)
        assertFalse(stillZero.crossedOrSnappedZero)

        // Fast swipe jumping across zero still triggers haptic once
        val jumpedAcross = EditorValueRulerMath.snapToZeroIfClose(
            previousValue = -0.6f,
            nextValue = 0.6f,
            spec = bipolarEvSpec
        )
        assertEquals(0.6f, jumpedAcross.value, 1e-4f)
        assertTrue(jumpedAcross.crossedOrSnappedZero)

        // Unipolar parameter never snaps or triggers zero crossing haptic
        val unipolar = EditorValueRulerMath.snapToZeroIfClose(
            previousValue = 0.2f,
            nextValue = 0.01f,
            spec = unipolarStrengthSpec
        )
        assertEquals(0.01f, unipolar.value, 1e-4f)
        assertFalse(unipolar.crossedOrSnappedZero)
    }

    @Test
    fun supportsValueRuler_appliesOnlyToNormalNumericTools() {
        assertTrue(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.EXPOSURE_TONE)))
        assertTrue(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.WHITE_BALANCE)))
        assertTrue(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.DEHAZE)))
        assertTrue(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.SHARPEN_DETAIL)))
        assertTrue(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.NOISE_REDUCTION)))
        assertTrue(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.VIGNETTE_OPTICS)))

        // Special tools must retain their existing dedicated controls
        assertFalse(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.CURVE)))
        assertFalse(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.SELECTIVE_POINTS)))
        assertFalse(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.HEAL_RETOUCH)))
        assertFalse(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.BRUSH_ADJUST)))
        assertFalse(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.CROP_TRANSFORM)))
        assertFalse(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.CHROMATIC_ABERRATION)))
        assertFalse(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.TEXT_OVERLAY)))
        assertFalse(EditorValueRulerMath.supportsValueRuler(nodeOf(EditNodeKind.DOUBLE_EXPOSURE)))
    }

    @Test
    fun appliedNodes_excludesUntouchedDefaults_includesHiddenAndPreservesOrder() {
        val base = EditGraph.defaultStudioGraph("content://photo/applied-list")
        assertTrue(EditorAppliedEditsPolicy.appliedNodes(base).isEmpty())

        val exposureId = EditNodeId("node_exposure")
        val wbId = base.nodes.first { it.kind == EditNodeKind.WHITE_BALANCE }.id
        val dehazeNode = EditGraph.defaultNodeForKind(EditNodeKind.DEHAZE, id = EditNodeId("node_dehaze"))
        val withDehaze = base.copy(nodes = base.nodes + dehazeNode)

        // Edit exposure (enabled), hide white balance (even untouched), leave other defaults untouched, edit dehaze
        val edited = withDehaze
            .updateParameter(exposureId, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.8f))
            .toggleNodeEnabled(wbId)
            .updateParameter(dehazeNode.id, EditGraph.PARAM_DEHAZE_STRENGTH, NodeParamValue.FloatValue(0.35f))

        val applied = EditorAppliedEditsPolicy.appliedNodes(edited)
        val expectedOrder = edited.nodes
            .filter { it.id == exposureId || it.id == wbId || it.id == dehazeNode.id }
            .map(EditNode::id)

        assertEquals(expectedOrder, applied.map(EditNode::id))
        assertTrue(applied.any { it.id == wbId && !it.isEnabled })
    }
}
