package com.example

import com.example.core.common.AppResult
import com.example.core.imaging.raw.ByteArrayRandomAccessReader
import com.example.core.imaging.raw.DngGainMapInfo
import com.example.core.imaging.raw.DngIfdParser
import com.example.core.imaging.raw.DngMetadata
import com.example.core.imaging.raw.DngOpcodeParser
import com.example.core.imaging.raw.LosslessJpegDecoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Step4bMalformedDngSafetyTest {

    // --- BUG-016: DngIfdParser huge tile width/height & Long math ---

    @Test
    fun bug016_computeTileGridRejectsOverflowAndOversizedAreas() {
        assertNull(DngIfdParser.computeTileGrid(16, 16, 0L, 16L))
        assertNull(DngIfdParser.computeTileGrid(16, 16, 16L, -1L))
        assertNull(DngIfdParser.computeTileGrid(16, 16, Int.MAX_VALUE.toLong(), 16L))
        assertNull(DngIfdParser.computeTileGrid(16, 16, 0x1_0000_0001L, 16L))
        assertNull(DngIfdParser.computeTileGrid(16, 16, 65_536L, 16L))
        assertNull(DngIfdParser.computeTileGrid(50_000, 50_000, 50_000L, 50_000L))
        assertNull(DngIfdParser.computeTileGrid(16, 16, 20_000L, 20_000L)) // 400M > 200M

        val valid = DngIfdParser.computeTileGrid(imageWidth = 100, imageHeight = 50, tileWidth = 128L, tileHeight = 32L)
        assertNotNull(valid)
        assertEquals(128, valid!!.tileWidth)
        assertEquals(32, valid.tileHeight)
        assertEquals(1, valid.cols)
        assertEquals(2, valid.rows)
        assertEquals(2L, valid.requiredBlocks)
    }

    @Test
    fun bug016_parseRejectsMalformedHugeTileDngAndAcceptsValidTiledDng() {
        val badHugeArea = buildMinimalTiledDng(width = 16, height = 16, tileW = 50_000, tileH = 50_000)
        assertTrue(DngIfdParser.parse(ByteArrayRandomAccessReader(badHugeArea)) is AppResult.Error)

        val badMaxInt = buildMinimalTiledDng(width = 16, height = 16, tileW = Int.MAX_VALUE, tileH = 16)
        assertTrue(DngIfdParser.parse(ByteArrayRandomAccessReader(badMaxInt)) is AppResult.Error)

        val good = buildMinimalTiledDng(width = 16, height = 16, tileW = 16, tileH = 16)
        val parsed = DngIfdParser.parse(ByteArrayRandomAccessReader(good))
        assertTrue("Expected valid tiled DNG to parse, got $parsed", parsed is AppResult.Success)
        val meta = (parsed as AppResult.Success).data
        assertTrue(meta.storage.isTiled)
        assertEquals(16, meta.storage.blockWidth)
        assertEquals(16, meta.storage.blockHeight)
    }

    // --- BUG-017: DngOpcodeParser GainMap overflow bounds ---

    @Test
    fun bug017_gainMapOverflowIsSkippedSafelyWhileValidSiblingsStillParse() {
        // 0x1000_0000 * 0x1000_0000 * 0x0000_0100 == 2^64 == 0L (wraps to 0 in unchecked Long math)
        val longOverflowGm = buildGainMapPayload(
            mapPointsV = 0x1000_0000,
            mapPointsH = 0x1000_0000,
            mapPlanes = 0x0000_0100
        )
        // Int overflow (65536 * 65536 * 1 == 0 in Int)
        val intOverflowGm = buildGainMapPayload(
            mapPointsV = 65_536,
            mapPointsH = 65_536,
            mapPlanes = 1
        )
        val validVignette = ByteBuffer.allocate(7 * 8).order(ByteOrder.BIG_ENDIAN).apply {
            putDouble(0.1) // k0
            putDouble(0.0) // k1
            putDouble(0.0) // k2
            putDouble(0.0) // k3
            putDouble(0.0) // k4
            putDouble(0.5) // cx
            putDouble(0.5) // cy
        }.array()

        val listBytes = buildOpcodeList(
            DngOpcodeParser.OPCODE_GAIN_MAP to longOverflowGm,
            DngOpcodeParser.OPCODE_GAIN_MAP to intOverflowGm,
            DngOpcodeParser.OPCODE_FIX_VIGNETTE_RADIAL to validVignette
        )
        val profile = DngOpcodeParser.parseLists(listOf(DngIfdParser.TAG_OPCODE_LIST_3 to listBytes))
        assertNotNull(profile)
        assertTrue(profile!!.gainMaps.isEmpty())
        assertEquals(2, profile.skippedOpcodeCount)
        assertNotNull(profile.fixVignetteRadial)
        assertEquals(0.1, profile.fixVignetteRadial!!.k0, 1e-9)
    }

    @Test
    fun bug017_validGainMapParsesAndHighBitRowPitchDoesNotWrap() {
        val gains = floatArrayOf(1.0f, 1.2f, 1.1f, 1.3f)
        val validGm = buildGainMapPayload(
            mapPointsV = 2,
            mapPointsH = 2,
            mapPlanes = 1,
            rowPitch = 1,
            colPitch = 1,
            gains = gains
        )
        val listBytes = buildOpcodeList(DngOpcodeParser.OPCODE_GAIN_MAP to validGm)
        val profile = DngOpcodeParser.parseLists(listOf(DngIfdParser.TAG_OPCODE_LIST_2 to listBytes))
        assertNotNull(profile)
        assertEquals(1, profile!!.gainMaps.size)
        val gm = profile.gainMaps.first()
        assertTrue(gm.isApplicable)
        assertArrayEquals(gains, gm.gains, 1e-6f)

        // rowPitch = 0x8000_0001 must NOT wrap to negative int and pass (rowPitch <= 1).
        val badPitchGm = buildGainMapPayload(
            mapPointsV = 2,
            mapPointsH = 2,
            mapPlanes = 1,
            rowPitch = 0x8000_0001.toInt(),
            colPitch = 1,
            gains = gains
        )
        val badPitchProfile = DngOpcodeParser.parseLists(
            listOf(DngIfdParser.TAG_OPCODE_LIST_2 to buildOpcodeList(DngOpcodeParser.OPCODE_GAIN_MAP to badPitchGm))
        )
        assertNotNull(badPitchProfile)
        assertEquals(1, badPitchProfile!!.gainMaps.size)
        assertNull(badPitchProfile.gainMaps.first().gains)
        assertFalse(badPitchProfile.gainMaps.first().isApplicable)

        // Direct isApplicable overflow check
        val overflowingInfo = DngGainMapInfo(
            top = 0, left = 0, bottom = 10, right = 10,
            plane = 0, planes = 1,
            mapPointsV = 65_536, mapPointsH = 65_536, mapPlanes = 1,
            sourceTag = DngIfdParser.TAG_OPCODE_LIST_2,
            gains = floatArrayOf(1f)
        )
        assertFalse(overflowingInfo.isApplicable)
    }

    // --- BUG-018: LosslessJpegDecoder invalid Huffman tables & restart-row predictor 1 ---

    @Test(expected = IOException::class)
    fun bug018_oversubscribedLength1HuffmanTableThrowsIoException() {
        val counts = IntArray(16).apply { this[0] = 3 } // only 2 codes exist at length 1
        val symbols = byteArrayOf(0, 1, 2)
        val stream = buildLj92WithDht(width = 2, height = 1, precision = 8, predictor = 1, counts = counts, symbols = symbols)
        LosslessJpegDecoder.decodeToU16(stream, expectedWidth = 2, expectedHeight = 1)
    }

    @Test(expected = IOException::class)
    fun bug018_crossLengthOversubscribedHuffmanTableThrowsIoException() {
        val counts = IntArray(16).apply {
            this[0] = 1 // uses 1 of 2
            this[1] = 3 // leaves only 2 codes at length 2
        }
        val symbols = byteArrayOf(0, 1, 2, 3)
        val stream = buildLj92WithDht(width = 2, height = 1, precision = 8, predictor = 1, counts = counts, symbols = symbols)
        LosslessJpegDecoder.decodeToU16(stream, expectedWidth = 2, expectedHeight = 1)
    }

    @Test(expected = IOException::class)
    fun bug018_emptyHuffmanTableThrowsIoException() {
        val counts = IntArray(16)
        val stream = buildLj92WithDht(width = 2, height = 1, precision = 8, predictor = 1, counts = counts, symbols = ByteArray(0))
        LosslessJpegDecoder.decodeToU16(stream, expectedWidth = 2, expectedHeight = 1)
    }

    @Test
    fun bug018_firstRowAfterRestartMarkerUsesPredictor1() {
        // 8-bit, 3x3 single-component stream, SOS predictor = 2 (vertical: Rb), DRI = 3 (1 restart per row).
        // Huffman table: single 1-bit code `0` -> cat 0 (diff = 0). Wait: better to encode actual diffs so
        // predictor 1 (Ra) and predictor 2 (Rb) produce strictly different pixels!
        // Table: code `0` (len 1) -> cat 0 (diff = 0), code `10` (len 2) -> cat 4 (4 extra bits).
        // Default prediction = 1 << (8 - 1) = 128.
        // Row 0: [128, 138 (+10), 138 (0)]  (predictor 1)
        // RST0 at start of Row 1:
        //   If bug present (uses predictor 2 = Rb on col 1 & 2): col 1 = 138 + 0 = 138, col 2 = 138 + 0 = 138.
        //   Correct (uses predictor 1 = Ra on row after RST0):
        //     col 0 = defaultPred(128) + diff(0) = 128
        //     col 1 = Ra(128) + diff(0) = 128
        //     col 2 = Ra(128) + diff(0) = 128
        val baos = ByteArrayOutputStream()
        fun u16(v: Int) {
            baos.write((v ushr 8) and 0xFF)
            baos.write(v and 0xFF)
        }
        // SOI
        baos.write(0xFF); baos.write(0xD8)
        // SOF3 (8-bit, height=3, width=3, nf=1)
        baos.write(0xFF); baos.write(0xC3)
        u16(11)
        baos.write(8)
        u16(3)
        u16(3)
        baos.write(1)
        baos.write(1); baos.write(0x11); baos.write(0)
        // DHT: table 0, len1=1 (cat 0 -> code 0), len2=1 (cat 4 -> code 10)
        baos.write(0xFF); baos.write(0xC4)
        u16(2 + 1 + 16 + 2)
        baos.write(0)
        baos.write(1) // len 1
        baos.write(1) // len 2
        repeat(14) { baos.write(0) }
        baos.write(0) // cat 0
        baos.write(4) // cat 4
        // DRI: restartInterval = 3 (start of each row)
        baos.write(0xFF); baos.write(0xDD)
        u16(4)
        u16(3)
        // SOS (ns=1, predictor=2, pt=0)
        baos.write(0xFF); baos.write(0xDA)
        u16(8)
        baos.write(1)
        baos.write(1); baos.write(0)
        baos.write(2) // predictor 2 (vertical Rb)
        baos.write(0)
        baos.write(0)

        // Row 0 bits: cat0(0), cat4(+10 = 1010)(10 1010), cat0(0) => 0 101010 0 = 0x54
        baos.write(0x54)
        // RST0
        baos.write(0xFF); baos.write(0xD0)
        // Row 1 bits: cat0(0), cat0(0), cat0(0) => 00000000 = 0x00
        baos.write(0x00)
        // RST1
        baos.write(0xFF); baos.write(0xD1)
        // Row 2 bits: cat4(-12 = 0011)(10 0011), cat0(0), cat0(0) => 10001100 = 0x8C
        baos.write(0x8C)
        // EOI
        baos.write(0xFF); baos.write(0xD9)

        val decoded = LosslessJpegDecoder.decodeToU16(baos.toByteArray(), expectedWidth = 3, expectedHeight = 3)
        val expected = shortArrayOf(
            128, 138, 138, // row 0: defaultPred=128, +10=138, +0=138
            128, 128, 128, // row 1 (after RST0): MUST use predictor 1 (Ra), not row 0's 138!
            116, 116, 116  // row 2 (after RST1): defaultPred=128 - 12 = 116, then Ra=116, Ra=116
        )
        assertArrayEquals(expected, decoded)
    }

    @Test
    fun bug018_secondRowWithinSameRestartIntervalStillUsesSosPredictor() {
        // Same 3x3 image with predictor = 2, but DRI = 6 (restart only before row 2).
        // Row 0: [128, 138, 138]
        // Row 1 (NO restart): col 0 uses Rb(128), col 1 uses Rb(138), col 2 uses Rb(138)
        // RST0 before Row 2: col 0 uses defaultPred(128), col 1 & 2 use Ra(128)!
        val baos = ByteArrayOutputStream()
        fun u16(v: Int) {
            baos.write((v ushr 8) and 0xFF)
            baos.write(v and 0xFF)
        }
        baos.write(0xFF); baos.write(0xD8)
        baos.write(0xFF); baos.write(0xC3)
        u16(11); baos.write(8); u16(3); u16(3); baos.write(1)
        baos.write(1); baos.write(0x11); baos.write(0)
        baos.write(0xFF); baos.write(0xC4)
        u16(2 + 1 + 16 + 2); baos.write(0); baos.write(1); baos.write(1)
        repeat(14) { baos.write(0) }
        baos.write(0); baos.write(4)
        baos.write(0xFF); baos.write(0xDD)
        u16(4); u16(6) // restart after 2 rows
        baos.write(0xFF); baos.write(0xDA)
        u16(8); baos.write(1); baos.write(1); baos.write(0); baos.write(2); baos.write(0); baos.write(0)

        // Row 0: 0 101010 0 = 0x54 (padded to byte? No, continuous bits until RST0!)
        // 6 MCUs: row 0 = 0, 101010, 0 (8 bits), row 1 = 0, 0, 0 (3 bits -> padded with 0s = 0x00)
        baos.write(0x54)
        baos.write(0x00)
        baos.write(0xFF); baos.write(0xD0)
        // Row 2: 0, 0, 0
        baos.write(0x00)
        baos.write(0xFF); baos.write(0xD9)

        val decoded = LosslessJpegDecoder.decodeToU16(baos.toByteArray(), expectedWidth = 3, expectedHeight = 3)
        val expected = shortArrayOf(
            128, 138, 138, // row 0: defaultPred + predictor 1
            128, 138, 138, // row 1: predictor 2 (Rb from row 0)
            128, 128, 128  // row 2 (after RST0): defaultPred + predictor 1
        )
        assertArrayEquals(expected, decoded)
    }

    // --- Test builders ---

    private fun buildGainMapPayload(
        mapPointsV: Int,
        mapPointsH: Int,
        mapPlanes: Int,
        rowPitch: Int = 1,
        colPitch: Int = 1,
        gains: FloatArray = FloatArray(0)
    ): ByteArray = ByteBuffer.allocate(76 + gains.size * 4).order(ByteOrder.BIG_ENDIAN).apply {
        putInt(0); putInt(0); putInt(16); putInt(16) // top, left, bottom, right
        putInt(0); putInt(1) // plane, planes
        putInt(rowPitch); putInt(colPitch)
        putInt(mapPointsV); putInt(mapPointsH)
        putDouble(1.0); putDouble(1.0) // spacing V/H
        putDouble(0.0); putDouble(0.0) // origin V/H
        putInt(mapPlanes)
        for (g in gains) putFloat(g)
    }.array()

    private fun buildOpcodeList(vararg opcodes: Pair<Int, ByteArray>): ByteArray {
        val total = 4 + opcodes.sumOf { 16 + it.second.size }
        return ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(opcodes.size)
            for ((id, payload) in opcodes) {
                putInt(id)
                putInt(0x01040000) // spec version
                putInt(0) // flags
                putInt(payload.size)
                put(payload)
            }
        }.array()
    }

    private fun buildLj92WithDht(
        width: Int,
        height: Int,
        precision: Int,
        predictor: Int,
        counts: IntArray,
        symbols: ByteArray
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        fun u16(v: Int) {
            baos.write((v ushr 8) and 0xFF)
            baos.write(v and 0xFF)
        }
        baos.write(0xFF); baos.write(0xD8)
        baos.write(0xFF); baos.write(0xC3)
        u16(11); baos.write(precision); u16(height); u16(width); baos.write(1)
        baos.write(1); baos.write(0x11); baos.write(0)
        baos.write(0xFF); baos.write(0xC4)
        u16(2 + 1 + 16 + symbols.size)
        baos.write(0)
        for (c in counts) baos.write(c)
        baos.write(symbols)
        baos.write(0xFF); baos.write(0xDA)
        u16(8); baos.write(1); baos.write(1); baos.write(0); baos.write(predictor); baos.write(0); baos.write(0)
        baos.write(0x00)
        baos.write(0xFF); baos.write(0xD9)
        return baos.toByteArray()
    }

    private fun buildMinimalTiledDng(width: Int, height: Int, tileW: Int, tileH: Int): ByteArray {
        val order = ByteOrder.LITTLE_ENDIAN
        val entries = ArrayList<Triple<Int, Int, Int>>() // tag, type, value
        entries += Triple(DngIfdParser.TAG_IMAGE_WIDTH, 4, width)
        entries += Triple(DngIfdParser.TAG_IMAGE_LENGTH, 4, height)
        entries += Triple(DngIfdParser.TAG_BITS_PER_SAMPLE, 3, 16)
        entries += Triple(DngIfdParser.TAG_COMPRESSION, 3, 1)
        entries += Triple(DngIfdParser.TAG_PHOTOMETRIC_INTERPRETATION, 3, DngMetadata.PHOTOMETRIC_CFA)
        entries += Triple(DngIfdParser.TAG_SAMPLES_PER_PIXEL, 3, 1)
        entries += Triple(DngIfdParser.TAG_TILE_WIDTH, 4, tileW)
        entries += Triple(DngIfdParser.TAG_TILE_LENGTH, 4, tileH)

        val ifdStart = 8
        val entryCount = entries.size + 4 // + tileOffsets, tileByteCounts, cfaPattern, dngVersion
        val dataStart = ifdStart + 2 + entryCount * 12 + 4
        val tileBytesSize = width * height * 2
        val buf = ByteBuffer.allocate(dataStart + tileBytesSize).order(order)
        buf.put('I'.code.toByte()); buf.put('I'.code.toByte())
        buf.putShort(42)
        buf.putInt(ifdStart)
        buf.putShort(entryCount.toShort())

        fun writeEntry(tag: Int, type: Int, count: Int, writeVal: () -> Unit) {
            buf.putShort(tag.toShort())
            buf.putShort(type.toShort())
            buf.putInt(count)
            val startPos = buf.position()
            writeVal()
            buf.position(startPos + 4)
        }

        val allTags = ArrayList<Pair<Int, () -> Unit>>()
        for ((tag, type, v) in entries) {
            allTags += tag to {
                writeEntry(tag, type, 1) {
                    if (type == 3) buf.putShort(v.toShort()) else buf.putInt(v)
                }
            }
        }
        allTags += DngIfdParser.TAG_TILE_OFFSETS to {
            writeEntry(DngIfdParser.TAG_TILE_OFFSETS, 4, 1) { buf.putInt(dataStart) }
        }
        allTags += DngIfdParser.TAG_TILE_BYTE_COUNTS to {
            writeEntry(DngIfdParser.TAG_TILE_BYTE_COUNTS, 4, 1) { buf.putInt(tileBytesSize) }
        }
        allTags += DngIfdParser.TAG_CFA_PATTERN to {
            writeEntry(DngIfdParser.TAG_CFA_PATTERN, 1, 4) { buf.put(byteArrayOf(0, 1, 1, 2)) }
        }
        allTags += DngIfdParser.TAG_DNG_VERSION to {
            writeEntry(DngIfdParser.TAG_DNG_VERSION, 1, 4) { buf.put(byteArrayOf(1, 4, 0, 0)) }
        }
        allTags.sortBy { it.first }
        for ((_, fn) in allTags) fn()
        buf.putInt(0) // next IFD = 0
        return buf.array()
    }
}
