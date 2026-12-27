package com.example

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.ExpandParams
import com.example.core.imaging.ExportFitEngine
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.FrameBorderParams
import com.example.core.imaging.FullResExportEngine
import com.example.core.imaging.HeicCapability
import com.example.core.imaging.HeicEncoder
import com.example.core.imaging.IccEmbedder
import com.example.core.imaging.IccProfileBuilder
import com.example.core.imaging.TextOverlayCodec
import com.example.core.imaging.TextOverlayItem
import com.example.core.imaging.WatermarkConfig
import com.example.core.storage.ExportFileWriter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Step6aExportFixesTest {

    private val immediateDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
    }

    // --- BUG-033: Shared source bitmap never recycled while in use ---
    @Test
    fun bug033_fullSourceCropDetectedAndCopyPreventsSharedRecycle() {
        assertTrue(FullResExportEngine.isFullSourceCrop(100, 80, 0, 0, 100, 80))
        assertFalse(FullResExportEngine.isFullSourceCrop(100, 80, 10, 0, 80, 80))

        val mutable = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val shared = mutable.copy(Bitmap.Config.ARGB_8888, false)
        mutable.recycle()
        try {
            val sameRef = Bitmap.createBitmap(shared, 0, 0, 16, 16)
            assertTrue("Android returns same ref for full-bounds immutable createBitmap", sameRef === shared)
            val ownedCopy = if (sameRef === shared) {
                shared.copy(shared.config ?: Bitmap.Config.ARGB_8888, false)
            } else {
                sameRef
            }
            ownedCopy.recycle()
            assertFalse("Shared source bitmap must remain unrecycled", shared.isRecycled)
        } finally {
            if (!shared.isRecycled) shared.recycle()
        }
    }

    // --- BUG-034: TIFF16 unsupported extras detection ---
    @Test
    fun bug034_detectUnsupportedTiff16FeaturesReportsAllSixAndEmptyWhenNeutral() {
        val neutralGraph = EditGraph(
            sourceUri = "content://test/photo.jpg",
            nodes = emptyList()
        )
        val neutralOptions = ExportOptions(
            format = ExportFormat.TIFF_16,
            outputSharpeningEnabled = false,
            targetWidthPx = null,
            targetHeightPx = null,
            watermark = WatermarkConfig(enabled = false)
        )
        assertTrue(
            FullResExportEngine.detectUnsupportedTiff16Features(neutralGraph, neutralOptions).isEmpty()
        )

        val richGraph = EditGraph(
            sourceUri = "content://test/photo.jpg",
            nodes = listOf(
                EditNode(
                    id = EditNodeId("frame_1"),
                    kind = EditNodeKind.FRAME_BORDER,
                    isEnabled = true,
                    opacity = 1f,
                    parameters = FrameBorderParams(enabled = true, borderSizePct = 0.08f).toParameters()
                ),
                EditNode(
                    id = EditNodeId("expand_1"),
                    kind = EditNodeKind.CANVAS_EXPAND,
                    isEnabled = true,
                    opacity = 1f,
                    parameters = ExpandParams(leftPct = 0.1f).toNodeParameters()
                ),
                EditNode(
                    id = EditNodeId("text_1"),
                    kind = EditNodeKind.TEXT_OVERLAY,
                    isEnabled = true,
                    opacity = 1f,
                    parameters = TextOverlayCodec.toNodeParameters(
                        listOf(TextOverlayItem(text = "Hello"))
                    )
                )
            )
        )
        val richOptions = ExportOptions(
            format = ExportFormat.TIFF_16,
            targetWidthPx = 1080,
            targetHeightPx = 1080,
            outputSharpeningEnabled = true,
            watermark = WatermarkConfig(enabled = true, text = "PixelEdge")
        )
        val detected = FullResExportEngine.detectUnsupportedTiff16Features(richGraph, richOptions)
        assertEquals(
            listOf(
                "Frames",
                "Canvas expand",
                "Text overlays",
                "Social/fit resize",
                "Output sharpening",
                "Watermark"
            ),
            detected
        )
    }

    // --- BUG-041: IccEmbedder streams to temp file + atomic replace ---
    @Test
    fun bug041_iccEmbedInFileMatchesInMemoryAndLeavesNoTempFiles() {
        val tempDir = Files.createTempDirectory("step6a_icc_").toFile()
        try {
            val cases = listOf(
                Triple(ExportFormat.JPEG, Bitmap.CompressFormat.JPEG, "sample.jpg"),
                Triple(ExportFormat.PNG, Bitmap.CompressFormat.PNG, "sample.png"),
                Triple(ExportFormat.WEBP, Bitmap.CompressFormat.WEBP_LOSSY, "sample.webp")
            )
            for ((format, compressFmt, fileName) in cases) {
                val raw = compressSample(compressFmt)
                val target = DisplayColorTarget.DISPLAY_P3_WIDE
                val icc = IccProfileBuilder.forColorTarget(target)
                val expected = when (format) {
                    ExportFormat.JPEG -> IccEmbedder.embedInJpeg(raw, icc)
                    ExportFormat.PNG -> IccEmbedder.embedInPng(raw, icc, target)
                    ExportFormat.WEBP -> IccEmbedder.embedInWebp(raw, icc)
                    else -> error("Unexpected format $format")
                }
                assertTrue("Expected in-memory embed to succeed for $format", expected.embedded)

                val file = File(tempDir, fileName)
                file.writeBytes(raw)
                val fileRes = IccEmbedder.embedInFile(file, format, target, includePngCicp = true)
                assertTrue("Expected streaming embedInFile to succeed for $format: ${fileRes.fallbackNote}", fileRes.embedded)
                assertEquals("Streaming embedInFile should not return full byte buffer", 0, fileRes.bytes.size)
                assertArrayEquals("Streaming output must match in-memory output for $format", expected.bytes, file.readBytes())

                val leftovers = tempDir.listFiles { _, name -> name.startsWith("pixeledge_icc_") } ?: emptyArray()
                assertEquals("No leftover temp files allowed for $format", 0, leftovers.size)
            }

            // Invalid input must fail gracefully and keep original file untouched
            val corrupt = File(tempDir, "corrupt.jpg")
            val originalBad = byteArrayOf(1, 2, 3, 4, 5)
            corrupt.writeBytes(originalBad)
            val failRes = IccEmbedder.embedInFile(corrupt, ExportFormat.JPEG, DisplayColorTarget.SRGB_DISPLAY)
            assertFalse(failRes.embedded)
            assertArrayEquals(originalBad, corrupt.readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // --- BUG-042: HeicEncoder handles 1px width/height safely ---
    @Test
    fun bug042_heicEvenDimensionPaddingFor1PxSides() {
        assertEquals(2 to 2, HeicEncoder.alignEvenDimensions(1, 1))
        assertTrue(HeicEncoder.needsPaddingForEvenDimensions(1, 1, 2, 2))

        assertEquals(2 to 4, HeicEncoder.alignEvenDimensions(1, 5))
        assertTrue(HeicEncoder.needsPaddingForEvenDimensions(1, 5, 2, 4))

        assertEquals(4 to 2, HeicEncoder.alignEvenDimensions(5, 1))
        assertTrue(HeicEncoder.needsPaddingForEvenDimensions(5, 1, 4, 2))

        assertEquals(2 to 4, HeicEncoder.alignEvenDimensions(3, 5))
        assertFalse(HeicEncoder.needsPaddingForEvenDimensions(3, 5, 2, 4))

        assertEquals(4 to 4, HeicEncoder.alignEvenDimensions(4, 4))
        assertFalse(HeicEncoder.needsPaddingForEvenDimensions(4, 4, 4, 4))
    }

    // --- BUG-043: Long math & real hardware acceleration check ---
    @Test
    fun bug043_heicCapabilityUsesLongMathAndRealHardwareFlag() {
        // 50_000 * 50_000 = 2_500_000_000 (overflows signed Int) vs 40_000 * 40_000 = 1_600_000_000
        assertTrue(
            HeicCapability.isBetterEncoderCandidate(
                hasCurrent = true,
                currentHardware = true,
                currentMaxW = 40_000,
                currentMaxH = 40_000,
                candidateHardware = true,
                candidateMaxW = 50_000,
                candidateMaxH = 50_000
            )
        )
        assertFalse(
            HeicCapability.isBetterEncoderCandidate(
                hasCurrent = true,
                currentHardware = true,
                currentMaxW = 50_000,
                currentMaxH = 50_000,
                candidateHardware = true,
                candidateMaxW = 40_000,
                candidateMaxH = 40_000
            )
        )
        // Hardware encoder wins over software encoder regardless of advertised area
        assertTrue(
            HeicCapability.isBetterEncoderCandidate(
                hasCurrent = true,
                currentHardware = false,
                currentMaxW = 8192,
                currentMaxH = 8192,
                candidateHardware = true,
                candidateMaxW = 4096,
                candidateMaxH = 4096
            )
        )
        val softwareOnly = HeicCapability.evaluate(
            sdkInt = 35,
            hasHeicImageEncoder = true,
            hasHevcVideoEncoder = false,
            encoderName = "c2.android.heic.encoder",
            maxWidthPx = 4096,
            maxHeightPx = 4096,
            hasHardwareHeicEncoder = false
        )
        assertTrue(softwareOnly.supported)
        assertFalse(softwareOnly.hasHardwareHeicEncoder)
    }

    // --- BUG-055: IS_PENDING update returning 0 rows must fail and clean up ---
    @Test
    fun bug055_writePreEncodedTempFileFailsWhenIsPendingUpdateReturnsZeroRows() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheDir = context.cacheDir
        val provider = FakeZeroUpdateMediaProvider(File(cacheDir, "fake_mediastore_out.jpg"))
        provider.onCreate()
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)

        val tempFile = File.createTempFile("step6a_pending_", ".jpg", cacheDir).apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
        }
        val writer = ExportFileWriter(context, immediateDispatchers)
        val result = writer.writePreEncodedTempFileToMediaStore(
            tempFile = tempFile,
            outputWidth = 10,
            outputHeight = 10,
            fileName = "test.jpg",
            options = ExportOptions(format = ExportFormat.JPEG),
            startTimeMillis = System.currentTimeMillis()
        )
        assertTrue("Expected AppResult.Error when IS_PENDING update returns 0 rows, got $result", result is AppResult.Error)
        assertTrue("Expected pending row to be deleted on failure", provider.deleteCount > 0)
        assertFalse("Temp file must be deleted in finally", tempFile.exists())
    }

    @Test
    @Config(sdk = [28])
    fun bug055_writePreEncodedTempFileDeletesTempFileBelowApi29() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = File.createTempFile("step6a_api28_", ".jpg", context.cacheDir).apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val writer = ExportFileWriter(context, immediateDispatchers)
        val result = writer.writePreEncodedTempFileToMediaStore(
            tempFile = tempFile,
            outputWidth = 10,
            outputHeight = 10,
            fileName = "test.jpg",
            options = ExportOptions(format = ExportFormat.JPEG),
            startTimeMillis = System.currentTimeMillis()
        )
        assertTrue(result is AppResult.Error)
        assertFalse("Temp file must be deleted even on pre-API-29 early return", tempFile.exists())
    }

    // --- BUG-059: NaN/Infinity must fall back to defaults ---
    @Test
    fun bug059_nonFiniteExportAndWatermarkValuesFallBackToDefaults() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val opts = ExportOptions(focusX = bad, focusY = bad).sanitized()
            assertEquals(0.5f, opts.focusX, 1e-6f)
            assertEquals(0.5f, opts.focusY, 1e-6f)

            val wm = WatermarkConfig(
                marginPct = bad,
                sizePct = bad,
                opacity = bad,
                rotationDeg = bad
            ).sanitized()
            assertEquals(0.04f, wm.marginPct, 1e-6f)
            assertEquals(0.06f, wm.sizePct, 1e-6f)
            assertEquals(0.72f, wm.opacity, 1e-6f)
            assertEquals(0f, wm.rotationDeg, 1e-6f)

            val crop = ExportFitEngine.computeCropSourceRect(2000, 1000, 1000, 1000, bad, bad)
            val centerCrop = ExportFitEngine.computeCropSourceRect(2000, 1000, 1000, 1000, 0.5f, 0.5f)
            assertEquals(centerCrop, crop)
        }
    }

    private fun compressSample(format: Bitmap.CompressFormat): ByteArray {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(180, 90, 45))
        val bos = ByteArrayOutputStream()
        bmp.compress(format, 92, bos)
        bmp.recycle()
        return bos.toByteArray()
    }

    private class FakeZeroUpdateMediaProvider(private val targetFile: File) : ContentProvider() {
        var deleteCount = 0
            private set

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor = MatrixCursor(arrayOf(MediaStore.Images.Media.DISPLAY_NAME))

        override fun getType(uri: Uri): String = "image/jpeg"

        override fun insert(uri: Uri, values: ContentValues?): Uri =
            Uri.parse("content://${MediaStore.AUTHORITY}/external_primary/images/media/42")

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            targetFile.parentFile?.mkdirs()
            if (!targetFile.exists()) targetFile.createNewFile()
            return ParcelFileDescriptor.open(
                targetFile,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
            )
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 0 // Simulate failed IS_PENDING finalization

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            deleteCount++
            targetFile.delete()
            return 1
        }
    }
}
