package com.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.core.common.AppResult
import com.example.core.common.DefaultDispatcherProvider
import com.example.core.gpu.ImageTileSpec
import com.example.core.gpu.OffscreenTileRenderer
import com.example.core.gpu.PixelRect
import com.example.core.graph.EditGraph
import com.example.core.imaging.ColorSpaceManager
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.InputColorProfile
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.LinearRgba16FBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-side GLES 3.0 smoke test exercising offscreen EGL initialization, `GL_RGBA16F` texture
 * upload, single-tile EditGraph evaluation, and honest 16-bit readback behavior.
 */
@RunWith(AndroidJUnit4::class)
class GlPipelineSmokeTest {

    @Test
    fun offscreenRendererInitializesUploads16FTextureAndRendersOneTile() = runBlocking {
        val width = 64
        val height = 64
        val linear = LinearRgba16FBuffer.allocateDirect(width, height)
        val half = linear.halfFloatRgba
        val oneHalf = HalfFloatCodec.floatToHalf(1.0f)
        val midHalf = HalfFloatCodec.floatToHalf(0.5f)
        for (i in 0 until width * height) {
            val idx = i * 4
            half.put(idx, midHalf)
            half.put(idx + 1, midHalf)
            half.put(idx + 2, midHalf)
            half.put(idx + 3, oneHalf)
        }
        half.position(0)

        val renderer = OffscreenTileRenderer(DefaultDispatcherProvider())
        val rect = PixelRect(0, 0, width, height)
        val tileSpec = ImageTileSpec(
            tileIndex = 0,
            row = 0,
            col = 0,
            coreRect = rect,
            paddedRect = rect
        )
        val transform = ColorSpaceManager.buildTransform(
            inputProfile = InputColorProfile.RAW_LINEAR,
            outputTarget = DisplayColorTarget.SRGB_DISPLAY,
            enableSceneToneMapping = true
        )
        val graph = EditGraph.defaultStudioGraph("androidtest://gl_smoke.dng")

        val result = renderer.withExportSession { session ->
            val bitmapRes = session.renderTileFromLinearRgba16F(
                sourceLinear = linear,
                tileSpec = tileSpec,
                transform = transform,
                preferHalfFloat16Bit = true,
                editGraph = graph,
                fullOutputWidth = width,
                fullOutputHeight = height
            )
            assertTrue("Expected tile render success, got $bitmapRes", bitmapRes is AppResult.Success)
            val bmp = (bitmapRes as AppResult.Success).data
            try {
                assertEquals(width, bmp.width)
                assertEquals(height, bmp.height)
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }

            // Also verify 16-bit readback either returns genuine 16-bit RGB or fails loudly
            val u16Res = session.renderTileToU16Rgb(
                sourceBitmap = null,
                sourceLinear = linear,
                tileSpec = tileSpec,
                transform = transform,
                preferHalfFloat16Bit = true,
                editGraph = graph,
                fullOutputWidth = width,
                fullOutputHeight = height
            )
            when (u16Res) {
                is AppResult.Success -> assertEquals(width * height * 3, u16Res.data.size)
                is AppResult.Error -> assertFalse(
                    "Expected honest GL_HALF_FLOAT error message, got: ${u16Res.message}",
                    u16Res.message.isBlank()
                )
                AppResult.Loading -> error("Unexpected Loading state")
            }
            AppResult.Success(Unit)
        }
        assertTrue("GL smoke session failed: $result", result is AppResult.Success)
    }
}
