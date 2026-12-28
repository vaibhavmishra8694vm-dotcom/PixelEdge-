package com.example

import com.example.core.gpu.PixelEdgeGlRenderer
import com.example.core.gpu.StudioOpticalShaders
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Phase2SmoothnessOptimizationsTest {

    @Test
    fun renderLoop_throttlesTelemetryAndRemovesUnconditionalRequestRender() {
        val rendererSrc = locateSource("app/src/main/java/com/example/core/gpu/PixelEdgeGlRenderer.kt")
        assertTrue(rendererSrc.contains("fun setTelemetryHudEnabled(enabled: Boolean)"))
        assertTrue(rendererSrc.contains("TELEMETRY_HUD_INTERVAL_NS"))
        assertTrue(rendererSrc.contains("if (structuralChanged || hudDue)"))

        val canvasSrc = locateSource("app/src/main/java/com/example/ui/editor/EditorGlCanvas.kt")
        assertTrue(canvasSrc.contains("showTelemetryHud: Boolean = false"))
        assertTrue(canvasSrc.contains("renderer.setTelemetryHudEnabled(showTelemetryHud)"))
        val updateStart = canvasSrc.indexOf("update = { view ->")
        val updateEnd = canvasSrc.indexOf("}", canvasSrc.indexOf("if (glSurfaceViewRef !== view)", updateStart) + 1)
        assertTrue("AndroidView update block missing", updateStart >= 0 && updateEnd > updateStart)
        val updateBody = canvasSrc.substring(updateStart, updateEnd)
        assertTrue(
            "update block must only requestRender when binding a new GLSurfaceView instance",
            updateBody.contains("if (glSurfaceViewRef !== view)") && updateBody.contains("view.requestRender()")
        )

        val renderer = PixelEdgeGlRenderer(preferHalfFloat16Bit = true, maxCachedFbos = 4)
        renderer.setTelemetryHudEnabled(true)
        renderer.setTelemetryHudEnabled(false)
        assertFalse(renderer.telemetry.value.isInitialized)
    }

    @Test
    fun framebufferPool_salvagesMatchingEvictedTargetsInsteadOfReallocating() {
        val poolSrc = locateSource("app/src/main/java/com/example/core/gpu/GlFramebufferPool.kt")
        assertTrue(poolSrc.contains("recycleWidth: Int"))
        assertTrue(poolSrc.contains("recycleHeight: Int"))
        assertTrue(poolSrc.contains("recyclePrecision: RenderTargetPrecision?"))
        assertTrue(poolSrc.contains("val created = recycled ?:"))
    }

    @Test
    fun hotRenderPath_hasNoGlIsTextureStalls() {
        val files = listOf(
            "app/src/main/java/com/example/core/gpu/PixelEdgeGlRenderer.kt",
            "app/src/main/java/com/example/core/gpu/GlMaskComposer.kt",
            "app/src/main/java/com/example/core/gpu/GlCurveLutTexture.kt",
            "app/src/main/java/com/example/core/gpu/GlOverlayTexture.kt",
            "app/src/main/java/com/example/core/gpu/GlMaskTexture.kt"
        )
        for (path in files) {
            val src = locateSource(path)
            assertFalse("Unexpected GLES30.glIsTexture call in $path", src.contains("glIsTexture("))
        }
    }

    @Test
    fun editorHistorySync_defersSavedStateSerializationDuringActiveDragsAndFlushesOnEnd() {
        val syncSrc = locateSource("app/src/main/java/com/example/ui/editor/EditorHistorySync.kt")
        assertTrue(syncSrc.contains("if (!isDragging)"))
        assertTrue(syncSrc.contains("if (validSelected != state.selectedNodeId || validParamIdx != state.selectedParamIndex)"))

        val controllerSrc = locateSource("app/src/main/java/com/example/ui/editor/EditorLayerSelectionController.kt")
        val endDragIdx = controllerSrc.indexOf("fun endParameterDragSession()")
        val endDragBody = controllerSrc.substring(endDragIdx, controllerSrc.indexOf("fun onGestureStarted(", endDragIdx))
        assertTrue(endDragBody.contains("stateStore.saveGraphAndCompare("))

        val endGestureIdx = controllerSrc.indexOf("fun onGestureEnded()")
        val endGestureBody = controllerSrc.substring(endGestureIdx, controllerSrc.indexOf("fun hideParamHud(", endGestureIdx))
        assertTrue(endGestureBody.contains("stateStore.saveGraphAndCompare("))
    }

    @Test
    fun lensBlurShader_usesPrecomputedDirectionTablesInsteadOfPerTapTrig() {
        val glsl = StudioOpticalShaders.OPTICAL_FUNCTIONS_GLSL
        val fnStart = glsl.indexOf("vec3 applyLensBlur(")
        val fnEnd = glsl.indexOf("vec3 applyMotionBlur(")
        assertTrue("applyLensBlur missing", fnStart >= 0 && fnEnd > fnStart)
        val body = glsl.substring(fnStart, fnEnd)

        assertTrue(body.contains("const vec2 hexDirs[6]"))
        assertTrue(body.contains("const vec2 circDirs[12]"))
        assertFalse("Inner lens blur loop must not compute cos(th)", body.contains("cos(th)"))
        assertFalse("Inner lens blur loop must not compute sin(th)", body.contains("sin(th)"))
    }

    @Test
    fun glOverlayTexture_reusesScratchByteBufferAndRestoresUnpackAlignment() {
        val src = locateSource("app/src/main/java/com/example/core/gpu/GlOverlayTexture.kt")
        assertTrue(src.contains("acquireScratchByteBuffer("))
        assertTrue(src.contains("GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)"))
    }

    private fun locateSource(pathFromRoot: String): String {
        val relative = pathFromRoot.removePrefix("app/")
        val file = listOf(File(pathFromRoot), File(relative)).firstOrNull { it.exists() }
            ?: error("Could not locate $pathFromRoot")
        return file.readText()
    }
}
