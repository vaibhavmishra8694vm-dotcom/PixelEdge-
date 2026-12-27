package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.EditGraph
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.HslBand
import com.example.core.imaging.LookNodeRecipe
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.LookPreviewSwatch
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.core.imaging.StudioLookThumbnailEngine
import com.example.core.imaging.StyleToolCatalog
import com.example.core.imaging.WatermarkOverlayRenderer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.Modifier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class Step7bUiThumbnailsThreadSafetyTest {

    // --- BUG-049: Logo import on Dispatchers.IO with downsampled decoding ---

    @Test
    fun bug049_computeInSampleSize_scalesPowerOfTwoAndGuardsInvalid() {
        assertEquals(1, WatermarkOverlayRenderer.computeInSampleSize(0, 1000, 1024))
        assertEquals(1, WatermarkOverlayRenderer.computeInSampleSize(1024, 512, 1024))
        assertEquals(1, WatermarkOverlayRenderer.computeInSampleSize(1500, 900, 1024))
        assertEquals(2, WatermarkOverlayRenderer.computeInSampleSize(2048, 2048, 1024))
        assertEquals(4, WatermarkOverlayRenderer.computeInSampleSize(4096, 3000, 1024))
        assertEquals(4, WatermarkOverlayRenderer.computeInSampleSize(5000, 2000, 1024))
        assertEquals(8, WatermarkOverlayRenderer.computeInSampleSize(8192, 4096, 1024))
    }

    @Test
    fun bug049_importLogoToPrivateStorage_downsamplesAndWritesPng() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val srcFile = File(context.cacheDir, "big_logo_test.png")
        val largeBmp = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
        largeBmp.eraseColor(Color.RED)
        FileOutputStream(srcFile).use { fos ->
            assertTrue(largeBmp.compress(Bitmap.CompressFormat.PNG, 100, fos))
        }
        largeBmp.recycle()

        val savedPath = WatermarkOverlayRenderer.importLogoToPrivateStorage(context, Uri.fromFile(srcFile))
        try {
            assertNotNull(savedPath)
            val savedFile = File(savedPath!!)
            assertTrue(savedFile.exists() && savedFile.length() > 0L)
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(savedPath, opts)
            assertTrue(opts.outWidth <= 1024 && opts.outHeight <= 1024)
            assertTrue(opts.outWidth > 0 && opts.outHeight > 0)
        } finally {
            WatermarkOverlayRenderer.deleteLogoFile(savedPath)
            srcFile.delete()
        }
    }

    @Test
    fun bug049_exportExtrasComponents_importsLogoOnIoDispatcher() {
        val file = listOf(
            File("app/src/main/java/com/example/ui/editor/ExportExtrasComponents.kt"),
            File("src/main/java/com/example/ui/editor/ExportExtrasComponents.kt")
        ).firstOrNull { it.exists() }
        assertNotNull("ExportExtrasComponents.kt not found", file)
        val source = file!!.readText()
        val pickerIdx = source.indexOf("val logoPicker =")
        assertTrue(pickerIdx >= 0)
        val block = source.substring(pickerIdx, (pickerIdx + 700).coerceAtMost(source.length))
        assertTrue("logoPicker must use withContext(Dispatchers.IO)", block.contains("withContext(Dispatchers.IO)"))
        assertTrue("logoPicker must invoke importLogoToPrivateStorage inside IO block", block.contains("importLogoToPrivateStorage(appContext"))
    }

    // --- BUG-056: Thread-safe shared caches ---

    @Test
    fun bug056_styleToolCatalog_concurrentAccessIsSafeAndCanonical() {
        StyleToolCatalog.clearCacheForTest()
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val done = CountDownLatch(8)
        val error = AtomicReference<Throwable?>(null)
        val results = arrayOfNulls<List<com.example.core.imaging.StyleToolPreset>>(8)

        repeat(8) { idx ->
            pool.submit {
                try {
                    start.await()
                    results[idx] = StyleToolCatalog.stylesForKind(EditNodeKind.DRAMA)
                } catch (t: Throwable) {
                    error.compareAndSet(null, t)
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        pool.shutdownNow()

        assertNull(error.get())
        val first = results[0]
        assertNotNull(first)
        assertTrue(first!!.isNotEmpty())
        results.forEach { assertSame(first, it) }
    }

    @Test
    fun bug056_maskModels_cachedDecodedGridIsVolatileAndThreadSafe() {
        val subjField = MaskComponent.SubjectSegmentation::class.java.getDeclaredField("cachedDecodedGrid")
        val wandField = MaskComponent.MagicWand::class.java.getDeclaredField("cachedDecodedGrid")
        assertTrue("SubjectSegmentation.cachedDecodedGrid must be volatile", Modifier.isVolatile(subjField.modifiers))
        assertTrue("MagicWand.cachedDecodedGrid must be volatile", Modifier.isVolatile(wandField.modifiers))

        val subj = MaskComponent.SubjectSegmentation()
        val pool = Executors.newFixedThreadPool(4)
        val error = AtomicReference<Throwable?>(null)
        val done = CountDownLatch(4)
        repeat(4) {
            pool.submit {
                try {
                    val alpha = subj.decodedAlphaOrFallback()
                    assertEquals(subj.maskWidth * subj.maskHeight, alpha.size)
                } catch (t: Throwable) {
                    error.compareAndSet(null, t)
                } finally {
                    done.countDown()
                }
            }
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertNull(error.get())
    }

    // --- BUG-057: StudioLookThumbnailEngine cache key, fingerprint, Yellow hue bucket, recycle ---

    @Test
    fun bug057_cacheKey_includesClampedQuantizedStrength() {
        val kHalf = StudioLookThumbnailEngine.cacheKey("srcA", "look_1", 0.5f)
        val kFull = StudioLookThumbnailEngine.cacheKey("srcA", "look_1", 1.0f)
        val kZero = StudioLookThumbnailEngine.cacheKey("srcA", "look_1", 0.0f)
        assertNotEquals(kHalf, kFull)
        assertNotEquals(kZero, kHalf)
        assertEquals(
            StudioLookThumbnailEngine.cacheKey("srcA", "look_1", StudioLookEngine.MAX_LOOK_STRENGTH),
            StudioLookThumbnailEngine.cacheKey("srcA", "look_1", 99f)
        )
    }

    @Test
    fun bug057_sourceKeyAndCaching_distinguishBitmapsAndStrengthsWithoutRawIdentityHashCode() = runBlocking {
        StudioLookThumbnailEngine.clearCache()
        val bmpA = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val bmpB = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        try {
            assertNotEquals(
                StudioLookThumbnailEngine.sourceKeyForBitmap(bmpA),
                StudioLookThumbnailEngine.sourceKeyForBitmap(bmpB)
            )
            val look = StudioLookPreset(
                id = "test_exposure",
                name = "Test",
                subtitle = "Test look",
                category = LookPackCategory.FILM_COLOR,
                isBuiltIn = false,
                swatch = LookPreviewSwatch(0xFF111111L, 0xFF666666L, 0xFFEEEEEEL),
                nodeRecipes = mapOf(
                    EditNodeKind.EXPOSURE_TONE to LookNodeRecipe(
                        kind = EditNodeKind.EXPOSURE_TONE,
                        parameters = mapOf(
                            EditGraph.PARAM_EXPOSURE_EV to NodeParamValue.FloatValue(1.0f)
                        )
                    )
                )
            )
            val thumbHalf = StudioLookThumbnailEngine.renderThumbnail(bmpA, look, strength = 0.5f)
            val thumbFull = StudioLookThumbnailEngine.renderThumbnail(bmpA, look, strength = 1.0f)
            assertNotNull(thumbHalf)
            assertNotNull(thumbFull)
            assertSame(thumbHalf, StudioLookThumbnailEngine.getCachedThumbnail(bmpA, look.id, strength = 0.5f))
            assertSame(thumbFull, StudioLookThumbnailEngine.getCachedThumbnail(bmpA, look.id, strength = 1.0f))
            assertNull(StudioLookThumbnailEngine.getCachedThumbnail(bmpA, look.id, strength = 0.2f))
        } finally {
            StudioLookThumbnailEngine.clearCache()
            bmpA.recycle()
            bmpB.recycle()
        }
    }

    @Test
    fun bug057_hslBandIndex_mapsYellowAndAllCanonicalBandsCorrectly() {
        for (band in HslBand.entries) {
            assertEquals(
                "Hue ${band.centerHueDeg} should map to ${band.name}",
                band.ordinal,
                StudioLookThumbnailEngine.hslBandIndexForHue(band.centerHueDeg)
            )
        }
        // Explicitly verify pure yellow (60 deg) maps to YELLOW (2), NOT ORANGE (1)
        assertEquals(HslBand.YELLOW.ordinal, StudioLookThumbnailEngine.hslBandIndexForHue(60f))
        assertEquals(HslBand.YELLOW.ordinal, StudioLookThumbnailEngine.hslBandIndexForHue(58f))

        // Verify HSL evaluation actually applies YELLOW band adjustment to pure yellow pixels
        val yellowPixel = Color.rgb(255, 255, 0)
        val hslList = ColorGradingEngine.defaultHslList().toMutableList()
        hslList[HslBand.YELLOW.ordinal * 3 + 2] = -1.0f // darken Yellow luminance only
        val yellowLook = StudioLookPreset(
            id = "yellow_darken",
            name = "Yellow Darken",
            subtitle = "Darken yellow",
            category = LookPackCategory.FILM_COLOR,
            isBuiltIn = false,
            swatch = LookPreviewSwatch(0xFF332200L, 0xFFEAB308L, 0xFFFFF7CCL),
            nodeRecipes = mapOf(
                EditNodeKind.HSL_MIXER to LookNodeRecipe(
                    kind = EditNodeKind.HSL_MIXER,
                    parameters = mapOf(
                        EditGraph.PARAM_HSL_BANDS to NodeParamValue.FloatListValue(hslList)
                    )
                )
            )
        )
        val out = StudioLookThumbnailEngine.evaluatePixels(
            srcPixels = intArrayOf(yellowPixel),
            width = 1,
            height = 1,
            look = yellowLook,
            strength = 1.0f
        )
        assertTrue(
            "Expected yellow pixel to darken when YELLOW luminance band is -1.0",
            Color.red(out[0]) < 245 && Color.green(out[0]) < 245
        )
    }

    @Test
    fun bug057_sourceHasNoRawIdentityHashCodeAndRecyclesOnError() {
        val file = listOf(
            File("app/src/main/java/com/example/core/imaging/StudioLookThumbnailEngine.kt"),
            File("src/main/java/com/example/core/imaging/StudioLookThumbnailEngine.kt")
        ).firstOrNull { it.exists() }
        assertNotNull("StudioLookThumbnailEngine.kt not found", file)
        val source = file!!.readText()
        assertFalse("Should not use raw System.identityHashCode", source.contains("identityHashCode"))
        assertTrue("renderThumbnail should recycle bmp on error", source.contains("if (!bmp.isRecycled) bmp.recycle()"))
        assertTrue("getOrBuildScaledSource should recycle copy in finally", source.contains("if (copy != null && copy !== sourceBitmap && !copy.isRecycled)"))
    }
}
