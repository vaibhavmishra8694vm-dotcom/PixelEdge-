package com.example

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.imaging.BitDepth
import com.example.core.imaging.raw.ByteArrayRandomAccessReader
import com.example.core.imaging.raw.CfaPattern
import com.example.core.imaging.raw.DngIfdParser
import com.example.core.imaging.raw.DngMetadata
import com.example.core.imaging.raw.DngRawDecoder
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.LosslessJpegDecoder
import com.example.core.imaging.raw.RawColorMath
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DngRawPipelineTest {

    @Test
    fun parseSubIfdDngSelectsFullResRawOverThumbnail() {
        val bytes = RawTestDngBuilder.build(
            RawTestDngBuilder.Spec(
                width = 32,
                height = 24,
                bitsPerSample = 14,
                cfaPattern = CfaPattern.RGGB,
                blackLevel = intArrayOf(64, 65, 65, 64),
                whiteLevel = 16383,
                baselineExposureEv = 0.5f,
                activeArea = intArrayOf(2, 2, 22, 30),
                defaultCropOrigin = intArrayOf(2, 2),
                defaultCropSize = intArrayOf(24, 16),
                orientation = 6,
                wrapInSubIfdWithThumbnail = true
            )
        )
        val res = DngIfdParser.parse(ByteArrayRandomAccessReader(bytes))
        assertTrue("Expected Success, got $res", res is AppResult.Success)
        val meta = (res as AppResult.Success).data
        assertEquals(32, meta.width)
        assertEquals(24, meta.height)
        assertEquals(14, meta.bitsPerSample)
        assertEquals(CfaPattern.RGGB, meta.cfaPattern)
        assertEquals(64f, meta.blackLevelAt(2, 2), 0.01f)
        assertEquals(65f, meta.blackLevelAt(3, 2), 0.01f)
        assertEquals(16383f, meta.whiteLevelForChannel(0), 0.01f)
        assertEquals(0.5f, meta.baselineExposureEv, 0.01f)
        assertEquals(24, meta.effectiveWidth)
        assertEquals(16, meta.effectiveHeight)
        // Orientation 6 rotates 90 deg -> swaps effective crop axes
        assertEquals(16, meta.orientedCropWidth)
        assertEquals(24, meta.orientedCropHeight)
        assertTrue(meta.isCfaBayer)
    }

    @Test
    fun parseBigEndianDngWorksIdentically() {
        val bytes = RawTestDngBuilder.build(
            RawTestDngBuilder.Spec(
                width = 16,
                height = 12,
                bitsPerSample = 16,
                littleEndian = false,
                cfaPattern = CfaPattern.BGGR
            )
        )
        val res = DngIfdParser.parse(ByteArrayRandomAccessReader(bytes))
        assertTrue(res is AppResult.Success)
        val meta = (res as AppResult.Success).data
        assertFalse(meta.littleEndian)
        assertEquals(16, meta.width)
        assertEquals(12, meta.height)
        assertEquals(CfaPattern.BGGR, meta.cfaPattern)
    }

    @Test
    fun rejectsProprietaryNonDngAndUnsupportedCompressionsGracefully() {
        // CR3 header ('ftypcrx ')
        val cr3 = ByteArray(32)
        cr3[4] = 'f'.code.toByte(); cr3[5] = 't'.code.toByte(); cr3[6] = 'y'.code.toByte(); cr3[7] = 'p'.code.toByte()
        cr3[8] = 'c'.code.toByte(); cr3[9] = 'r'.code.toByte(); cr3[10] = 'x'.code.toByte(); cr3[11] = ' '.code.toByte()
        val cr3Res = DngIfdParser.parse(ByteArrayRandomAccessReader(cr3))
        assertTrue(cr3Res is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (cr3Res as AppResult.Error).reason)

        // RAF header ("FUJIFILM...")
        val raf = "FUJIFILMCCD-RAW 0201".toByteArray(Charsets.US_ASCII)
        val rafRes = DngIfdParser.parse(ByteArrayRandomAccessReader(raf))
        assertTrue(rafRes is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (rafRes as AppResult.Error).reason)

        // Missing DNGVersion (like NEF/ARW)
        val noDng = RawTestDngBuilder.build(RawTestDngBuilder.Spec(includeDngVersion = false))
        val noDngRes = DngIfdParser.parse(ByteArrayRandomAccessReader(noDng))
        assertTrue(noDngRes is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (noDngRes as AppResult.Error).reason)

        // Lossy DNG (compression = 34892)
        val lossy = RawTestDngBuilder.build(RawTestDngBuilder.Spec(compression = 34892))
        val lossyRes = DngIfdParser.parse(ByteArrayRandomAccessReader(lossy))
        assertTrue(lossyRes is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (lossyRes as AppResult.Error).reason)

        // JPEG XL DNG (compression = 52546)
        val jxl = RawTestDngBuilder.build(RawTestDngBuilder.Spec(compression = 52546))
        val jxlRes = DngIfdParser.parse(ByteArrayRandomAccessReader(jxl))
        assertTrue(jxlRes is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (jxlRes as AppResult.Error).reason)
    }

    @Test
    fun acceptsLinearRawAndRejectsMultiSampleCfaDng() {
        // Synthetic 3-sample LinearRaw (PhotometricInterpretation = 34892) DNG (e.g., ProRAW-style)
        val linearRaw3Ch = RawTestDngBuilder.build(
            RawTestDngBuilder.Spec(
                width = 8,
                height = 8,
                bitsPerSample = 16,
                photometricInterpretation = DngMetadata.PHOTOMETRIC_LINEAR_RAW,
                samplesPerPixel = 3,
                wrapInSubIfdWithThumbnail = true
            )
        )
        val parseRes = DngIfdParser.parse(ByteArrayRandomAccessReader(linearRaw3Ch))
        assertTrue("Expected LinearRaw parse success, got $parseRes", parseRes is AppResult.Success)
        val meta = (parseRes as AppResult.Success).data
        assertTrue(meta.isLinearDng)
        assertEquals(3, meta.samplesPerPixel)

        // Bayer-only DngRawDecoder.open still refuses LinearRaw so callers route to DngLinearRawDecoder
        val openBayerRes = DngRawDecoder.open(ByteArrayRandomAccessReader(linearRaw3Ch))
        assertTrue("Expected Bayer decoder to refuse LinearRaw, got $openBayerRes", openBayerRes is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (openBayerRes as AppResult.Error).reason)

        // Synthetic CFA photometric with SamplesPerPixel = 3 must still never be decoded as Bayer
        val badCfa3Ch = RawTestDngBuilder.build(
            RawTestDngBuilder.Spec(
                width = 8,
                height = 8,
                bitsPerSample = 16,
                photometricInterpretation = DngMetadata.PHOTOMETRIC_CFA,
                samplesPerPixel = 3,
                wrapInSubIfdWithThumbnail = false
            )
        )
        val badCfaRes = DngRawDecoder.open(ByteArrayRandomAccessReader(badCfa3Ch))
        assertTrue("Expected multi-sample CFA rejection, got $badCfaRes", badCfaRes is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (badCfaRes as AppResult.Error).reason)
    }

    @Test
    fun truncatedAndCorruptInputsFailCleanly() {
        val tiny = byteArrayOf(1, 2, 3)
        assertTrue(DngIfdParser.parse(ByteArrayRandomAccessReader(tiny)) is AppResult.Error)

        val valid = RawTestDngBuilder.build(RawTestDngBuilder.Spec(width = 16, height = 16))
        val truncated = valid.copyOf(valid.size / 3)
        val res = DngIfdParser.parse(ByteArrayRandomAccessReader(truncated))
        assertTrue(res is AppResult.Error || res is AppResult.Success)
    }

    @Test
    fun decodePacked12And14BitAnd16BitUncompressedExact() = runTest {
        for (bps in listOf(12, 14, 16)) {
            val maxVal = (1 shl bps) - 1
            val w = 16
            val h = 12
            val expected: (Int, Int) -> Int = { x, y ->
                ((x * 137 + y * 251) * 7) and maxVal
            }
            val bytes = RawTestDngBuilder.build(
                RawTestDngBuilder.Spec(
                    width = w,
                    height = h,
                    bitsPerSample = bps,
                    whiteLevel = maxVal,
                    pixelGenerator = expected
                )
            )
            val opened = DngRawDecoder.open(ByteArrayRandomAccessReader(bytes))
            assertTrue("bps=$bps open failed: $opened", opened is AppResult.Success)
            val regionRes = (opened as AppResult.Success).data.decodeBayerRegion(0, 0, w, h)
            assertTrue("bps=$bps decode failed: $regionRes", regionRes is AppResult.Success)
            val region = (regionRes as AppResult.Success).data
            for (y in 0 until h) {
                for (x in 0 until w) {
                    assertEquals("mismatch bps=$bps at ($x,$y)", expected(x, y), region.sampleAt(x, y))
                }
            }
        }
    }

    @Test
    fun losslessJpegSof3RoundTripDecodesBitExact() = runTest {
        val w = 16
        val h = 16
        val expected = ShortArray(w * h) { i ->
            val x = i % w
            val y = i / w
            // Include high values & steep transitions to exercise byte stuffing & wide diffs
            when {
                x == 0 && y == 0 -> 8192.toShort()
                (x + y) % 5 == 0 -> 16380.toShort()
                (x * y) % 7 == 0 -> 255.toShort()
                else -> (1000 + x * 400 + y * 250).coerceIn(0, 16383).toShort()
            }
        }
        val ljBytes = RawTestDngBuilder.encodeLosslessJpegPredictor1(expected, w, h, precision = 14)

        // Direct decoder check
        val decodedDirect = LosslessJpegDecoder.decodeToU16(ljBytes, expectedWidth = w, expectedHeight = h)
        for (i in expected.indices) {
            assertEquals("LJ92 direct mismatch at $i", expected[i].toInt() and 0xFFFF, decodedDirect[i].toInt() and 0xFFFF)
        }

        // Full DNG container round-trip with compression = 7
        val dngBytes = RawTestDngBuilder.build(
            RawTestDngBuilder.Spec(
                width = w,
                height = h,
                bitsPerSample = 14,
                compression = 7,
                customRawBlockBytes = ljBytes
            )
        )
        val opened = DngRawDecoder.open(ByteArrayRandomAccessReader(dngBytes))
        assertTrue("DNG LJ92 open failed: $opened", opened is AppResult.Success)
        val regionRes = (opened as AppResult.Success).data.decodeBayerRegion(0, 0, w, h)
        assertTrue("DNG LJ92 decode failed: $regionRes", regionRes is AppResult.Success)
        val region = (regionRes as AppResult.Success).data
        for (y in 0 until h) {
            for (x in 0 until w) {
                assertEquals(expected[y * w + x].toInt() and 0xFFFF, region.sampleAt(x, y))
            }
        }
    }

    @Test
    fun linearizationPreservesHighlightsAboveOneAndBlackLevelFloor() = runTest {
        val bytes = RawTestDngBuilder.build(
            RawTestDngBuilder.Spec(
                width = 8,
                height = 8,
                bitsPerSample = 14,
                blackLevel = intArrayOf(100, 100, 100, 100),
                whiteLevel = 4100, // deliberately below max sample to verify > 1.0 headroom!
                asShotNeutral = floatArrayOf(1f, 1f, 1f),
                colorMatrix1 = floatArrayOf(
                    1f, 0f, 0f,
                    0f, 1f, 0f,
                    0f, 0f, 1f
                ),
                baselineExposureEv = 1.0f, // +1 EV -> doubles linear values
                pixelGenerator = { x, _ -> if (x < 4) 50 else 4100 }
            )
        )
        val decoder = (DngRawDecoder.open(ByteArrayRandomAccessReader(bytes)) as AppResult.Success).data
        val region = (decoder.decodeBayerRegion(0, 0, 8, 8) as AppResult.Success).data
        val params = RawColorMath.buildDevelopParams(decoder.metadata)
        val fp16 = RawColorMath.demosaicToLinearRgba16F(region, params, useMalvarHeCutler = false)
        val buf = fp16.halfFloatRgba
        // Pixel (1, 1) is below black level -> 0.0
        val darkR = HalfFloatCodec.halfToFloat(buf.get((1 * 8 + 1) * 4))
        assertEquals(0f, darkR, 0.01f)
        // Pixel (6, 3) is at white level with +1 EV -> ~2.0 (NOT clipped to 1.0!)
        val brightR = HalfFloatCodec.halfToFloat(buf.get((3 * 8 + 6) * 4))
        assertTrue("Expected highlight > 1.5 in FP16 buffer, got $brightR", brightR > 1.5f)
    }

    @Test
    fun whiteBalanceAndColorMatricesAndDemosaicAllCfaPatterns() = runTest {
        for (cfa in CfaPattern.entries) {
            val bytes = RawTestDngBuilder.build(
                RawTestDngBuilder.Spec(
                    width = 12,
                    height = 12,
                    bitsPerSample = 14,
                    cfaPattern = cfa,
                    blackLevel = intArrayOf(64, 64, 64, 64),
                    whiteLevel = 16064,
                    asShotNeutral = floatArrayOf(0.5f, 1.0f, 0.8f),
                    // Flat neutral scene: raw = 64 + 8000 * neutral
                    pixelGenerator = { x, y ->
                        val ch = cfa.colorAt(x, y)
                        val n = when (ch) {
                            0 -> 0.5f
                            1 -> 1.0f
                            else -> 0.8f
                        }
                        64 + (8000f * n).toInt()
                    }
                )
            )
            val decoder = (DngRawDecoder.open(ByteArrayRandomAccessReader(bytes)) as AppResult.Success).data
            val wb = decoder.metadata.whiteBalanceMultipliers()
            assertEquals(2.0f, wb[0], 0.001f)
            assertEquals(1.0f, wb[1], 0.001f)
            assertEquals(1.25f, wb[2], 0.001f)

            val region = (decoder.decodeBayerRegion(0, 0, 12, 12) as AppResult.Success).data
            val params = RawColorMath.buildDevelopParams(decoder.metadata)
            val fp16 = RawColorMath.demosaicToLinearRgba16F(region, params, useMalvarHeCutler = true)
            // Center pixel (6, 6) should be neutral gray (R ≈ G ≈ B)
            val idx = (6 * 12 + 6) * 4
            val r = HalfFloatCodec.halfToFloat(fp16.halfFloatRgba.get(idx))
            val g = HalfFloatCodec.halfToFloat(fp16.halfFloatRgba.get(idx + 1))
            val b = HalfFloatCodec.halfToFloat(fp16.halfFloatRgba.get(idx + 2))
            assertTrue("Non-neutral for $cfa: ($r, $g, $b)", abs(r - g) < 0.05f && abs(g - b) < 0.05f)
            assertTrue("Expected mid-gray ~0.5 for $cfa, got $g", g in 0.35f..0.65f)
        }
    }

    @Test
    fun miredInterpolationAndForwardMatrixNormalizeNeutral() {
        val w1 = RawColorMath.miredInterpolationWeight(2856f, 2856f, 6504f)
        val w2 = RawColorMath.miredInterpolationWeight(6504f, 2856f, 6504f)
        val wMid = RawColorMath.miredInterpolationWeight(4000f, 2856f, 6504f)
        assertEquals(0f, w1, 0.001f)
        assertEquals(1f, w2, 0.001f)
        assertTrue("Expected midpoint weight in (0,1), got $wMid", wMid in 0.1f..0.9f)

        val bytes = RawTestDngBuilder.build(
            RawTestDngBuilder.Spec(
                forwardMatrix1 = floatArrayOf(
                    0.43f, 0.38f, 0.15f,
                    0.22f, 0.72f, 0.06f,
                    0.02f, 0.10f, 0.71f
                ),
                forwardMatrix2 = floatArrayOf(
                    0.45f, 0.37f, 0.14f,
                    0.24f, 0.70f, 0.06f,
                    0.02f, 0.11f, 0.70f
                )
            )
        )
        val meta = (DngIfdParser.parse(ByteArrayRandomAccessReader(bytes)) as AppResult.Success).data
        val m = RawColorMath.buildCameraToWorkingMatrixColMajor(meta)
        // Column-major matrix applied to (1,1,1) should be approximately neutral (all close to 1.0)
        val outR = m[0] + m[3] + m[6]
        val outG = m[1] + m[4] + m[7]
        val outB = m[2] + m[5] + m[8]
        assertTrue("ForwardMatrix neutral check failed: ($outR,$outG,$outB)", abs(outR - outG) < 0.05f && abs(outG - outB) < 0.05f)
    }

    @Test
    fun bitDepthMappingIsHonest() {
        assertEquals(BitDepth.BIT_8, BitDepth.fromRawBits(8))
        assertEquals(BitDepth.BIT_10, BitDepth.fromRawBits(10))
        assertEquals(BitDepth.BIT_12, BitDepth.fromRawBits(12))
        assertEquals(BitDepth.BIT_14, BitDepth.fromRawBits(14))
        assertEquals(BitDepth.BIT_16_FLOAT, BitDepth.fromRawBits(16))
    }

    @Test
    fun halfFloatCodecRoundTripsKeyValues() {
        val values = floatArrayOf(0f, 0.001f, 0.18f, 0.5f, 1.0f, 2.5f, 16.0f, 100.0f)
        for (v in values) {
            val h = HalfFloatCodec.floatToHalf(v)
            val back = HalfFloatCodec.halfToFloat(h)
            assertEquals("FP16 roundtrip for $v", v, back, v * 0.002f + 1e-4f)
        }
    }
}
