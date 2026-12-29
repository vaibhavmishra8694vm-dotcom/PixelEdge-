package com.example

import com.example.core.gpu.StudioFastShaders
import com.example.core.gpu.StudioShaders
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Phase4TuneAndSliderSmoothnessTest {

    @Test
    fun exposureToneShaders_shortCircuitNeutralSubOperations() {
        val fast = StudioFastShaders.FAST_POINT_OPS_FRAGMENT_SHADER
        val full = StudioShaders.NODE_EVAL_FRAGMENT_SHADER

        listOf(
            "if (abs(p.x) > 0.0005)",
            "if (abs(p.y) > 0.0005)",
            "if (abs(p.w) > 0.0005 || abs(p.z) > 0.0005)",
            "if (abs(p.w) > 0.0005)",
            "if (abs(p.z) > 0.0005)",
            "if (abs(p2.x) > 0.0005)",
            "if (abs(p2.y) > 0.0005)"
        ).forEach { guard ->
            assertTrue("StudioFastShaders missing neutral guard: $guard", fast.contains(guard))
            assertTrue("StudioShaders missing neutral guard: $guard", full.contains(guard))
        }
    }

    @Test
    fun studioFastShaders_shortCircuitsNeutralWhiteBalanceAndColorAndVignette() {
        val fast = StudioFastShaders.FAST_POINT_OPS_FRAGMENT_SHADER
        assertTrue(fast.contains("if (abs(p.x) <= 0.0005 && abs(p.y) <= 0.0005) return max(rgb, vec3(0.0));"))
        assertTrue(fast.contains("if (abs(p.x) > 0.0005 || abs(p.y) > 0.0005)"))
        assertTrue(fast.contains("if (abs(warm) > 0.0005)"))
        assertTrue(fast.contains("if (abs(p.x) <= 0.0005)"))
    }

    @Test
    fun editorToolActionBarAndScreen_wireDistinctDragStartAndEndHooks() {
        val screenSrc = locateSource("app/src/main/java/com/example/ui/editor/EditorScreen.kt")
        assertTrue(screenSrc.contains("onDragStart = viewModel::beginParameterDragSession"))
        assertTrue(screenSrc.contains("onDragEnd = viewModel::endParameterDragSession"))

        val barSrc = locateSource("app/src/main/java/com/example/ui/editor/EditorToolActionBar.kt")
        assertTrue(barSrc.contains("onDragStart: () -> Unit = onDragSessionBoundary"))
        assertTrue(barSrc.contains("onDragEnd: () -> Unit = onDragSessionBoundary"))
        assertTrue(barSrc.contains("onDragStart = onDragStart"))
        assertTrue(barSrc.contains("onDragEnd = onDragEnd"))
        assertTrue("Fallback Slider must start drag session", barSrc.contains("sliderDragging.value = true"))
        assertTrue("Fallback Slider must end drag session", barSrc.contains("sliderDragging.value = false"))
    }

    @Test
    fun editorValueRuler_usesVsyncBatchingLocalDragStateAndPrecomputedMetrics() {
        val src = locateSource("app/src/main/java/com/example/ui/editor/EditorValueRuler.kt")
        assertTrue(src.contains("import androidx.compose.runtime.withFrameNanos"))
        assertTrue(src.contains("var liveDragValue by remember(spec.key)"))
        assertTrue(src.contains("LaunchedEffect(isDraggingRuler)"))
        assertTrue(src.contains("withFrameNanos {"))
        assertTrue(src.contains("fun flushPendingDispatch()"))
        assertTrue(src.contains("val rulerMetrics = remember(density)"))
        assertTrue(src.contains("val changedFlags = remember(selectedNode, params, selectedCurveChannel, selectedSelectivePointIndex)"))
        assertTrue(src.contains("alpha = distanceFade"))
        assertFalse("Unused fadeEdgeColor must not remain", src.contains("fadeEdgeColor"))
    }

    @Test
    fun editorLayerSelectionController_startsDragSessionCachesStaticParamsAndSkipsNoOpGraph() {
        val src = locateSource("app/src/main/java/com/example/ui/editor/EditorLayerSelectionController.kt")
        assertTrue(src.contains("fun beginParameterDragSession()"))
        assertTrue(src.contains("isDragging = true"))
        assertTrue(src.contains("isDragging = false"))
        assertTrue(src.contains("private fun resolveParamsCached("))
        assertTrue(src.contains("node.kind == EditNodeKind.CURVE || node.kind == EditNodeKind.SELECTIVE_POINTS"))
        assertTrue(src.contains("if (nextGraph === graph || nextGraph == graph) return"))

        val vmSrc = locateSource("app/src/main/java/com/example/ui/editor/EditorViewModel.kt")
        assertTrue(vmSrc.contains("fun beginParameterDragSession() = layerController.beginParameterDragSession()"))
    }

    @Test
    fun editorHistorySync_skipsUnrelatedNodeDecodingDuringDrag() {
        val src = locateSource("app/src/main/java/com/example/ui/editor/EditorHistorySync.kt")
        assertTrue(src.contains("if (isDragging && selectedKind != EditNodeKind.SELECTIVE_POINTS)"))
        assertTrue(src.contains("if (isDragging && selectedKind != EditNodeKind.HEAL_RETOUCH)"))
        assertTrue(src.contains("if (isDragging &&"))
        assertTrue(src.contains("validSelected == state.selectedNodeId &&"))
    }

    @Test
    fun editorCanvasGestureModifier_skipsSubThresholdHorizontalJitter() {
        val src = locateSource("app/src/main/java/com/example/ui/editor/EditorCanvasGestureModifier.kt")
        assertTrue(src.contains("kotlin.math.abs(nextVal - lastAppliedValue) <= (spec.max - spec.min) * 0.0002f"))
    }

    private fun locateSource(pathFromRoot: String): String {
        val relative = pathFromRoot.removePrefix("app/")
        val file = listOf(File(pathFromRoot), File(relative)).firstOrNull { it.exists() }
            ?: error("Could not locate $pathFromRoot")
        return file.readText()
    }
}
