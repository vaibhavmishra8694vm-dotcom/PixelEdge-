package com.example

import com.example.core.gpu.CompiledGpuNode
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.gpu.GlFramebufferTarget
import com.example.core.gpu.MaskGpuPayload
import com.example.core.gpu.PixelEdgeGlRenderer
import com.example.core.gpu.RenderTargetPrecision
import com.example.core.gpu.StudioFastShaders
import com.example.core.graph.EditNodeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Phase3SnapseedSmoothnessTest {

    @Test
    fun computeInteractiveDimensions_downscalesLargePreviewsAndPreservesAspectRatio() {
        val (lw, lh) = PixelEdgeGlRenderer.computeInteractiveDimensions(3072, 2048, 1080)
        assertEquals(1080, lw)
        assertEquals(720, lh)

        val (pw, ph) = PixelEdgeGlRenderer.computeInteractiveDimensions(2048, 3072, 1080)
        assertEquals(720, pw)
        assertEquals(1080, ph)

        // Already <= cap -> untouched
        val (sw, sh) = PixelEdgeGlRenderer.computeInteractiveDimensions(960, 640, 1080)
        assertEquals(960, sw)
        assertEquals(640, sh)
    }

    @Test
    fun isFusablePointOp_acceptsOnlyUnmaskedNormalBlendSupportedPointOps() {
        val exposure = node(EditGraphGpuBridge.SHADER_KIND_EXPOSURE_TONE)
        val wb = node(EditGraphGpuBridge.SHADER_KIND_WHITE_BALANCE)
        val grade = node(EditGraphGpuBridge.SHADER_KIND_COLOR_GRADE)
        val colour = node(EditGraphGpuBridge.SHADER_KIND_COLOUR)
        val vignette = node(EditGraphGpuBridge.SHADER_KIND_VIGNETTE)

        assertTrue(PixelEdgeGlRenderer.isFusablePointOp(exposure))
        assertTrue(PixelEdgeGlRenderer.isFusablePointOp(wb))
        assertTrue(PixelEdgeGlRenderer.isFusablePointOp(grade))
        assertTrue(PixelEdgeGlRenderer.isFusablePointOp(colour))
        assertTrue(PixelEdgeGlRenderer.isFusablePointOp(vignette))

        // Rejects non-normal blend mode, masks, layer masks, and spatial/complex shaders
        assertFalse(PixelEdgeGlRenderer.isFusablePointOp(exposure.copy(blendModeId = 2)))
        assertFalse(PixelEdgeGlRenderer.isFusablePointOp(exposure.copy(mask = MaskGpuPayload(maskType = 1, inverted = 0f, feather = 0.5f))))
        assertFalse(PixelEdgeGlRenderer.isFusablePointOp(exposure.copy(layerMask = MaskGpuPayload(maskType = 1, inverted = 0f, feather = 0.5f))))
        assertFalse(PixelEdgeGlRenderer.isFusablePointOp(node(EditGraphGpuBridge.SHADER_KIND_LENS_BLUR)))
        assertFalse(PixelEdgeGlRenderer.isFusablePointOp(node(EditGraphGpuBridge.SHADER_KIND_CURVE_LEVELS)))
        assertFalse(PixelEdgeGlRenderer.isFusablePointOp(node(EditGraphGpuBridge.SHADER_KIND_HDR_SCAPE)))
    }

    @Test
    fun r8MaskTarget_usesOneBytePerPixel_eightTimesSmallerThanRgba16F() {
        val w = 2048
        val h = 1536
        val fp16 = GlFramebufferTarget(1, 1, w, h, RenderTargetPrecision.RGBA16F_LINEAR)
        val r8 = GlFramebufferTarget(2, 2, w, h, RenderTargetPrecision.R8_MASK)

        assertEquals(fp16.estimatedBytes, r8.estimatedBytes * 8L)

        val composerSrc = locateSource("app/src/main/java/com/example/core/gpu/GlMaskComposer.kt")
        assertTrue(composerSrc.contains("preferredPrecision = RenderTargetPrecision.R8_MASK"))
    }

    @Test
    fun studioFastShaders_fusesPointOpsWithCompactShaderAndNoHeavySamplers() {
        val glsl = StudioFastShaders.FAST_POINT_OPS_FRAGMENT_SHADER
        assertTrue(glsl.contains("#version 300 es"))
        assertTrue(glsl.contains("fastExposureTone"))
        assertTrue(glsl.contains("fastWhiteBalance"))
        assertTrue(glsl.contains("fastColorGrade"))
        assertTrue(glsl.contains("fastColour"))
        assertTrue(glsl.contains("fastVignette"))
        assertFalse("Compact shader must not include healing arrays", glsl.contains("uHealGeom"))
        assertFalse("Compact shader must not include selective arrays", glsl.contains("uSelectiveGeom"))
    }

    @Test
    fun editorGlCanvas_usesSynchronousSideEffectAndSettleRefine() {
        val src = locateSource("app/src/main/java/com/example/ui/editor/EditorGlCanvas.kt")
        assertTrue(src.contains("SideEffect {"))
        assertTrue(src.contains("GlCanvasSyncTracker"))
        assertTrue(src.contains("settleRefineRunnable"))
        assertTrue(src.contains("renderer.setInteractivePreview(isInteracting)"))
        assertFalse("Hot-path LaunchedEffect(scale, offset) must be removed", src.contains("LaunchedEffect(scale, offset)"))
        assertFalse("Hot-path LaunchedEffect(editGraph", src.contains("LaunchedEffect(editGraph"))
    }

    @Test
    fun editorProjectController_avoidsDuplicatePendingStatusUpdatesDuringDrags() {
        val src = locateSource("app/src/main/java/com/example/ui/editor/EditorProjectController.kt")
        assertTrue(src.contains("if (uiState.value.draftSaveStatus != DraftAutoSaveStatus.PENDING)"))
        val schedStart = src.indexOf("fun scheduleDebouncedDraftSave(")
        val schedEnd = src.indexOf("private suspend fun persistDraftToRoom(")
        val body = src.substring(schedStart, schedEnd)
        val delayIdx = body.indexOf("delay(AUTO_SAVE_DEBOUNCE_MS)")
        val mintIdx = body.indexOf("mintDraftToken(")
        assertTrue("mintDraftToken must happen after debounce delay", mintIdx > delayIdx && delayIdx > 0)
    }

    private fun node(kindId: Int): CompiledGpuNode = CompiledGpuNode(
        nodeId = EditNodeId("n_$kindId"),
        shaderKindId = kindId,
        opacity = 1f,
        blendModeId = 0,
        p0 = 0f,
        p1 = 0f,
        p2 = 0f,
        p3 = 0f,
        cumulativeFingerprint = kindId.toLong()
    )

    private fun locateSource(pathFromRoot: String): String {
        val relative = pathFromRoot.removePrefix("app/")
        val file = listOf(File(pathFromRoot), File(relative)).firstOrNull { it.exists() }
            ?: error("Could not locate $pathFromRoot")
        return file.readText()
    }
}
