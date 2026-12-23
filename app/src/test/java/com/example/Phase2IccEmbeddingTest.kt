package com.example

import android.graphics.Bitmap
import android.graphics.Color
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.IccEmbedder
import com.example.core.imaging.IccProfileBuilder
import com.example.core.imaging.Tiff16Writer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Inflater

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase2IccEmbeddingTest {

    @Test
    fun jpegEmbedsSingleAndMultiChunkIccProfile() {
        val rawJpeg = compressSample(Bitmap.CompressFormat.JPEG)
        for (target in listOf(DisplayColorTarget.SRGB_DISPLAY, DisplayColorTarget.DISPLAY_P3_WIDE)) {
            val expectedIcc = IccProfileBuilder.forColorTarget(target)
            val embedded = IccEmbedder.embedInJpeg(rawJpeg, expectedIcc)
            assertTrue("JPEG ICC embed should succeed for $target", embedded.embedded)
            val parsed = parseJpegIcc(embedded.bytes)
            assertNotNull("Parsed JPEG ICC must be present for $target", parsed)
            assertArrayEquals(expectedIcc, parsed)
            // Idempotent re-embed must not duplicate APP2 segments
            val reEmbedded = IccEmbedder.embedInJpeg(embedded.bytes, expectedIcc)
            assertTrue(reEmbedded.embedded)
            assertArrayEquals(expectedIcc, parseJpegIcc(reEmbedded.bytes))
        }

        // Verify multi-chunk (> 65,519 bytes) APP2 splitting & sequence numbering
        val largeIcc = ByteArray(IccEmbedder.JPEG_APP2_ICC_CHUNK_MAX_BYTES + 1234) { idx ->
            (idx * 31 + 7).toByte()
        }
        val multi = IccEmbedder.embedInJpeg(rawJpeg, largeIcc)
        assertTrue(multi.embedded)
        assertArrayEquals(largeIcc, parseJpegIcc(multi.bytes))
    }

    @Test
    fun pngEmbedsValidIccpAndCicpChunksAndReplacesConflicts() {
        val rawPng = compressSample(Bitmap.CompressFormat.PNG)
        for (target in listOf(DisplayColorTarget.SRGB_DISPLAY, DisplayColorTarget.DISPLAY_P3_WIDE)) {
            val expectedIcc = IccProfileBuilder.forColorTarget(target)
            val embedded = IccEmbedder.embedInPng(rawPng, expectedIcc, colorTarget = target)
            assertTrue("PNG ICC embed should succeed for $target", embedded.embedded)

            val parsed = parsePngColorChunks(embedded.bytes)
            assertNotNull("PNG iCCP chunk must exist for $target", parsed.icc)
            assertArrayEquals(expectedIcc, parsed.icc)
            assertNotNull("PNG cICP chunk must exist for $target", parsed.cicp)
            val expectedPrimary = if (target == DisplayColorTarget.DISPLAY_P3_WIDE) 12 else 1
            assertEquals(expectedPrimary, parsed.cicp!![0].toInt() and 0xFF)
            assertEquals(13, parsed.cicp[1].toInt() and 0xFF) // sRGB transfer
            assertEquals(0, parsed.cicp[2].toInt() and 0xFF)  // RGB matrix
            assertEquals(1, parsed.cicp[3].toInt() and 0xFF)  // full range
            assertEquals(0, parsed.conflictingChunkCount)
            assertTrue("All PNG CRCs must be valid", parsed.allCrcsValid)

            // Re-embed should keep exactly one iCCP and one cICP
            val reEmbedded = IccEmbedder.embedInPng(embedded.bytes, expectedIcc, colorTarget = target)
            assertTrue(reEmbedded.embedded)
            val reParsed = parsePngColorChunks(reEmbedded.bytes)
            assertArrayEquals(expectedIcc, reParsed.icc)
            assertEquals(1, reParsed.iccpCount)
            assertEquals(1, reParsed.cicpCount)
        }
    }

    @Test
    fun webpEmbedsIccpInsideVp8xWithEvenPadding() {
        val rawWebp = compressSample(Bitmap.CompressFormat.WEBP_LOSSY)
        for (target in listOf(DisplayColorTarget.SRGB_DISPLAY, DisplayColorTarget.DISPLAY_P3_WIDE)) {
            val expectedIcc = IccProfileBuilder.forColorTarget(target)
            val embedded = IccEmbedder.embedInWebp(rawWebp, expectedIcc)
            assertTrue("WebP ICC embed should succeed for $target: ${embedded.fallbackNote}", embedded.embedded)
            val parsed = parseWebpIcc(embedded.bytes)
            assertTrue("VP8X ICCP flag bit must be set", parsed.hasVp8xIccFlag)
            assertArrayEquals(expectedIcc, parsed.icc)
            assertEquals("RIFF payload size must match file length - 8", embedded.bytes.size - 8, parsed.riffDeclaredSize)
        }

        // Odd-sized ICC profile must be padded to even byte boundary
        val oddIcc = ByteArray(123) { (it + 3).toByte() }
        val oddResult = IccEmbedder.embedInWebp(rawWebp, oddIcc)
        assertTrue(oddResult.embedded)
        val oddParsed = parseWebpIcc(oddResult.bytes)
        assertArrayEquals(oddIcc, oddParsed.icc)
        assertEquals(oddResult.bytes.size - 8, oddParsed.riffDeclaredSize)

        // Malformed WebP fails gracefully without claiming embedded
        val bad = IccEmbedder.embedInWebp("NOT_WEBP".toByteArray(), IccProfileBuilder.forColorTarget(DisplayColorTarget.SRGB_DISPLAY))
        assertFalse(bad.embedded)
        assertNotNull(bad.fallbackNote)
    }

    @Test
    fun tiff16EmbedsIccTag34675ForSrgbAndDisplayP3() {
        val w = 4
        val h = 4
        val rgb16 = ShortArray(w * h * 3) { 0x4000.toShort() }
        for (target in listOf(DisplayColorTarget.SRGB_DISPLAY, DisplayColorTarget.DISPLAY_P3_WIDE)) {
            val expectedIcc = IccProfileBuilder.forColorTarget(target)
            val tmpFile = java.io.File.createTempFile("tiff_icc_test_", ".tiff")
            try {
                Tiff16Writer(
                    outputFile = tmpFile,
                    width = w,
                    height = h,
                    rowsPerStrip = 4,
                    useDeflate = true,
                    iccProfileBytes = expectedIcc
                ).use { writer ->
                    writer.writeStripU16(rgb16, h)
                    writer.finish()
                }
                val parsedIcc = parseTiffIccTag34675(tmpFile.readBytes())
                assertNotNull("TIFF tag 34675 ICC must be present for $target", parsedIcc)
                assertArrayEquals(expectedIcc, parsedIcc)
            } finally {
                tmpFile.delete()
            }
        }
    }

    // ---- helpers ----

    private fun compressSample(format: Bitmap.CompressFormat): ByteArray {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                bmp.setPixel(x, y, Color.rgb(x * 16, y * 16, 128))
            }
        }
        val out = ByteArrayOutputStream()
        assertTrue("Sample bitmap compression failed for $format", bmp.compress(format, 90, out))
        bmp.recycle()
        return out.toByteArray()
    }

    private fun parseJpegIcc(bytes: ByteArray): ByteArray? {
        if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return null
        val chunks = sortedMapOf<Int, ByteArray>()
        var expectedTotal = -1
        var pos = 2
        val header = "ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII)
        while (pos + 4 <= bytes.size) {
            if (bytes[pos] != 0xFF.toByte()) break
            val marker = bytes[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val len = ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
            val end = pos + 2 + len
            if (marker == 0xE2 && len > 2 + header.size + 2) {
                val pStart = pos + 4
                val matches = header.indices.all { bytes[pStart + it] == header[it] }
                if (matches) {
                    val seq = bytes[pStart + header.size].toInt() and 0xFF
                    val total = bytes[pStart + header.size + 1].toInt() and 0xFF
                    expectedTotal = total
                    chunks[seq] = bytes.copyOfRange(pStart + header.size + 2, end)
                }
            }
            pos = end
        }
        if (expectedTotal <= 0 || chunks.size != expectedTotal) return null
        val out = ByteArrayOutputStream()
        for (i in 1..expectedTotal) {
            out.write(chunks[i] ?: return null)
        }
        return out.toByteArray()
    }

    private data class PngColorParse(
        val icc: ByteArray?,
        val cicp: ByteArray?,
        val iccpCount: Int,
        val cicpCount: Int,
        val conflictingChunkCount: Int,
        val allCrcsValid: Boolean
    )

    private fun parsePngColorChunks(bytes: ByteArray): PngColorParse {
        var pos = 8
        var icc: ByteArray? = null
        var cicp: ByteArray? = null
        var iccpCount = 0
        var cicpCount = 0
        var conflicts = 0
        var allCrcs = true
        while (pos + 12 <= bytes.size) {
            val len = ByteBuffer.wrap(bytes, pos, 4).order(ByteOrder.BIG_ENDIAN).int
            val typeBytes = bytes.copyOfRange(pos + 4, pos + 8)
            val type = String(typeBytes, Charsets.US_ASCII)
            val data = bytes.copyOfRange(pos + 8, pos + 8 + len)
            val storedCrc = ByteBuffer.wrap(bytes, pos + 8 + len, 4).order(ByteOrder.BIG_ENDIAN).int
            val crc = CRC32()
            crc.update(typeBytes)
            crc.update(data)
            if (crc.value.toInt() != storedCrc) allCrcs = false

            when (type) {
                "iCCP" -> {
                    iccpCount++
                    val nulIdx = data.indexOf(0.toByte())
                    if (nulIdx >= 0 && nulIdx + 2 <= data.size && data[nulIdx + 1].toInt() == 0) {
                        val compressed = data.copyOfRange(nulIdx + 2, data.size)
                        val inflater = Inflater()
                        inflater.setInput(compressed)
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(1024)
                        while (!inflater.finished()) {
                            val n = inflater.inflate(buf)
                            if (n > 0) out.write(buf, 0, n) else break
                        }
                        inflater.end()
                        icc = out.toByteArray()
                    }
                }
                "cICP" -> {
                    cicpCount++
                    cicp = data
                }
                "sRGB", "gAMA", "cHRM" -> conflicts++
            }
            pos += 12 + len
            if (type == "IEND") break
        }
        return PngColorParse(icc, cicp, iccpCount, cicpCount, conflicts, allCrcs)
    }

    private data class WebpParse(
        val riffDeclaredSize: Int,
        val hasVp8xIccFlag: Boolean,
        val icc: ByteArray?
    )

    private fun parseWebpIcc(bytes: ByteArray): WebpParse {
        val riffSize = ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        var hasVp8xIcc = false
        var icc: ByteArray? = null
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val tag = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val payload = bytes.copyOfRange(pos + 8, pos + 8 + size)
            if (tag == "VP8X" && payload.size >= 10) {
                hasVp8xIcc = (payload[0].toInt() and IccEmbedder.WEBP_VP8X_FLAG_ICCP) != 0
            } else if (tag == "ICCP") {
                icc = payload
            }
            pos += 8 + size + (size and 1)
        }
        return WebpParse(riffSize, hasVp8xIcc, icc)
    }

    private fun parseTiffIccTag34675(bytes: ByteArray): ByteArray? {
        val order = if (bytes[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val buf = ByteBuffer.wrap(bytes).order(order)
        val ifdOffset = buf.getInt(4)
        val entryCount = buf.getShort(ifdOffset).toInt() and 0xFFFF
        for (i in 0 until entryCount) {
            val base = ifdOffset + 2 + i * 12
            val tag = buf.getShort(base).toInt() and 0xFFFF
            if (tag == 34675) {
                val count = buf.getInt(base + 4)
                val offset = buf.getInt(base + 8)
                return bytes.copyOfRange(offset, offset + count)
            }
        }
        return null
    }
}
