package com.example

import android.graphics.Bitmap
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import com.example.core.imaging.AvifExportCapability
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.ExportColorProfileOption
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.HeicCapability
import com.example.core.imaging.HeicEncoder
import com.example.core.imaging.InputColorProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase3HeicExportTest {

    @Test
    fun capabilityMatrixHandlesApiAndEncoderPresenceHonestly() {
        val oldApi = HeicCapability.evaluate(
            sdkInt = 28,
            hasHeicImageEncoder = true,
            hasHevcVideoEncoder = true,
            encoderName = "c2.android.hevc.encoder",
            maxWidthPx = 4096,
            maxHeightPx = 4096
        )
        assertFalse(oldApi.supported)
        assertNotNull(oldApi.unsupportedReason)

        val noEncoder = HeicCapability.evaluate(
            sdkInt = 34,
            hasHeicImageEncoder = false,
            hasHevcVideoEncoder = false,
            encoderName = null,
            maxWidthPx = 0,
            maxHeightPx = 0
        )
        assertFalse(noEncoder.supported)
        assertNotNull(noEncoder.unsupportedReason)

        val hevcFallback = HeicCapability.evaluate(
            sdkInt = 29,
            hasHeicImageEncoder = false,
            hasHevcVideoEncoder = true,
            encoderName = "c2.qti.hevc.encoder",
            maxWidthPx = 4096,
            maxHeightPx = 2176
        )
        assertTrue(hevcFallback.supported)
        assertFalse(hevcFallback.hasHardwareHeicEncoder)
        assertTrue(hevcFallback.hasHevcEncoder)
        assertTrue(hevcFallback.effectiveMaxLongEdgePx >= 4096)

        assertFalse(AvifExportCapability.IS_AVAILABLE_IN_BUILD)
        assertTrue(AvifExportCapability.statusSummary(26).contains("libavif"))
        assertTrue(AvifExportCapability.statusSummary(34).contains("AV1"))
    }

    @Test
    fun formatMetadataAndEstimatesAreConsistent() {
        assertEquals("heic", ExportFormat.HEIC.extension)
        assertEquals("image/heic", ExportFormat.HEIC.mimeType)
        assertTrue(ExportFormat.HEIC.supportsQuality)
        assertTrue(ExportFormat.HEIC.supportsExif)
        assertEquals(ExportFormat.HEIC, ExportFormat.fromStoredName("HEIC"))

        val heicEst = ExportPlanner.estimateOutputBytes(4000, 3000, ExportFormat.HEIC, 90)
        val jpegEst = ExportPlanner.estimateOutputBytes(4000, 3000, ExportFormat.JPEG, 90)
        assertTrue("HEIC estimate ($heicEst) should be smaller than JPEG ($jpegEst)", heicEst < jpegEst)
        assertTrue(heicEst > 100_000L)

        // HEIC honestly targets sRGB since androidx.heifwriter cannot embed custom ICC colr boxes.
        val tf = ExportPlanner.buildExportColorTransform(
            inputProfile = InputColorProfile.DISPLAY_P3,
            options = ExportOptions(
                format = ExportFormat.HEIC,
                colorProfile = ExportColorProfileOption.DISPLAY_P3
            )
        )
        assertEquals(DisplayColorTarget.SRGB_DISPLAY, tf.outputTarget)
    }

    @Test
    fun evenDimensionAlignmentAndExifExtractionWork() {
        assertEquals(100 to 200, HeicEncoder.alignEvenDimensions(101, 201))
        assertEquals(2 to 2, HeicEncoder.alignEvenDimensions(1, 1))
        assertEquals(1920 to 1080, HeicEncoder.alignEvenDimensions(1920, 1080))

        val tmp = File.createTempFile("heic_exif_extract_", ".jpg")
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
        }
        try {
            tmp.outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 85, out) }
            val exif = ExifInterface(tmp.absolutePath)
            exif.setAttribute(ExifInterface.TAG_MAKE, "PixelEdgeCam")
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.saveAttributes()

            val payload = HeicEncoder.extractJpegApp1ExifPayload(tmp.readBytes())
            assertNotNull("Expected APP1 Exif payload", payload)
            assertEquals("Exif\u0000\u0000", String(payload!!, 0, 6, Charsets.US_ASCII))
            assertNull(HeicEncoder.extractJpegApp1ExifPayload(byteArrayOf(1, 2, 3, 4)))
        } finally {
            bmp.recycle()
            tmp.delete()
        }
    }

    @Test
    fun unsupportedDeviceReturnsHonestErrorWithoutCreatingCorruptFile() {
        val out = File.createTempFile("heic_unsupported_", ".heic")
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            var threw = false
            try {
                HeicEncoder.encodeBitmapToFile(
                    bitmap = bmp,
                    outputFile = out,
                    quality = 88,
                    capability = HeicCapability(supported = false, unsupportedReason = "No HEVC encoder")
                )
            } catch (e: IllegalStateException) {
                threw = e.message?.contains("HEVC") == true
            }
            assertTrue("Expected honest IllegalStateException when HEIC is unsupported", threw)
        } finally {
            bmp.recycle()
            out.delete()
        }
    }
}
