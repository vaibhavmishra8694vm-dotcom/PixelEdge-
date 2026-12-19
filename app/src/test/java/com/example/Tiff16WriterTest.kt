package com.example

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.IccProfileBuilder
import com.example.core.imaging.Tiff16Writer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.color.ICC_Profile
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

class Tiff16WriterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun uncompressed16BitTiffRoundTripsMultiStripExact() {
        val width = 20
        val height = 19 // not a multiple of rowsPerStrip to test partial final strip
        val rowsPerStrip = 6
        val file = tempFolder.newFile("out_raw.tiff")
        val pixels = ShortArray(width * height * 3) { i ->
            ((i * 257) and 0xFFFF).toShort()
        }

        Tiff16Writer(
            outputFile = file,
            width = width,
            height = height,
            rowsPerStrip = rowsPerStrip,
            useDeflate = false
        ).use { writer ->
            var y = 0
            while (y < height) {
                val count = minOf(rowsPerStrip, height - y)
                val strip = ShortArray(count * width * 3)
                System.arraycopy(pixels, y * width * 3, strip, 0, strip.size)
                writer.writeStripU16(strip, count)
                y += count
            }
            writer.finish()
        }

        val parsed = readBackTiff16(file)
        assertEquals(width, parsed.width)
        assertEquals(height, parsed.height)
        assertEquals(Tiff16Writer.COMPRESSION_NONE, parsed.compression)
        assertEquals(3, parsed.samplesPerPixel)
        assertEquals(listOf(16, 16, 16), parsed.bitsPerSample)
        assertEquals(4, parsed.stripCount)
        assertEquals(pixels.size, parsed.samples.size)
        for (i in pixels.indices) {
            assertEquals("sample mismatch at $i", pixels[i].toInt() and 0xFFFF, parsed.samples[i].toInt() and 0xFFFF)
        }
    }

    @Test
    fun deflate16BitTiffWithHorizontalPredictorRoundTripsAndCompresses() {
        val width = 64
        val height = 40
        val rowsPerStrip = 12
        val rawFile = tempFolder.newFile("grad_raw.tiff")
        val zipFile = tempFolder.newFile("grad_zip.tiff")

        // Smooth 16-bit gradient (should compress dramatically with Predictor=2 + Deflate)
        val pixels = ShortArray(width * height * 3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val idx = (y * width + x) * 3
                pixels[idx] = (x * 1024).coerceIn(0, 65535).toShort()
                pixels[idx + 1] = ((x + y) * 512).coerceIn(0, 65535).toShort()
                pixels[idx + 2] = (y * 1600).coerceIn(0, 65535).toShort()
            }
        }

        fun writeFile(file: File, deflate: Boolean) {
            Tiff16Writer(file, width, height, rowsPerStrip, useDeflate = deflate).use { w ->
                var y = 0
                while (y < height) {
                    val rows = minOf(rowsPerStrip, height - y)
                    val strip = ShortArray(rows * width * 3)
                    System.arraycopy(pixels, y * width * 3, strip, 0, strip.size)
                    w.writeStripU16(strip, rows)
                    y += rows
                }
                w.finish()
            }
        }

        writeFile(rawFile, deflate = false)
        writeFile(zipFile, deflate = true)

        assertTrue(
            "Expected Deflate TIFF (${zipFile.length()}) < uncompressed (${rawFile.length()})",
            zipFile.length() < rawFile.length()
        )

        val parsed = readBackTiff16(zipFile)
        assertEquals(Tiff16Writer.COMPRESSION_DEFLATE, parsed.compression)
        assertEquals(Tiff16Writer.PREDICTOR_HORIZONTAL, parsed.predictor)
        for (i in pixels.indices) {
            assertEquals("deflate sample mismatch at $i", pixels[i].toInt() and 0xFFFF, parsed.samples[i].toInt() and 0xFFFF)
        }
    }

    @Test
    fun exportModelsIncludeTiff16PresetAndEstimator() {
        val preset = ExportPresetProfile.ARCHIVAL_TIFF_16
        val opts = preset.toExportOptions()
        assertEquals(ExportFormat.TIFF_16, opts.format)
        assertTrue(opts.tiffDeflateCompression)
        assertTrue(preset.matches(opts))
        assertEquals(
            ExportPresetProfile.ARCHIVAL_TIFF_16,
            ExportPresetProfile.matchBuiltIn(ExportOptions(format = ExportFormat.TIFF_16, tiffDeflateCompression = true))
        )
        val zipEst = ExportPlanner.estimateOutputBytes(1000, 1000, ExportFormat.TIFF_16, 100, tiffDeflateCompression = true)
        val rawEst = ExportPlanner.estimateOutputBytes(1000, 1000, ExportFormat.TIFF_16, 100, tiffDeflateCompression = false)
        assertTrue("Expected compressed TIFF estimate ($zipEst) < uncompressed ($rawEst)", zipEst < rawEst)
    }

    @Test
    fun iccProfileTagEmbeddedAndValidForSrgbAndDisplayP3() {
        for (target in DisplayColorTarget.entries) {
            val icc = IccProfileBuilder.forColorTarget(target)
            // Validate ICC v2.4 header + JDK ICC parser
            val iccBb = ByteBuffer.wrap(icc).order(ByteOrder.BIG_ENDIAN)
            assertEquals(icc.size, iccBb.getInt(0))
            assertEquals("acsp", String(icc, 36, 4, Charsets.US_ASCII))
            assertEquals("RGB ", String(icc, 16, 4, Charsets.US_ASCII))
            assertEquals("XYZ ", String(icc, 20, 4, Charsets.US_ASCII))
            val parsedProfile = ICC_Profile.getInstance(icc)
            assertEquals(ICC_Profile.CLASS_DISPLAY, parsedProfile.profileClass)
            assertEquals(3, parsedProfile.numComponents)

            val file = tempFolder.newFile("icc_${target.name}.tiff")
            val pixels = ShortArray(4 * 4 * 3) { 32768.toShort() }
            Tiff16Writer(
                outputFile = file,
                width = 4,
                height = 4,
                rowsPerStrip = 4,
                useDeflate = true,
                iccProfileBytes = icc
            ).use { w ->
                w.writeStripU16(pixels, 4)
                w.finish()
            }

            val parsed = readBackTiff16(file)
            assertNotNull("Expected tag 34675 (InterColorProfile) for $target", parsed.iccProfileBytes)
            assertTrue("Expected sorted IFD tags for $target", parsed.tagsStrictlyAscending)
            assertEquals(Tiff16Writer.TYPE_UNDEFINED, parsed.iccTagType)
            assertArrayEquals(icc, parsed.iccProfileBytes)
        }
    }

    @Test
    fun sceneToneRollOffIsNonDestructiveEditGraphParam() {
        val graph = EditGraph.defaultStudioGraph("content://sample.dng")
        val exp = graph.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        assertEquals(1f, graph.sceneToneRollOffAmount(fallbackEnabled = true), 1e-5f)

        val linearGraph = graph.updateParameter(
            exp.id,
            EditGraph.PARAM_SCENE_TONE_ROLLOFF,
            NodeParamValue.FloatValue(0f)
        )
        assertEquals(0f, linearGraph.sceneToneRollOffAmount(fallbackEnabled = true), 1e-5f)

        val halfGraph = graph.updateParameter(
            exp.id,
            EditGraph.PARAM_SCENE_TONE_ROLLOFF,
            NodeParamValue.FloatValue(0.42f)
        )
        assertEquals(0.42f, halfGraph.sceneToneRollOffAmount(fallbackEnabled = true), 1e-5f)

        val disabledGraph = halfGraph.toggleNodeEnabled(exp.id)
        assertEquals(0f, disabledGraph.sceneToneRollOffAmount(fallbackEnabled = true), 1e-5f)
    }

    private data class ParsedTiff(
        val width: Int,
        val height: Int,
        val compression: Int,
        val predictor: Int,
        val samplesPerPixel: Int,
        val bitsPerSample: List<Int>,
        val stripCount: Int,
        val samples: ShortArray,
        val iccProfileBytes: ByteArray?,
        val iccTagType: Int,
        val tagsStrictlyAscending: Boolean
    )

    private fun readBackTiff16(file: File): ParsedTiff {
        val bytes = file.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals('I'.code.toByte(), bytes[0])
        assertEquals('I'.code.toByte(), bytes[1])
        assertEquals(42.toShort(), bb.getShort(2))
        val ifdOffset = bb.getInt(4)
        val count = bb.getShort(ifdOffset).toInt() and 0xFFFF

        var width = 0
        var height = 0
        var compression = 1
        var predictor = 1
        var spp = 0
        var rowsPerStrip = 0
        var bps = emptyList<Int>()
        var stripOffsets = IntArray(0)
        var stripByteCounts = IntArray(0)
        var iccBytes: ByteArray? = null
        var iccType = -1
        var prevTag = -1
        var tagsAscending = true

        for (i in 0 until count) {
            val base = ifdOffset + 2 + i * 12
            val tag = bb.getShort(base).toInt() and 0xFFFF
            if (tag <= prevTag) tagsAscending = false
            prevTag = tag
            val type = bb.getShort(base + 2).toInt() and 0xFFFF
            val cnt = bb.getInt(base + 4)
            val valOff = bb.getInt(base + 8)
            fun readIntVal(): Int = if (type == 3) (bb.getShort(base + 8).toInt() and 0xFFFF) else valOff
            fun readLongArray(): IntArray = if (cnt == 1) {
                intArrayOf(readIntVal())
            } else {
                IntArray(cnt) { bb.getInt(valOff + it * 4) }
            }
            when (tag) {
                Tiff16Writer.TAG_IMAGE_WIDTH -> width = readIntVal()
                Tiff16Writer.TAG_IMAGE_LENGTH -> height = readIntVal()
                Tiff16Writer.TAG_COMPRESSION -> compression = readIntVal()
                Tiff16Writer.TAG_PREDICTOR -> predictor = readIntVal()
                Tiff16Writer.TAG_SAMPLES_PER_PIXEL -> spp = readIntVal()
                Tiff16Writer.TAG_ROWS_PER_STRIP -> rowsPerStrip = readIntVal()
                Tiff16Writer.TAG_BITS_PER_SAMPLE -> bps = List(cnt) { bb.getShort(valOff + it * 2).toInt() and 0xFFFF }
                Tiff16Writer.TAG_STRIP_OFFSETS -> stripOffsets = readLongArray()
                Tiff16Writer.TAG_STRIP_BYTE_COUNTS -> stripByteCounts = readLongArray()
                Tiff16Writer.TAG_ICC_PROFILE -> {
                    iccType = type
                    iccBytes = bytes.copyOfRange(valOff, valOff + cnt)
                }
            }
        }

        val outSamples = ShortArray(width * height * spp)
        var dstRow = 0
        for (s in stripOffsets.indices) {
            val rawStrip = bytes.copyOfRange(stripOffsets[s], stripOffsets[s] + stripByteCounts[s])
            val decodedBytes = if (compression == Tiff16Writer.COMPRESSION_DEFLATE) {
                inflate(rawStrip)
            } else {
                rawStrip
            }
            val stripRows = minOf(rowsPerStrip, height - dstRow)
            val sbb = ByteBuffer.wrap(decodedBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (ry in 0 until stripRows) {
                var prevR = 0
                var prevG = 0
                var prevB = 0
                for (x in 0 until width) {
                    val bOff = (ry * width + x) * spp * 2
                    var r = sbb.getShort(bOff).toInt() and 0xFFFF
                    var g = sbb.getShort(bOff + 2).toInt() and 0xFFFF
                    var b = sbb.getShort(bOff + 4).toInt() and 0xFFFF
                    if (predictor == Tiff16Writer.PREDICTOR_HORIZONTAL) {
                        r = (r + prevR) and 0xFFFF
                        g = (g + prevG) and 0xFFFF
                        b = (b + prevB) and 0xFFFF
                        prevR = r
                        prevG = g
                        prevB = b
                    }
                    val outIdx = ((dstRow + ry) * width + x) * spp
                    outSamples[outIdx] = r.toShort()
                    outSamples[outIdx + 1] = g.toShort()
                    outSamples[outIdx + 2] = b.toShort()
                }
            }
            dstRow += stripRows
        }
        return ParsedTiff(
            width = width,
            height = height,
            compression = compression,
            predictor = predictor,
            samplesPerPixel = spp,
            bitsPerSample = bps,
            stripCount = stripOffsets.size,
            samples = outSamples,
            iccProfileBytes = iccBytes,
            iccTagType = iccType,
            tagsStrictlyAscending = tagsAscending
        )
    }

    private fun inflate(compressed: ByteArray): ByteArray {
        val inflater = Inflater(false)
        inflater.setInput(compressed)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n > 0) out.write(buf, 0, n) else break
        }
        inflater.end()
        return out.toByteArray()
    }
}
