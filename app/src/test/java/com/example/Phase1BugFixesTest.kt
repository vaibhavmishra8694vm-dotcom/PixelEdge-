package com.example

import com.example.core.gpu.GpuRenderTelemetry
import com.example.core.gpu.PixelEdgeGlRenderer
import com.example.core.gpu.StudioShaders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Phase1BugFixesTest {

    @Test
    fun gpuRenderTelemetry_defaultsIsFatalErrorToFalse() {
        val telemetry = GpuRenderTelemetry(lastError = "Scene framebuffer allocation failed")
        assertFalse("Transient errors must not be marked fatal by default", telemetry.isFatalError)

        val fatal = telemetry.copy(isInitialized = false, isFatalError = true)
        assertTrue(fatal.isFatalError)
    }

    @Test
    fun editorGlCanvas_onlyFallsBackOnFatalErrorsAndAvoidsPauseTrimRace() {
        val src = locateSource("app/src/main/java/com/example/ui/editor/EditorGlCanvas.kt")
        assertTrue(
            "EditorGlCanvas must gate permanent fallback on telemetry.isFatalError",
            src.contains("if (telemetry.isFatalError && telemetry.lastError != null)")
        )
        assertFalse(
            "ON_PAUSE must not queue trimGpuCaches immediately before onPause()",
            src.contains("view.queueEvent { renderer.trimGpuCaches(critical = false) }")
        )
    }

    @Test
    fun pixelEdgeGlRenderer_tracksFailedUploadVersionAndMarksShaderErrorsFatal() {
        val src = locateSource("app/src/main/java/com/example/core/gpu/PixelEdgeGlRenderer.kt")
        assertTrue(src.contains("private var failedUploadVersion: Long = -1L"))
        assertTrue(src.contains("targetVersion != failedUploadVersion"))
        assertTrue(src.contains("isFatalError = true"))
        assertTrue(src.contains("isFatalError = false"))

        // Calling lifecycle helpers without GL context must remain safe
        val renderer = PixelEdgeGlRenderer(preferHalfFloat16Bit = true, maxCachedFbos = 4)
        renderer.clearPendingBitmap()
        renderer.invalidateGlHandles()
        renderer.releaseGlResources()
        assertFalse(renderer.telemetry.value.isFatalError)
    }

    @Test
    fun curveLevelsShader_computesExactLinearHdrHighlightSlope() {
        val shader = StudioShaders.NODE_EVAL_FRAGMENT_SHADER
        val fnStart = shader.indexOf("vec3 applyCurveLevels(")
        val fnEnd = shader.indexOf("vec3 applyWhiteBalance(")
        assertTrue("applyCurveLevels function missing", fnStart >= 0 && fnEnd > fnStart)
        val body = shader.substring(fnStart, fnEnd)

        assertFalse("Old hardcoded 16.0 slope bug must be removed", body.contains("* 16.0"))
        assertTrue(
            "HDR highlight slope must divide by linear input delta",
            body.contains("/ max(inLin1 - inLin0, 0.001)")
        )
    }

    @Test
    fun editorHistorySync_passesActiveToolIdWhenClampingParamIndex() {
        val src = locateSource("app/src/main/java/com/example/ui/editor/EditorHistorySync.kt")
        val clampStart = src.indexOf("stateStore.clampParamIndex(")
        val clampEnd = src.indexOf(")", clampStart)
        assertTrue("clampParamIndex call missing", clampStart >= 0 && clampEnd > clampStart)
        val callBody = src.substring(clampStart, clampEnd)
        assertTrue("clampParamIndex must pass activeToolId", callBody.contains("activeToolId = state.activeToolId"))
    }

    @Test
    fun editorPhotoCanvasSlot_usesPerLaunchCancelFlagForCanvasExpand() {
        val src = locateSource("app/src/main/java/com/example/ui/editor/EditorPhotoCanvasSlot.kt")
        assertTrue(src.contains("val runCancel = AtomicBoolean(false)"))
        assertTrue(src.contains("invokeOnCompletion"))
        assertEquals(
            "Cancel callback must target expandCancelRef.value",
            true,
            src.contains("expandCancelRef.value.set(true)")
        )
    }

    private fun locateSource(pathFromRoot: String): String {
        val relative = pathFromRoot.removePrefix("app/")
        val file = listOf(File(pathFromRoot), File(relative)).firstOrNull { it.exists() }
            ?: error("Could not locate $pathFromRoot")
        return file.readText()
    }
}
