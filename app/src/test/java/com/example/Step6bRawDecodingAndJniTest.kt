package com.example

import android.graphics.Bitmap
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import com.example.core.imaging.FullResExportEngine
import com.example.core.imaging.raw.ByteArrayRandomAccessReader
import com.example.core.imaging.raw.CfaPattern
import com.example.core.imaging.raw.DngCompression
import com.example.core.imaging.raw.DngLinearRawDecoder
import com.example.core.imaging.raw.DngMetadata
import com.example.core.imaging.raw.DngRawDecoder
import com.example.core.imaging.raw.DngRect
import com.example.core.imaging.raw.DngStorageLayout
import com.example.core.imaging.raw.RawColorMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.Deflater

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Step6bRawDecodingAndJniTest {

    // --- BUG-037: Packed 10/12/14-bit uncompressed Bayer rows are byte-aligned ---
    @Test
    fun bug037_unpackUncompressedByteAlignsPacked10_12_14BitRows() {
        val dummyMeta = minimalBayerMetadata(width = 3, height = 2, bitsPerSample = 10)
        val decoder = DngRawDecoder(ByteArrayRandomAccessReader(ByteArray(16)), dummyMeta)

        for (bps in listOf(10, 12, 14)) {
            val width = 3 // (3 * 10 = 30 bits -> 4 bytes), (3 * 12 = 36 -> 5 bytes), (3 * 14 = 42 -> 6 bytes)
            val height = 2
            val maxVal = (1 shl bps) - 1
            val expected = listOf(
                intArrayOf(maxVal and 0x123, maxVal and 0x2AB, maxVal and 0x3F1),
                intArrayOf(maxVal and 0x055, maxVal and 0x30C, maxVal and 0x1EE)
            )
            val packed = packMsbRowsByteAligned(expected, bps)
            val decoded = decoder.unpackUncompressed(
                data = packed,
                width = width,
                height = height,
                fullBlockHeight = height,
                bitsPerSample = bps,
                littleEndian = true
            )
            for (y in 0 until height) {
                for (x in 0 until width) {
                    assertEquals(
                        "Mismatch for $bps-bit packed pixel ($x, $y)",
                        expected[y][x],
                        decoded[y * width + x].toInt() and 0xFFFF
                    )
                }
            }
        }
    }

    // --- BUG-038: McCamy denominator near zero falls back to 5500 K instead of NPE ---
    @Test
    fun bug038_estimateColorTemperatureFallsBackTo5500KWhenDenomZero() {
        // Choose identity colorMatrix so inv(cm) * neutral = neutral = (x, y, z)
        // with y = 0.1858f -> (0.1858f - y) == 0.0f
        val meta = minimalBayerMetadata(
            width = 16,
            height = 16,
            bitsPerSample = 12,
            asShotNeutral = floatArrayOf(0.30f, 0.1858f, 1f - 0.30f - 0.1858f),
            colorMatrix1 = floatArrayOf(
                1f, 0f, 0f,
                0f, 1f, 0f,
                0f, 0f, 1f
            )
        )
        val cct = RawColorMath.estimateColorTemperatureKelvin(meta)
        assertEquals(5500f, cct, 0.01f)
    }

    // --- BUG-039: Mmap offset overflow check & truncated Deflate throws IOException ---
    @Test
    fun bug039_checkedMmapRgbOffsetRejectsOverflowAndOutOfBounds() {
        // Normal valid offset
        assertEquals(12, DngLinearRawDecoder.checkedMmapRgbOffset(absX = 2, absY = 0, width = 10, bufferLimit = 100))

        // Out of bufferLimit
        try {
            DngLinearRawDecoder.checkedMmapRgbOffset(absX = 16, absY = 0, width = 20, bufferLimit = 100)
            fail("Expected IOException for offset beyond bufferLimit")
        } catch (_: IOException) {
            // expected
        }

        // Integer overflow when multiplied by 6L (would wrap negative if unchecked .toInt())
        try {
            DngLinearRawDecoder.checkedMmapRgbOffset(absX = 0, absY = 500_000, width = 1000, bufferLimit = Int.MAX_VALUE)
            fail("Expected IOException for offset exceeding Int.MAX_VALUE")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun bug039_inflateBoundedThrowsOnTruncatedDeflateStream() {
        val fullPayload = ByteArray(256) { (it * 7 + 3).toByte() }
        val compressed = zlibDeflate(fullPayload)

        // Exact expected size succeeds
        val ok = DngLinearRawDecoder.inflateBounded(compressed, expectedBytes = 256)
        assertEquals(256, ok.size)

        // Asking for more bytes than the stream actually decodes must throw IOException (no silent zero-pad)
        try {
            DngLinearRawDecoder.inflateBounded(compressed, expectedBytes = 512)
            fail("Expected IOException for truncated Deflate stream")
        } catch (io: IOException) {
            assertTrue(io.message.orEmpty().contains("Truncated Deflate", ignoreCase = true))
        }
    }

    // --- BUG-040: EXIF orientation applied correctly on API 26-27 fallback ---
    @Test
    fun bug040_applyExifOrientationMatchesAllAxisSwapsAndCorners() {
        // 3x2 image with distinct corner colors:
        // (0,0)=RED, (2,0)=GREEN, (0,1)=BLUE, (2,1)=YELLOW
        fun makeSrc(): Bitmap = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888).apply {
            setPixel(0, 0, Color.RED)
            setPixel(2, 0, Color.GREEN)
            setPixel(0, 1, Color.BLUE)
            setPixel(2, 1, Color.YELLOW)
        }

        val rot90 = FullResExportEngine.applyExifOrientationToBitmap(makeSrc(), ExifInterface.ORIENTATION_ROTATE_90)
        assertEquals(2, rot90.width)
        assertEquals(3, rot90.height)
        assertEquals(Color.RED, rot90.getPixel(1, 0))
        assertEquals(Color.BLUE, rot90.getPixel(0, 0))
        rot90.recycle()

        val transpose = FullResExportEngine.applyExifOrientationToBitmap(makeSrc(), ExifInterface.ORIENTATION_TRANSPOSE)
        assertEquals(2, transpose.width)
        assertEquals(3, transpose.height)
        assertEquals(Color.RED, transpose.getPixel(0, 0))
        assertEquals(Color.GREEN, transpose.getPixel(0, 2))
        assertEquals(Color.BLUE, transpose.getPixel(1, 0))
        assertEquals(Color.YELLOW, transpose.getPixel(1, 2))
        transpose.recycle()

        val transverse = FullResExportEngine.applyExifOrientationToBitmap(makeSrc(), ExifInterface.ORIENTATION_TRANSVERSE)
        assertEquals(2, transverse.width)
        assertEquals(3, transverse.height)
        assertEquals(Color.YELLOW, transverse.getPixel(0, 0))
        assertEquals(Color.BLUE, transverse.getPixel(0, 2))
        assertEquals(Color.GREEN, transverse.getPixel(1, 0))
        assertEquals(Color.RED, transverse.getPixel(1, 2))
        transverse.recycle()
    }

    private fun packMsbRowsByteAligned(rows: List<IntArray>, bps: Int): ByteArray {
        val out = ByteArrayOutputStream()
        for (row in rows) {
            var acc = 0L
            var bits = 0
            for (sample in row) {
                acc = (acc shl bps) or (sample.toLong() and ((1L shl bps) - 1L))
                bits += bps
                while (bits >= 8) {
                    bits -= 8
                    out.write(((acc ushr bits) and 0xFFL).toInt())
                    acc = acc and ((1L shl bits) - 1L)
                }
            }
            if (bits > 0) {
                // Pad remaining low bits with 1s to verify padding bits are discarded at row end!
                val padded = ((acc shl (8 - bits)) or ((1L shl (8 - bits)) - 1L)) and 0xFFL
                out.write(padded.toInt())
            }
        }
        return out.toByteArray()
    }

    private fun zlibDeflate(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(128)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) out.write(buf, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun minimalBayerMetadata(
        width: Int,
        height: Int,
        bitsPerSample: Int,
        asShotNeutral: FloatArray = floatArrayOf(1f, 1f, 1f),
        colorMatrix1: FloatArray? = null
    ): DngMetadata = DngMetadata(
        width = width,
        height = height,
        bitsPerSample = bitsPerSample,
        samplesPerPixel = 1,
        compression = DngCompression.UNCOMPRESSED,
        compressionTagValue = DngCompression.UNCOMPRESSED.tagValue,
        photometricInterpretation = DngMetadata.PHOTOMETRIC_CFA,
        cfaPattern = CfaPattern.RGGB,
        blackLevelRepeatRows = 1,
        blackLevelRepeatCols = 1,
        blackLevel = floatArrayOf(0f),
        whiteLevel = floatArrayOf(((1 shl bitsPerSample) - 1).toFloat()),
        asShotNeutral = asShotNeutral,
        colorMatrix1 = colorMatrix1,
        colorMatrix2 = null,
        forwardMatrix1 = null,
        forwardMatrix2 = null,
        calibrationIlluminant1 = 21,
        calibrationIlluminant2 = 21,
        baselineExposureEv = 0f,
        activeArea = DngRect(0, 0, width, height),
        defaultCropOriginX = 0f,
        defaultCropOriginY = 0f,
        defaultCropWidth = width.toFloat(),
        defaultCropHeight = height.toFloat(),
        orientation = 1,
        dngVersion = "1.4.0.0",
        storage = DngStorageLayout(
            isTiled = false,
            blockWidth = width,
            blockHeight = height,
            blocksPerRow = 1,
            blocksPerCol = 1,
            offsets = longArrayOf(0L),
            byteCounts = longArrayOf(0L)
        ),
        littleEndian = true
    )
}
