package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.example.core.imaging.ExportFitEngine
import com.example.core.imaging.ExportFitMode
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportPresetCatalog
import com.example.core.imaging.ExportSharpeningEngine
import com.example.core.imaging.TargetFileSizeSolver
import com.example.core.imaging.WatermarkAnchor
import com.example.core.imaging.WatermarkConfig
import com.example.core.imaging.WatermarkOverlayRenderer
import com.example.core.imaging.WatermarkPreset
import com.example.core.imaging.WatermarkPresetCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase3ExportExtrasTest {

    @Test
    fun exportPresetsAssetContainsAll12RequiredPresets() {
        val ctx = RuntimeEnvironment.getApplication()
        val presets = ExportPresetCatalog.loadPresets(ctx)
        assertEquals(12, presets.size)
        val ids = presets.map { it.id }.toSet()
        listOf(
            "ig_post_4_5",
            "ig_square_1_1",
            "story_reels_9_16",
            "whatsapp",
            "whatsapp_status_9_16",
            "facebook",
            "x_twitter_16_9",
            "youtube_thumb_16_9",
            "linkedin",
            "pinterest_2_3",
            "print_4x6_300dpi",
            "print_a4_300dpi"
        ).forEach { id -> assertTrue("Missing preset $id", id in ids) }

        val wa = presets.first { it.id == "whatsapp" }
        assertEquals(1600, wa.longEdge)
        assertEquals(80, wa.quality)
        val a4 = presets.first { it.id == "print_a4_300dpi" }
        assertEquals(3508, a4.width)
        assertEquals(2480, a4.height)
    }

    @Test
    fun cropToFillFocusPointAndFitWithPaddingProduceExactDimensions() {
        val rectLeft = ExportFitEngine.computeCropSourceRect(2000, 1000, 1000, 1000, focusX = 0f, focusY = 0.5f)
        val rectRight = ExportFitEngine.computeCropSourceRect(2000, 1000, 1000, 1000, focusX = 1f, focusY = 0.5f)
        assertEquals(0, rectLeft.left)
        assertEquals(1000, rectLeft.width())
        assertEquals(1000, rectRight.left)
        assertEquals(2000, rectRight.right)

        val src = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        Canvas(src).drawColor(Color.RED)
        val solid = ExportFitEngine.applyCropOrPad(src, 200, 200, ExportFitMode.FIT_SOLID, 0.5f, 0.5f, Color.BLUE)
        assertEquals(200, solid.width)
        assertEquals(200, solid.height)
        assertEquals(Color.BLUE, solid.getPixel(100, 10))
        assertEquals(Color.RED, solid.getPixel(100, 100))

        val blur = ExportFitEngine.applyCropOrPad(src, 200, 200, ExportFitMode.FIT_BLUR, 0.5f, 0.5f, Color.BLACK)
        assertEquals(200, blur.width)
        assertEquals(200, blur.height)

        val plan = ExportPlanner.computeDimensionPlan(
            sourceWidth = 4000,
            sourceHeight = 3000,
            graph = null,
            options = ExportOptions(targetWidthPx = 1080, targetHeightPx = 1350)
        )
        assertEquals(1080, plan.outputWidth)
        assertEquals(1350, plan.outputHeight)
    }

    @Test
    fun targetFileSizeSolverBinarySearchRespectsFloorAndReturnsBestQuality() {
        // Monotonic synthetic size function: size = quality * 1000 bytes
        val solved = TargetFileSizeSolver.solveQuality(
            targetBytes = 67_500L,
            minQuality = 25,
            maxQuality = 100
        ) { q -> q * 1000L }
        assertTrue(solved.metTarget)
        assertEquals(67, solved.quality)

        // Unreachable tiny target respects minimum floor
        val floored = TargetFileSizeSolver.solveQuality(
            targetBytes = 10_000L,
            minQuality = 25,
            maxQuality = 100
        ) { q -> q * 1000L }
        assertFalse(floored.metTarget)
        assertEquals(25, floored.quality)
    }

    @Test
    fun downscaleSharpeningIsZeroOpWithoutShrinkAndActiveWhenShrinking() {
        assertEquals(0f, ExportSharpeningEngine.computeStrength(1000, 1000), 1e-4f)
        assertEquals(0f, ExportSharpeningEngine.computeStrength(1000, 2000), 1e-4f)
        assertTrue(ExportSharpeningEngine.computeStrength(4000, 1000) > 0.1f)
    }

    @Test
    fun watermarkPresetCodecAndTiledRenderMatchPixelForPixel() {
        val cfg = WatermarkConfig(
            enabled = true,
            text = "© PixelEdge नमस्ते",
            anchor = WatermarkAnchor.BOTTOM_RIGHT,
            sizePct = 0.08f,
            opacity = 0.8f,
            rotationDeg = -10f,
            shadowEnabled = true,
            repeatDiagonal = true
        )
        val encoded = WatermarkPresetCodec.encodePresets(listOf(WatermarkPreset("p1", "Brand HI", cfg)))
        val decoded = WatermarkPresetCodec.decodePresets(encoded)
        assertEquals(1, decoded.size)
        assertEquals("Brand HI", decoded.first().name)
        assertEquals("© PixelEdge नमस्ते", decoded.first().config.text)
        assertTrue(decoded.first().config.repeatDiagonal)
        assertEquals(emptyList<WatermarkPreset>(), WatermarkPresetCodec.decodePresets("{bad"))

        // Render full canvas vs two tiles and assert exact pixel equality
        val ctx = RuntimeEnvironment.getApplication()
        val w = 240
        val h = 160
        val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        WatermarkOverlayRenderer.drawWatermarkOnCanvas(Canvas(full), ctx, cfg, w, h, 0, 0)

        val tiled = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val leftTile = Bitmap.createBitmap(w / 2, h, Bitmap.Config.ARGB_8888)
        val rightTile = Bitmap.createBitmap(w / 2, h, Bitmap.Config.ARGB_8888)
        WatermarkOverlayRenderer.drawWatermarkOnCanvas(Canvas(leftTile), ctx, cfg, w, h, 0, 0)
        WatermarkOverlayRenderer.drawWatermarkOnCanvas(Canvas(rightTile), ctx, cfg, w, h, w / 2, 0)
        val tiledCanvas = Canvas(tiled)
        tiledCanvas.drawBitmap(leftTile, 0f, 0f, null)
        tiledCanvas.drawBitmap(rightTile, (w / 2).toFloat(), 0f, null)

        var nonEmpty = 0
        var mismatches = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = full.getPixel(x, y)
                if (p != 0) nonEmpty++
                if (p != tiled.getPixel(x, y)) mismatches++
            }
        }
        assertTrue("Watermark render must draw visible pixels", nonEmpty > 0)
        assertEquals("Tiled watermark must match full-canvas render exactly", 0, mismatches)
        assertNotNull(WatermarkOverlayRenderer.resolveWatermarkTypeface(ctx, "नमस्ते"))
    }
}
