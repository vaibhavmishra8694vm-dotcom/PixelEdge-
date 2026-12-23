package com.example

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.core.imaging.ColorSpaceManager
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.UltraHdrGainMapEngine
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.LinearRgba16FBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ShortBuffer

/**
 * Runnable device test verifying real Android 14+ Ultra HDR JPEG encoding + read-back
 * with a synthetic HDR gradient (`0.0 -> 4.0` linear).
 */
@RunWith(AndroidJUnit4::class)
class UltraHdrExportDeviceTest {

    @Test
    fun encodesUltraHdrGradientAndReadsBackGainmap() {
        assumeTrue("Ultra HDR requires API 34+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

        val w = 128
        val h = 64
        val sdr = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val hdrShorts = ShortArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val hdrVal = (x.toFloat() / (w - 1).toFloat()) * 4.0f
                val sdrLin = ColorSpaceManager.softShoulderToneMap(hdrVal)
                val sdrByte = (ColorSpaceManager.linearToSrgb(sdrLin) * 255f).toInt().coerceIn(0, 255)
                sdr.setPixel(x, y, Color.rgb(sdrByte, sdrByte, sdrByte))
                val idx = (y * w + x) * 4
                hdrShorts[idx] = HalfFloatCodec.floatToHalf(hdrVal)
                hdrShorts[idx + 1] = HalfFloatCodec.floatToHalf(hdrVal)
                hdrShorts[idx + 2] = HalfFloatCodec.floatToHalf(hdrVal)
                hdrShorts[idx + 3] = HalfFloatCodec.floatToHalf(1f)
            }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outFile = File(context.cacheDir, "pixeledge_ultrahdr_device_test.jpg")
        try {
            val (gw, gh, gainBytes) = UltraHdrGainMapEngine.buildGainMapBytes(
                width = w,
                height = h,
                downscale = 2,
                hdrLinearRgba16F = LinearRgba16FBuffer(w, h, ShortBuffer.wrap(hdrShorts)),
                sdrBitmap = sdr
            )
            UltraHdrGainMapEngine.encodeUltraHdrJpegToFile(
                sdrBitmap = sdr,
                gainMapWidth = gw,
                gainMapHeight = gh,
                gainMapBytes = gainBytes,
                quality = 92,
                colorTarget = DisplayColorTarget.SRGB_DISPLAY,
                outputFile = outFile
            )
            assertTrue(outFile.exists() && outFile.length() > 500L)

            val decoded = BitmapFactory.decodeFile(outFile.absolutePath)
            assertNotNull(decoded)
            assertEquals(w, decoded!!.width)
            assertEquals(h, decoded.height)
            val gm = decoded.gainmap
            assertNotNull("Decoded Ultra HDR JPEG must contain a Gainmap", gm)
            val ratioMax = gm!!.ratioMax
            assertTrue("Expected positive HDR max ratio > 1.0, got ${ratioMax[0]}", ratioMax[0] > 1.0f)
            decoded.recycle()
        } finally {
            sdr.recycle()
            outFile.delete()
        }
    }
}
