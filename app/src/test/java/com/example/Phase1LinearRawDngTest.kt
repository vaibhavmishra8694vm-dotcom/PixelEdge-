package com.example

import android.graphics.Bitmap
import android.graphics.Color
import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.imaging.raw.ByteArrayRandomAccessReader
import com.example.core.imaging.raw.DngCompression
import com.example.core.imaging.raw.DngIfdParser
import com.example.core.imaging.raw.DngLinearRawDecoder
import com.example.core.imaging.raw.DngMetadata
import com.example.core.imaging.raw.DngOpcodeParser
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.LosslessJpegDecoder
import com.example.core.imaging.raw.RawColorMath
import com.example.core.imaging.raw.RawDecodePath
import kotlinx.coroutines.test.runTest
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
import java.util.zip.Deflater
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase1LinearRawDngTest {

    @Test
    fun linearRawUncompressed16BitAnd12BitPackedAnd4SampleIgnored() = runTest {
        val w = 8
        val h = 6
        // 16-bit 3-sample chunky
        val dng16 = buildLinearDng(
            width = w,
            height = h,
            bps = 16,
            spp = 3,
            blackLevel = intArrayOf(100, 110, 120),
            whiteLevel = 65535,
            rawBytes = packU16Rgb(w, h, 3) { x, y, c -> (1000 + x * 500 + y * 300 + c * 200) and 0xFFFF }
        )
        val dec16 = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(dng16)) as AppResult.Success).data
        assertTrue(dec16.metadata.isLinearDng)
        assertFalse(dec16.metadata.ignoredExtraChannel)
        val blk16 = dec16.decodeRgbBlock(0, 0)
        assertEquals((1000 + 2 * 500 + 3 * 300 + 0).toFloat(), blk16.rgb[(3 * w + 2) * 3], 0.5f)
        assertEquals((1000 + 2 * 500 + 3 * 300 + 400).toFloat(), blk16.rgb[(3 * w + 2) * 3 + 2], 0.5f)

        // 12-bit packed 3-sample
        val dng12 = buildLinearDng(
            width = w,
            height = h,
            bps = 12,
            spp = 3,
            blackLevel = intArrayOf(0, 0, 0),
            whiteLevel = 4095,
            rawBytes = packBitsRgb(w, h, 3, 12) { x, y, c -> (200 + x * 100 + y * 50 + c * 77) and 0xFFF }
        )
        val dec12 = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(dng12)) as AppResult.Success).data
        val blk12 = dec12.decodeRgbBlock(0, 0)
        assertEquals((200 + 5 * 100 + 2 * 50 + 1 * 77).toFloat(), blk12.rgb[(2 * w + 5) * 3 + 1], 0.5f)

        // 4-sample LinearRaw sets ignoredExtraChannel = true and decodes first 3 channels cleanly
        val dng4 = buildLinearDng(
            width = 4,
            height = 4,
            bps = 16,
            spp = 4,
            blackLevel = intArrayOf(0, 0, 0),
            whiteLevel = 65535,
            rawBytes = packU16Rgb(4, 4, 4) { x, y, c -> if (c == 3) 42 else (1000 + x * 100 + y * 10 + c * 500) }
        )
        val dec4 = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(dng4)) as AppResult.Success).data
        assertTrue(dec4.metadata.ignoredExtraChannel)
        val blk4 = dec4.decodeRgbBlock(0, 0)
        assertEquals(2110f, blk4.rgb[(1 * 4 + 1) * 3 + 2], 0.5f)
    }

    @Test
    fun linearRawTiledAndPlanarDecodeExact() = runTest {
        val w = 8
        val h = 8
        val tileW = 4
        val tileH = 4
        val tiles = ArrayList<ByteArray>()
        for (ty in 0 until 2) {
            for (tx in 0 until 2) {
                tiles += packU16Rgb(tileW, tileH, 3) { lx, ly, c ->
                    val gx = tx * tileW + lx
                    val gy = ty * tileH + ly
                    500 + gx * 1000 + gy * 100 + c * 17
                }
            }
        }
        val tiledDng = buildLinearDngMultiBlock(
            width = w, height = h, bps = 16, spp = 3, isTiled = true,
            blockW = tileW, blockH = tileH, planar = false, blocks = tiles
        )
        val decTiled = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(tiledDng)) as AppResult.Success).data
        val regionRes = decTiled.decodeLinearRegionToRgba16F(0, 0, w, h)
        assertTrue(regionRes is AppResult.Success)
        assertTrue(decTiled.metadata.isRandomAccessFriendly)

        // Planar 3-channel (R strip, G strip, B strip)
        val planes = (0 until 3).map { ch ->
            packU16SinglePlane(w, h) { x, y -> 1000 + ch * 10000 + y * 100 + x * 7 }
        }
        val planarDng = buildLinearDngMultiBlock(
            width = w, height = h, bps = 16, spp = 3, isTiled = false,
            blockW = w, blockH = h, planar = true, blocks = planes
        )
        val decPlanar = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(planarDng)) as AppResult.Success).data
        val blkPlanar = decPlanar.decodeRgbBlock(0, 0)
        assertEquals(1000f + 0f + 300f + 14f, blkPlanar.rgb[(3 * w + 2) * 3], 0.5f)
        assertEquals(1000f + 10000f + 300f + 14f, blkPlanar.rgb[(3 * w + 2) * 3 + 1], 0.5f)
        assertEquals(1000f + 20000f + 300f + 14f, blkPlanar.rgb[(3 * w + 2) * 3 + 2], 0.5f)
    }

    @Test
    fun linearRawHalfFloatAndFloat32PreserveHighlightsAboveOne() = runTest {
        val w = 4
        val h = 4
        // 16-bit half-float
        val hfBuf = ByteBuffer.allocate(w * h * 3 * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until w * h) {
            hfBuf.putShort(HalfFloatCodec.floatToHalf(2.5f))
            hfBuf.putShort(HalfFloatCodec.floatToHalf(0.5f))
            hfBuf.putShort(HalfFloatCodec.floatToHalf(0.25f))
        }
        val hfDng = buildLinearDng(
            width = w, height = h, bps = 16, spp = 3, sampleFormat = 3,
            blackLevel = intArrayOf(0, 0, 0), whiteLevel = 1, rawBytes = hfBuf.array()
        )
        val hfDec = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(hfDng)) as AppResult.Success).data
        assertTrue(hfDec.metadata.isFloatingPoint)
        val hfOut = (hfDec.decodeLinearRegionToRgba16F(0, 0, w, h) as AppResult.Success).data
        val rOut = HalfFloatCodec.halfToFloat(hfOut.halfFloatRgba.get(0))
        assertTrue("Expected highlight > 2.0 preserved in half-float LinearRaw, got $rOut", rOut > 2.0f)

        // 32-bit float
        val f32Buf = ByteBuffer.allocate(w * h * 3 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until w * h) {
            f32Buf.putFloat(3.25f)
            f32Buf.putFloat(1.0f)
            f32Buf.putFloat(0.125f)
        }
        val f32Dng = buildLinearDng(
            width = w, height = h, bps = 32, spp = 3, sampleFormat = 3,
            blackLevel = intArrayOf(0, 0, 0), whiteLevel = 1, rawBytes = f32Buf.array()
        )
        val f32Dec = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(f32Dng)) as AppResult.Success).data
        val f32Out = (f32Dec.decodeLinearRegionToRgba16F(0, 0, w, h) as AppResult.Success).data
        assertEquals(3.25f, HalfFloatCodec.halfToFloat(f32Out.halfFloatRgba.get(0)), 0.05f)
    }

    @Test
    fun linearRaw3ComponentLosslessJpegRoundTripExact() = runTest {
        val w = 8
        val h = 6
        val samples = ShortArray(w * h * 3) { i ->
            val p = i / 3
            val c = i % 3
            val x = p % w
            val y = p / w
            (2000 + x * 400 + y * 300 + c * 900).coerceIn(0, 16383).toShort()
        }
        val ljBytes = encodeLosslessJpegMultiComponent(samples, w, h, nc = 3, precision = 14)
        val direct = LosslessJpegDecoder.decodeToU16(ljBytes, expectedWidth = w * 3, expectedHeight = h)
        for (i in samples.indices) {
            assertEquals("LJ92 3ch mismatch at $i", samples[i].toInt() and 0xFFFF, direct[i].toInt() and 0xFFFF)
        }

        val dng = buildLinearDng(
            width = w, height = h, bps = 14, spp = 3, compression = 7,
            blackLevel = intArrayOf(0, 0, 0), whiteLevel = 16383, rawBytes = ljBytes
        )
        val dec = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(dng)) as AppResult.Success).data
        val blk = dec.decodeRgbBlock(0, 0)
        for (p in 0 until w * h) {
            for (c in 0 until 3) {
                assertEquals(samples[p * 3 + c].toInt().toFloat(), blk.rgb[p * 3 + c], 0.1f)
            }
        }
    }

    @Test
    fun linearRawDeflateWithHorizontalAndFloatPredictors() = runTest {
        val w = 8
        val h = 4
        // Deflate + Predictor 2 (horizontal 16-bit differencing)
        val raw16 = packU16Rgb(w, h, 3) { x, y, c -> (1000 + x * 300 + y * 100 + c * 50) and 0xFFFF }
        val encoded16 = raw16.copyOf()
        for (y in 0 until h) {
            val base = y * w * 3 * 2
            for (s in w * 3 - 1 downTo 3) {
                val off = base + s * 2
                val prevOff = base + (s - 3) * 2
                val cur = (encoded16[off].toInt() and 0xFF) or ((encoded16[off + 1].toInt() and 0xFF) shl 8)
                val prev = (encoded16[prevOff].toInt() and 0xFF) or ((encoded16[prevOff + 1].toInt() and 0xFF) shl 8)
                val diff = (cur - prev) and 0xFFFF
                encoded16[off] = (diff and 0xFF).toByte()
                encoded16[off + 1] = ((diff ushr 8) and 0xFF).toByte()
            }
        }
        val dngDeflateP2 = buildLinearDng(
            width = w, height = h, bps = 16, spp = 3, compression = 8, predictor = 2,
            rawBytes = zlibCompress(encoded16)
        )
        val decP2 = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(dngDeflateP2)) as AppResult.Success).data
        assertEquals(DngCompression.DEFLATE, decP2.metadata.compression)
        val blkP2 = decP2.decodeRgbBlock(0, 0)
        assertEquals(raw16[0].toInt() and 0xFF, (blkP2.rgb[0].toInt() and 0xFF))
        assertEquals((1000 + 7 * 300 + 2 * 100 + 2 * 50).toFloat(), blkP2.rgb[(2 * w + 7) * 3 + 2], 0.5f)

        // Deflate + Predictor 3 (floating-point byte-plane shuffle, 32-bit float big-endian planes)
        val rowSamples = w * 3
        val rowBytes = rowSamples * 4
        val f32Expected = FloatArray(h * rowSamples) { i -> 0.5f + (i % 7) * 0.25f }
        val encodedFloat = ByteArray(h * rowBytes)
        for (y in 0 until h) {
            val row = ByteArray(rowBytes)
            // Shuffle into big-endian byte planes [MSB..., ..., LSB...]
            for (s in 0 until rowSamples) {
                val bits = java.lang.Float.floatToRawIntBits(f32Expected[y * rowSamples + s])
                row[0 * rowSamples + s] = ((bits ushr 24) and 0xFF).toByte()
                row[1 * rowSamples + s] = ((bits ushr 16) and 0xFF).toByte()
                row[2 * rowSamples + s] = ((bits ushr 8) and 0xFF).toByte()
                row[3 * rowSamples + s] = (bits and 0xFF).toByte()
            }
            // Horizontal byte delta with stride = 3 (spp)
            for (i in rowBytes - 1 downTo 3) {
                row[i] = ((row[i].toInt() and 0xFF) - (row[i - 3].toInt() and 0xFF)).toByte()
            }
            System.arraycopy(row, 0, encodedFloat, y * rowBytes, rowBytes)
        }
        val dngDeflateP3 = buildLinearDng(
            width = w, height = h, bps = 32, spp = 3, sampleFormat = 3,
            compression = 32946, predictor = 3, whiteLevel = 1, rawBytes = zlibCompress(encodedFloat)
        )
        val decP3 = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(dngDeflateP3)) as AppResult.Success).data
        val blkP3 = decP3.decodeRgbBlock(0, 0)
        assertEquals(f32Expected[0], blkP3.rgb[0], 0.001f)
        assertEquals(f32Expected[5], blkP3.rgb[5], 0.001f)
        assertEquals(f32Expected[rowSamples + 4], blkP3.rgb[rowSamples + 4], 0.001f)
    }

    @Test
    fun lossyDngJpegTileDecodeIsHonest8Bit() = runTest {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(200, 100, 50))
        val jpegOut = ByteArrayOutputStream()
        assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 95, jpegOut))
        bmp.recycle()

        val dngLossy = buildLinearDng(
            width = 16, height = 16, bps = 8, spp = 3, compression = 34892, rawBytes = jpegOut.toByteArray()
        )
        val dec = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(dngLossy)) as AppResult.Success).data
        assertTrue(dec.metadata.isLossyDng)
        assertEquals("8-bit lossy DNG", dec.metadata.compression.displayName)
        assertEquals("RAW linear (demosaiced, from camera)", RawDecodePath.RAW_LINEAR_CAMERA.hudBadge)
        val blk = dec.decodeRgbBlock(0, 0)
        assertTrue("Expected red > green > blue in decoded lossy DNG tile", blk.rgb[0] > blk.rgb[1] && blk.rgb[1] > blk.rgb[2])
    }

    @Test
    fun unsupportedCompressionsAndCorruptDeflateFailCleanly() = runTest {
        // JPEG XL (52546) on LinearRaw -> typed error
        val jxlDng = buildLinearDng(width = 8, height = 8, bps = 16, spp = 3, compression = 52546, rawBytes = ByteArray(16))
        val jxlRes = DngLinearRawDecoder.open(ByteArrayRandomAccessReader(jxlDng))
        assertTrue(jxlRes is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (jxlRes as AppResult.Error).reason)

        // Corrupt Deflate stream fails safely without crashing
        val badDeflate = buildLinearDng(
            width = 4, height = 4, bps = 16, spp = 3, compression = 8, predictor = 1,
            rawBytes = byteArrayOf(0x78, 0x01, 0xFF.toByte(), 0xEE.toByte(), 0x00)
        )
        val dec = (DngLinearRawDecoder.open(ByteArrayRandomAccessReader(badDeflate)) as AppResult.Success).data
        val regionRes = dec.decodeLinearRegionToRgba16F(0, 0, 4, 4)
        assertTrue("Expected error on corrupt Deflate stream", regionRes is AppResult.Error)
    }

    @Test
    fun profileToneCurveAsShotWhiteXyAndGainMapOpcodeWork() {
        val neutral = RawColorMath.asShotWhiteXyToNeutral(
            xy = floatArrayOf(0.3127f, 0.3290f),
            cm1 = floatArrayOf(0.7f, -0.2f, -0.05f, -0.3f, 1.2f, 0.1f, -0.02f, 0.15f, 0.7f),
            cm2 = null
        )
        assertEquals(3, neutral.size)
        assertEquals(1f, neutral[1], 0.001f)
        assertTrue(neutral[0] > 0.2f && neutral[2] > 0.2f)

        val curve = floatArrayOf(0f, 0f, 0.5f, 0.7f, 1.0f, 1.0f)
        assertEquals(0.7f, RawColorMath.evaluateProfileToneCurve(curve, 0.5f), 0.001f)
        assertEquals(1.5f, RawColorMath.evaluateProfileToneCurve(curve, 1.5f), 0.001f)

        // Build GainMap opcode payload (2x2 map, 1 plane) with values [1.0, 2.0, 1.0, 2.0]
        val gm = ByteBuffer.allocate(4 + 16 + 76 + 16).order(ByteOrder.BIG_ENDIAN)
        gm.putInt(1) // opcode count
        gm.putInt(DngOpcodeParser.OPCODE_GAIN_MAP)
        gm.putInt(0x01040000)
        gm.putInt(0)
        gm.putInt(76 + 16)
        gm.putInt(0); gm.putInt(0); gm.putInt(100); gm.putInt(100) // top, left, bottom, right
        gm.putInt(0); gm.putInt(3) // plane, planes
        gm.putInt(1); gm.putInt(1) // rowPitch, colPitch
        gm.putInt(2); gm.putInt(2) // mapPointsV, mapPointsH
        gm.putDouble(1.0); gm.putDouble(1.0) // spacingV, spacingH
        gm.putDouble(0.0); gm.putDouble(0.0) // originV, originH
        gm.putInt(1) // mapPlanes
        gm.putFloat(1.0f); gm.putFloat(2.0f)
        gm.putFloat(1.0f); gm.putFloat(2.0f)

        val profile = DngOpcodeParser.parseLists(listOf(51009 to gm.array()))
        assertNotNull(profile)
        assertEquals(1, profile!!.gainMaps.size)
        assertTrue(profile.gainMaps[0].isApplicable)
        assertEquals(1.0f, profile.gainMaps[0].evaluateGain(0, 0, 0), 0.01f)
        assertEquals(1.99f, profile.gainMaps[0].evaluateGain(99, 0, 0), 0.02f)
        assertEquals(1.0f, profile.gainMaps[0].evaluateGain(100, 0, 0), 0.001f)
        assertTrue(profile.opcodeSummaryParts().any { it.contains("applied", ignoreCase = true) })
    }

    // ---- helpers ----

    private fun buildLinearDng(
        width: Int,
        height: Int,
        bps: Int,
        spp: Int,
        sampleFormat: Int = 1,
        compression: Int = 1,
        predictor: Int = 1,
        blackLevel: IntArray = intArrayOf(0, 0, 0),
        whiteLevel: Int = if (sampleFormat == 3) 1 else (1 shl bps.coerceAtMost(16)) - 1,
        rawBytes: ByteArray
    ): ByteArray {
        val order = ByteOrder.LITTLE_ENDIAN
        val buf = ByteArrayOutputStream()
        fun u16(v: Int) { buf.write(v and 0xFF); buf.write((v ushr 8) and 0xFF) }
        fun u32(v: Int) { u16(v and 0xFFFF); u16((v ushr 16) and 0xFFFF) }

        val entries = mutableListOf<Triple<Int, Int, ByteArray>>()
        fun addShort(tag: Int, v: Int) {
            val b = ByteBuffer.allocate(4).order(order).putShort(v.toShort()).array()
            entries += Triple(tag, 3, b)
        }
        fun addInt(tag: Int, v: Int) {
            entries += Triple(tag, 4, ByteBuffer.allocate(4).order(order).putInt(v).array())
        }

        val dataOffset = 8 + 2 + 16 * 12 + 4 + 128
        val extra = ByteArrayOutputStream()
        var extraPos = dataOffset + rawBytes.size

        fun addShorts(tag: Int, arr: ShortArray): Pair<Int, ByteArray> {
            val b = ByteBuffer.allocate(arr.size * 2).order(order)
            arr.forEach { b.putShort(it) }
            val bytes = b.array()
            return if (bytes.size <= 4) {
                arr.size to bytes.copyOf(4)
            } else {
                val off = extraPos
                extra.write(bytes)
                extraPos += bytes.size
                arr.size to ByteBuffer.allocate(4).order(order).putInt(off).array()
            }
        }
        fun addInts(tag: Int, arr: IntArray): Pair<Int, ByteArray> {
            val b = ByteBuffer.allocate(arr.size * 4).order(order)
            arr.forEach { b.putInt(it) }
            val bytes = b.array()
            return if (bytes.size <= 4) {
                arr.size to bytes
            } else {
                val off = extraPos
                extra.write(bytes)
                extraPos += bytes.size
                arr.size to ByteBuffer.allocate(4).order(order).putInt(off).array()
            }
        }

        val counts = mutableMapOf<Int, Int>()
        addInt(DngIfdParser.TAG_IMAGE_WIDTH, width); counts[DngIfdParser.TAG_IMAGE_WIDTH] = 1
        addInt(DngIfdParser.TAG_IMAGE_LENGTH, height); counts[DngIfdParser.TAG_IMAGE_LENGTH] = 1
        val (bpsC, bpsB) = addShorts(DngIfdParser.TAG_BITS_PER_SAMPLE, ShortArray(spp) { bps.toShort() })
        entries += Triple(DngIfdParser.TAG_BITS_PER_SAMPLE, 3, bpsB); counts[DngIfdParser.TAG_BITS_PER_SAMPLE] = bpsC
        addShort(DngIfdParser.TAG_COMPRESSION, compression); counts[DngIfdParser.TAG_COMPRESSION] = 1
        addShort(DngIfdParser.TAG_PHOTOMETRIC_INTERPRETATION, DngMetadata.PHOTOMETRIC_LINEAR_RAW); counts[DngIfdParser.TAG_PHOTOMETRIC_INTERPRETATION] = 1
        addInt(DngIfdParser.TAG_STRIP_OFFSETS, dataOffset); counts[DngIfdParser.TAG_STRIP_OFFSETS] = 1
        addShort(DngIfdParser.TAG_SAMPLES_PER_PIXEL, spp); counts[DngIfdParser.TAG_SAMPLES_PER_PIXEL] = 1
        addInt(DngIfdParser.TAG_ROWS_PER_STRIP, height); counts[DngIfdParser.TAG_ROWS_PER_STRIP] = 1
        addInt(DngIfdParser.TAG_STRIP_BYTE_COUNTS, rawBytes.size); counts[DngIfdParser.TAG_STRIP_BYTE_COUNTS] = 1
        addShort(DngIfdParser.TAG_PREDICTOR, predictor); counts[DngIfdParser.TAG_PREDICTOR] = 1
        addShort(DngIfdParser.TAG_SAMPLE_FORMAT, sampleFormat); counts[DngIfdParser.TAG_SAMPLE_FORMAT] = 1
        entries += Triple(DngIfdParser.TAG_DNG_VERSION, 1, byteArrayOf(1, 4, 0, 0)); counts[DngIfdParser.TAG_DNG_VERSION] = 4
        val (blC, blB) = addInts(DngIfdParser.TAG_BLACK_LEVEL, blackLevel)
        entries += Triple(DngIfdParser.TAG_BLACK_LEVEL, 4, blB); counts[DngIfdParser.TAG_BLACK_LEVEL] = blC
        addInt(DngIfdParser.TAG_WHITE_LEVEL, whiteLevel); counts[DngIfdParser.TAG_WHITE_LEVEL] = 1
        entries.sortBy { it.first }

        buf.write('I'.code); buf.write('I'.code); u16(42); u32(8)
        u16(entries.size)
        for ((tag, type, bytes) in entries) {
            u16(tag); u16(type); u32(counts[tag] ?: 1); buf.write(bytes)
        }
        u32(0)
        while (buf.size() < dataOffset) buf.write(0)
        buf.write(rawBytes)
        buf.write(extra.toByteArray())
        return buf.toByteArray()
    }

    private fun buildLinearDngMultiBlock(
        width: Int,
        height: Int,
        bps: Int,
        spp: Int,
        isTiled: Boolean,
        blockW: Int,
        blockH: Int,
        planar: Boolean,
        blocks: List<ByteArray>
    ): ByteArray {
        val order = ByteOrder.LITTLE_ENDIAN
        val buf = ByteArrayOutputStream()
        fun u16(v: Int) { buf.write(v and 0xFF); buf.write((v ushr 8) and 0xFF) }
        fun u32(v: Int) { u16(v and 0xFFFF); u16((v ushr 16) and 0xFFFF) }

        val dataOffset = 8 + 2 + 18 * 12 + 4 + 256
        val offsets = IntArray(blocks.size)
        val byteCounts = IntArray(blocks.size)
        val payload = ByteArrayOutputStream()
        var pos = dataOffset
        blocks.forEachIndexed { idx, bytes ->
            offsets[idx] = pos
            byteCounts[idx] = bytes.size
            payload.write(bytes)
            pos += bytes.size
        }
        val extra = ByteArrayOutputStream()
        fun writeExtraInts(arr: IntArray): Int {
            val off = pos
            val b = ByteBuffer.allocate(arr.size * 4).order(order)
            arr.forEach { b.putInt(it) }
            extra.write(b.array())
            pos += arr.size * 4
            return off
        }
        fun writeExtraShorts(arr: ShortArray): Int {
            val off = pos
            val b = ByteBuffer.allocate(arr.size * 2).order(order)
            arr.forEach { b.putShort(it) }
            extra.write(b.array())
            pos += arr.size * 2
            return off
        }

        val offArrOff = writeExtraInts(offsets)
        val cntArrOff = writeExtraInts(byteCounts)
        val bpsOff = writeExtraShorts(ShortArray(spp) { bps.toShort() })

        val entries = mutableListOf<Pair<Int, Triple<Int, Int, ByteArray>>>()
        fun addI(tag: Int, v: Int) { entries += tag to Triple(4, 1, ByteBuffer.allocate(4).order(order).putInt(v).array()) }
        fun addS(tag: Int, v: Int) { entries += tag to Triple(3, 1, ByteBuffer.allocate(4).order(order).putShort(v.toShort()).array()) }

        addI(DngIfdParser.TAG_IMAGE_WIDTH, width)
        addI(DngIfdParser.TAG_IMAGE_LENGTH, height)
        entries += DngIfdParser.TAG_BITS_PER_SAMPLE to Triple(3, spp, ByteBuffer.allocate(4).order(order).putInt(bpsOff).array())
        addS(DngIfdParser.TAG_COMPRESSION, 1)
        addS(DngIfdParser.TAG_PHOTOMETRIC_INTERPRETATION, DngMetadata.PHOTOMETRIC_LINEAR_RAW)
        addS(DngIfdParser.TAG_SAMPLES_PER_PIXEL, spp)
        addS(DngIfdParser.TAG_PLANAR_CONFIGURATION, if (planar) 2 else 1)
        entries += DngIfdParser.TAG_DNG_VERSION to Triple(1, 4, byteArrayOf(1, 4, 0, 0))
        if (isTiled) {
            addI(DngIfdParser.TAG_TILE_WIDTH, blockW)
            addI(DngIfdParser.TAG_TILE_LENGTH, blockH)
            entries += DngIfdParser.TAG_TILE_OFFSETS to Triple(4, offsets.size, ByteBuffer.allocate(4).order(order).putInt(offArrOff).array())
            entries += DngIfdParser.TAG_TILE_BYTE_COUNTS to Triple(4, byteCounts.size, ByteBuffer.allocate(4).order(order).putInt(cntArrOff).array())
        } else {
            addI(DngIfdParser.TAG_ROWS_PER_STRIP, blockH)
            entries += DngIfdParser.TAG_STRIP_OFFSETS to Triple(4, offsets.size, ByteBuffer.allocate(4).order(order).putInt(offArrOff).array())
            entries += DngIfdParser.TAG_STRIP_BYTE_COUNTS to Triple(4, byteCounts.size, ByteBuffer.allocate(4).order(order).putInt(cntArrOff).array())
        }
        entries.sortBy { it.first }

        buf.write('I'.code); buf.write('I'.code); u16(42); u32(8)
        u16(entries.size)
        for ((tag, meta) in entries) {
            u16(tag); u16(meta.first); u32(meta.second); buf.write(meta.third)
        }
        u32(0)
        while (buf.size() < dataOffset) buf.write(0)
        buf.write(payload.toByteArray())
        buf.write(extra.toByteArray())
        return buf.toByteArray()
    }

    private fun packU16Rgb(w: Int, h: Int, spp: Int, gen: (Int, Int, Int) -> Int): ByteArray {
        val bb = ByteBuffer.allocate(w * h * spp * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until h) for (x in 0 until w) for (c in 0 until spp) bb.putShort(gen(x, y, c).toShort())
        return bb.array()
    }

    private fun packU16SinglePlane(w: Int, h: Int, gen: (Int, Int) -> Int): ByteArray {
        val bb = ByteBuffer.allocate(w * h * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until h) for (x in 0 until w) bb.putShort(gen(x, y).toShort())
        return bb.array()
    }

    private fun packBitsRgb(w: Int, h: Int, spp: Int, bps: Int, gen: (Int, Int, Int) -> Int): ByteArray {
        val out = ByteArrayOutputStream()
        val mask = (1 shl bps) - 1
        for (y in 0 until h) {
            var acc = 0L; var bits = 0
            for (x in 0 until w) for (c in 0 until spp) {
                acc = (acc shl bps) or (gen(x, y, c).toLong() and mask.toLong())
                bits += bps
                while (bits >= 8) {
                    bits -= 8
                    out.write(((acc ushr bits) and 0xFFL).toInt())
                    acc = acc and ((1L shl bits) - 1L)
                }
            }
            if (bits > 0) out.write(((acc shl (8 - bits)) and 0xFFL).toInt())
        }
        return out.toByteArray()
    }

    private fun zlibCompress(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            out.write(buf, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun encodeLosslessJpegMultiComponent(
        samples: ShortArray,
        width: Int,
        height: Int,
        nc: Int,
        precision: Int
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun marker(id: Int) { out.write(0xFF); out.write(id) }
        fun u16(v: Int) { out.write((v ushr 8) and 0xFF); out.write(v and 0xFF) }
        marker(0xD8)
        marker(0xC3)
        u16(8 + nc * 3); out.write(precision); u16(height); u16(width); out.write(nc)
        for (c in 0 until nc) { out.write(c + 1); out.write(0x11); out.write(0) }
        marker(0xC4)
        val counts = IntArray(16) { if (it < 15) 1 else 2 }
        u16(2 + 1 + 16 + 17); out.write(0x00)
        counts.forEach { out.write(it) }
        for (s in 0..16) out.write(s)
        val codeVals = IntArray(17); val codeLens = IntArray(17)
        var code = 0
        for (len in 1..16) {
            for (j in 0 until counts[len - 1]) {
                val sym = if (len < 16) len - 1 else 15 + j
                codeVals[sym] = code; codeLens[sym] = len; code++
            }
            code = code shl 1
        }
        marker(0xDA)
        u16(6 + nc * 2); out.write(nc)
        for (c in 0 until nc) { out.write(c + 1); out.write(0x00) }
        out.write(1); out.write(0); out.write(0)
        var bitAcc = 0L; var bitCount = 0
        fun writeBits(v: Int, l: Int) {
            if (l <= 0) return
            bitAcc = (bitAcc shl l) or (v.toLong() and ((1L shl l) - 1L))
            bitCount += l
            while (bitCount >= 8) {
                bitCount -= 8
                val b = ((bitAcc ushr bitCount) and 0xFFL).toInt()
                out.write(b)
                if (b == 0xFF) out.write(0x00)
                bitAcc = bitAcc and ((1L shl bitCount) - 1L)
            }
        }
        val initialPred = 1 shl (precision - 1)
        for (y in 0 until height) for (x in 0 until width) for (c in 0 until nc) {
            val actual = samples[(y * width + x) * nc + c].toInt() and 0xFFFF
            val pred = when {
                x == 0 && y == 0 -> initialPred
                x == 0 -> samples[((y - 1) * width) * nc + c].toInt() and 0xFFFF
                else -> samples[(y * width + x - 1) * nc + c].toInt() and 0xFFFF
            }
            val diff = actual - pred
            val absD = abs(diff)
            val ssss = if (absD == 0) 0 else (32 - Integer.numberOfLeadingZeros(absD))
            writeBits(codeVals[ssss], codeLens[ssss])
            if (ssss in 1..15) {
                writeBits(if (diff >= 0) diff else (diff + (1 shl ssss) - 1), ssss)
            }
        }
        if (bitCount > 0) writeBits((1 shl (8 - bitCount)) - 1, 8 - bitCount)
        marker(0xD9)
        return out.toByteArray()
    }
}
