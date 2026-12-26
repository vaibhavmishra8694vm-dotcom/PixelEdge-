package com.example

import com.example.core.gpu.GlCurveLutTexture
import com.example.core.gpu.GlFramebufferPool
import com.example.core.gpu.GlFramebufferTarget
import com.example.core.gpu.GlMaskComposer
import com.example.core.gpu.GlMaskTextureCache
import com.example.core.gpu.GlOverlayTexture
import com.example.core.gpu.PixelEdgeGlRenderer
import com.example.core.gpu.RenderTargetPrecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GlContextInvalidationTest {

    @Test
    fun framebufferPool_invalidateAll_clearsEntriesWithoutCallingGlDelete() {
        val pool = GlFramebufferPool(maxCapacity = 4)
        pool.seedForTest(
            "scene",
            GlFramebufferTarget(
                fboId = 1,
                textureId = 2,
                width = 640,
                height = 480,
                precision = RenderTargetPrecision.RGBA16F_LINEAR
            )
        )
        pool.seedForTest(
            "node_1",
            GlFramebufferTarget(
                fboId = 2,
                textureId = 3,
                width = 640,
                height = 480,
                precision = RenderTargetPrecision.RGBA16F_LINEAR
            )
        )
        assertEquals(2, pool.activeCount())

        // In JVM unit tests, any GLES30.glDelete* call throws RuntimeException("Stub!").
        pool.invalidateAll()

        assertEquals(0, pool.activeCount())
        assertEquals(0L, pool.totalPooledBytes())
    }

    @Test
    fun textureCachesAndRenderer_invalidateWithoutCallingGlDelete() {
        val maskCache = GlMaskTextureCache(maxEntries = 4)
        val maskComposer = GlMaskComposer(maxCachedMaskFbos = 4)
        val curveLut = GlCurveLutTexture()
        val overlay = GlOverlayTexture()
        val renderer = PixelEdgeGlRenderer(
            preferHalfFloat16Bit = true,
            maxCachedFbos = 4
        )

        maskCache.invalidateAll()
        maskComposer.invalidateAll()
        curveLut.invalidate()
        overlay.invalidate()
        renderer.invalidateGlHandles()

        assertEquals(0, curveLut.currentTextureIdForTest)
        assertEquals(Long.MIN_VALUE, curveLut.lastFingerprintForTest)
        assertEquals(0, overlay.currentTextureIdForTest)
        assertEquals(0, overlay.currentFallbackTextureIdForTest)
    }

    @Test
    fun resolveSourceUploadSelection_recoversLastUploadedAfterContextReset() {
        val selection = PixelEdgeGlRenderer.resolveSourceUploadSelection(
            hasNewVersion = true,
            sourceTextureValid = false,
            pendingBitmap = null,
            pendingLinear = null,
            lastUploadedBitmap = "last_bmp",
            lastUploadedLinear = "last_raw"
        )
        assertEquals("last_bmp", selection.bitmap)
        assertEquals("last_raw", selection.linear)
    }

    @Test
    fun resolveSourceUploadSelection_doesNotLeakPreviousRawOntoNewJpeg() {
        val selection = PixelEdgeGlRenderer.resolveSourceUploadSelection(
            hasNewVersion = true,
            sourceTextureValid = true,
            pendingBitmap = "new_jpeg",
            pendingLinear = null,
            lastUploadedBitmap = "old_raw_preview",
            lastUploadedLinear = "old_raw_linear"
        )
        assertEquals("new_jpeg", selection.bitmap)
        assertNull(selection.linear)
    }

    @Test
    fun resolveSourceUploadSelection_steadyFrameSkipsUploadAndInvalidTextureRecovers() {
        val steady = PixelEdgeGlRenderer.resolveSourceUploadSelection(
            hasNewVersion = false,
            sourceTextureValid = true,
            pendingBitmap = null,
            pendingLinear = null,
            lastUploadedBitmap = "bmp",
            lastUploadedLinear = "raw"
        )
        assertNull(steady.bitmap)
        assertNull(steady.linear)

        val invalid = PixelEdgeGlRenderer.resolveSourceUploadSelection(
            hasNewVersion = false,
            sourceTextureValid = false,
            pendingBitmap = null,
            pendingLinear = null,
            lastUploadedBitmap = "bmp",
            lastUploadedLinear = "raw"
        )
        assertEquals("bmp", invalid.bitmap)
        assertEquals("raw", invalid.linear)
    }

    @Test
    fun onSurfaceCreated_invalidatesOldHandlesBeforeCompilingAndNeverDeletesStaleIds() {
        val candidates = listOf(
            File("app/src/main/java/com/example/core/gpu/PixelEdgeGlRenderer.kt"),
            File("src/main/java/com/example/core/gpu/PixelEdgeGlRenderer.kt")
        )
        val sourceFile = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate PixelEdgeGlRenderer.kt")
        val text = sourceFile.readText()
        val start = text.indexOf("override fun onSurfaceCreated(")
        val end = text.indexOf("override fun onSurfaceChanged(")
        assertTrue("onSurfaceCreated block missing", start >= 0 && end > start)

        val body = text.substring(start, end)
        val invalidateIdx = body.indexOf("invalidateGlHandles()")
        val firstCompileIdx = body.indexOf("GlShaderProgram.compileAndLink(")
        assertTrue("onSurfaceCreated must call invalidateGlHandles() before compiling", invalidateIdx in 0 until firstCompileIdx)

        assertTrue("Must not release old pass1Program in onSurfaceCreated", !body.contains("pass1Program?.release()"))
        assertTrue("Must not release old maskComposeProgram in onSurfaceCreated", !body.contains("maskComposeProgram?.release()"))
        assertTrue("Must not release old nodeEvalProgram in onSurfaceCreated", !body.contains("nodeEvalProgram?.release()"))
        assertTrue("Must not release old pass2Program in onSurfaceCreated", !body.contains("pass2Program?.release()"))
        assertTrue("Must not call fboPool.releaseAll() in onSurfaceCreated", !body.contains("fboPool.releaseAll()"))
        assertTrue("Must not call maskComposer.releaseAll() in onSurfaceCreated", !body.contains("maskComposer.releaseAll()"))
        assertTrue("Must not call curveLutTexture.release() in onSurfaceCreated", !body.contains("curveLutTexture.release()"))
        assertTrue("Must not call overlayTexture.release() in onSurfaceCreated", !body.contains("overlayTexture.release()"))
    }
}
