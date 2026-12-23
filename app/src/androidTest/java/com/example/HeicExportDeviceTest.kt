package com.example

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.core.imaging.HeicCapability
import com.example.core.imaging.HeicEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runnable device test verifying real HEIC encoding + `ImageDecoder` read-back
 * on Android 9+ devices that provide an HEIC/HEVC encoder.
 */
@RunWith(AndroidJUnit4::class)
class HeicExportDeviceTest {

    @Test
    fun encodesHeicAndDecodesBackWithImageDecoder() {
        assumeTrue("HEIC export requires API 29+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val cap = HeicCapability.detect()
        assumeTrue("Device lacks HEIC/HEVC encoder: ${cap.unsupportedReason}", cap.supported)

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outFile = File(context.cacheDir, "pixeledge_heic_device_test.heic")
        val src = Bitmap.createBitmap(128, 96, Bitmap.Config.ARGB_8888)
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                src.setPixel(x, y, Color.rgb(x * 2, y * 2, 128))
            }
        }
        try {
            HeicEncoder.encodeBitmapToFile(
                bitmap = src,
                outputFile = outFile,
                quality = 90,
                capability = cap
            )
            assertTrue("Output HEIC file must exist and be non-empty", outFile.exists() && outFile.length() > 100L)
            val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(outFile))
            assertEquals(128, decoded.width)
            assertEquals(96, decoded.height)
            decoded.recycle()
        } finally {
            src.recycle()
            outFile.delete()
        }
    }
}
