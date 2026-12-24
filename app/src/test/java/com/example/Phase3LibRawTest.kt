package com.example

import androidx.exifinterface.media.ExifInterface
import com.example.core.common.AppResult
import com.example.core.gpu.MemoryPressureTier
import com.example.core.imaging.raw.CfaPattern
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.LibRawBridge
import com.example.core.imaging.raw.LibRawDecodedOutput
import com.example.core.imaging.raw.LibRawDecoder
import com.example.core.imaging.raw.LibRawErrorCode
import com.example.core.imaging.raw.LibRawMemoryGuard
import com.example.core.imaging.raw.LibRawMetadataMapper
import com.example.core.imaging.raw.RawBayerRegion
import com.example.core.imaging.raw.RawNativeBayerResult
import com.example.core.imaging.raw.RawNativeLinearRgbResult
import com.example.core.imaging.raw.RawNativeProbeData
import com.example.core.imaging.raw.RawNativeProgressCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

class Phase3LibRawTest {

    private fun sampleProbe(
        errorCode: Int = LibRawErrorCode.SUCCESS,
        rawWidth: Int = 4000,
        rawHeight: Int = 3000,
        width: Int = 4000,
        height: Int = 3000,
        isBayer: Boolean = true,
        isXTrans: Boolean = false,
        cfa4: IntArray = intArrayOf(0, 1, 1, 2),
        black4: FloatArray = floatArrayOf(512f, 512f, 512f, 512f),
        camMul4: FloatArray = floatArrayOf(2.0f, 1.0f, 1.5f, 1.0f),
        camXyz9: FloatArray = floatArrayOf(
            0.7f, -0.2f, -0.1f,
            -0.3f, 1.1f, 0.2f,
            0.0f, 0.1f, 0.8f
        ),
        rgbCam9: FloatArray = FloatArray(9),
        maxLevel: Int = 16383,
        flip: Int = 0,
        colors: Int = 3,
        isFoveon: Boolean = false,
        iso: Float = 200f,
        shutter: Float = 0.004f,
        aperture: Float = 2.8f,
        focalLength: Float = 35f,
        make: String = "Sony",
        model: String = "ILCE-7M4",
        lens: String = "FE 35mm F1.4 GM"
    ) = RawNativeProbeData(
        errorCode = errorCode,
        rawWidth = rawWidth,
        rawHeight = rawHeight,
        width = width,
        height = height,
        topMargin = 0,
        leftMargin = 0,
        isBayerInt = if (isBayer) 1 else 0,
        isXTransInt = if (isXTrans) 1 else 0,
        cfa4 = cfa4,
        black4 = black4,
        camMul4 = camMul4,
        camXyz9 = camXyz9,
        rgbCam9 = rgbCam9,
        maxLevel = maxLevel,
        flip = flip,
        colors = colors,
        isFoveonInt = if (isFoveon) 1 else 0,
        iso = iso,
        shutter = shutter,
        aperture = aperture,
        focalLength = focalLength,
        make = make,
        model = model,
        lens = lens
    )

    private class FakeLibRawBridge(
        override val isAvailable: Boolean = true,
        override val unavailableReason: String? = null,
        private val probeHandler: (String) -> RawNativeProbeData,
        private val bayerHandler: (String, RawNativeProgressCallback?) -> RawNativeBayerResult = { _, _ ->
            RawNativeBayerResult(LibRawErrorCode.FILE_UNSUPPORTED, 0, 0, null, null)
        },
        private val linearHandler: (String, RawNativeProgressCallback?) -> RawNativeLinearRgbResult = { _, _ ->
            RawNativeLinearRgbResult(LibRawErrorCode.FILE_UNSUPPORTED, 0, 0, null, null)
        }
    ) : LibRawBridge {
        override fun version(): String? = if (isAvailable) "0.22.3" else null
        override fun probeFile(filePath: String): RawNativeProbeData = probeHandler(filePath)
        override fun decodeBayer(filePath: String, callback: RawNativeProgressCallback?): RawNativeBayerResult =
            bayerHandler(filePath, callback)
        override fun decodeLinearRgb16(filePath: String, callback: RawNativeProgressCallback?): RawNativeLinearRgbResult =
            linearHandler(filePath, callback)
    }

    @Test
    fun flipToExifOrientationMapsAllValuesAndDefaultsSafely() {
        assertEquals(ExifInterface.ORIENTATION_NORMAL, LibRawMetadataMapper.libRawFlipToExifOrientation(0))
        assertEquals(ExifInterface.ORIENTATION_FLIP_HORIZONTAL, LibRawMetadataMapper.libRawFlipToExifOrientation(1))
        assertEquals(ExifInterface.ORIENTATION_FLIP_VERTICAL, LibRawMetadataMapper.libRawFlipToExifOrientation(2))
        assertEquals(ExifInterface.ORIENTATION_ROTATE_180, LibRawMetadataMapper.libRawFlipToExifOrientation(3))
        assertEquals(ExifInterface.ORIENTATION_TRANSPOSE, LibRawMetadataMapper.libRawFlipToExifOrientation(4))
        assertEquals(ExifInterface.ORIENTATION_ROTATE_270, LibRawMetadataMapper.libRawFlipToExifOrientation(5))
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, LibRawMetadataMapper.libRawFlipToExifOrientation(6))
        assertEquals(ExifInterface.ORIENTATION_TRANSVERSE, LibRawMetadataMapper.libRawFlipToExifOrientation(7))
        assertEquals(ExifInterface.ORIENTATION_NORMAL, LibRawMetadataMapper.libRawFlipToExifOrientation(99))
    }

    @Test
    fun cfaPatternMapsAllFourBayerPhasesAndNormalizesG2() {
        assertEquals(CfaPattern.RGGB, LibRawMetadataMapper.cfaPatternFromLibRaw(intArrayOf(0, 1, 3, 2)))
        assertEquals(CfaPattern.GRBG, LibRawMetadataMapper.cfaPatternFromLibRaw(intArrayOf(1, 0, 2, 3)))
        assertEquals(CfaPattern.GBRG, LibRawMetadataMapper.cfaPatternFromLibRaw(intArrayOf(3, 2, 0, 1)))
        assertEquals(CfaPattern.BGGR, LibRawMetadataMapper.cfaPatternFromLibRaw(intArrayOf(2, 1, 3, 0)))
    }

    @Test
    fun asShotNeutralInvertsCamMulAndHandlesInvalidValues() {
        val neutral = LibRawMetadataMapper.asShotNeutralFromCamMul(floatArrayOf(2.0f, 1.0f, 1.25f, 1.0f), colors = 3)
        assertArrayEquals(floatArrayOf(0.5f, 1.0f, 0.8f), neutral, 1e-5f)

        val neutral4 = LibRawMetadataMapper.asShotNeutralFromCamMul(floatArrayOf(2.0f, 0.9f, 1.5f, 1.1f), colors = 4)
        assertArrayEquals(floatArrayOf(0.5f, 1.0f, 1.0f / 1.5f), neutral4, 1e-5f)

        val fallback = LibRawMetadataMapper.asShotNeutralFromCamMul(floatArrayOf(0f, 1f, 1f))
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), fallback, 1e-5f)
    }

    @Test
    fun extractColorMatrixUsesCamXyzOrFallsBackToInvertedRgbCam() {
        val direct = LibRawMetadataMapper.extractColorMatrixD65(sampleProbe())
        assertNotNull(direct)
        assertEquals(0.7f, direct!![0], 1e-5f)

        val identityRgbCam = floatArrayOf(
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f
        )
        val inverted = LibRawMetadataMapper.extractColorMatrixD65(
            sampleProbe(camXyz9 = FloatArray(9), rgbCam9 = identityRgbCam)
        )
        assertNotNull(inverted)
        // Row 0 of inverse(sRGB->XYZ) is ~[3.24045, -1.53714, -0.49853]
        assertEquals(3.24045f, inverted!![0], 1e-3f)
        assertEquals(-1.53714f, inverted[1], 1e-3f)
    }

    @Test
    fun realBitDepthFromMaxLevelMatchesSensorPrecision() {
        assertEquals(0, LibRawMetadataMapper.realBitDepthFromMaxLevel(0))
        assertEquals(8, LibRawMetadataMapper.realBitDepthFromMaxLevel(255))
        assertEquals(12, LibRawMetadataMapper.realBitDepthFromMaxLevel(4095))
        assertEquals(14, LibRawMetadataMapper.realBitDepthFromMaxLevel(16383))
        assertEquals(16, LibRawMetadataMapper.realBitDepthFromMaxLevel(65535))
    }

    @Test
    fun memoryGuardAppliesTwoXMultiplierForXTransAndLowMemoryCap() {
        val bayerPeak = LibRawMemoryGuard.estimatePeakBytes(
            rawWidth = 6000, rawHeight = 4000, outputWidth = 6000, outputHeight = 4000,
            isBayer = true, isXTrans = false
        )
        val nonBayerPeak = LibRawMemoryGuard.estimatePeakBytes(
            rawWidth = 6000, rawHeight = 4000, outputWidth = 6000, outputHeight = 4000,
            isBayer = false, isXTrans = false
        )
        val xTransPeak = LibRawMemoryGuard.estimatePeakBytes(
            rawWidth = 6000, rawHeight = 4000, outputWidth = 6000, outputHeight = 4000,
            isBayer = false, isXTrans = true
        )
        assertTrue(nonBayerPeak > bayerPeak)
        assertTrue(xTransPeak > nonBayerPeak)

        val largeXTrans = sampleProbe(rawWidth = 6240, rawHeight = 4160, width = 6240, height = 4160, isBayer = false, isXTrans = true)
        val decisionLow = LibRawMemoryGuard.evaluate(largeXTrans, availableHeapBytes = 512L * 1024 * 1024, memoryTier = MemoryPressureTier.LOW_MEMORY)
        assertFalse(decisionLow.allowed)
        assertTrue(decisionLow.reason!!.contains("2x"))

        val invalidDecision = LibRawMemoryGuard.evaluate(sampleProbe(rawWidth = 0, rawHeight = 0))
        assertFalse(invalidDecision.allowed)
    }

    @Test
    fun errorCodeMessagesAreHonestAndDetectCancel() {
        assertTrue(LibRawErrorCode.isCancelled(LibRawErrorCode.CANCELLED_BY_CALLBACK))
        assertFalse(LibRawErrorCode.isCancelled(LibRawErrorCode.DATA_ERROR))
        assertTrue(LibRawErrorCode.toFallbackMessage(LibRawErrorCode.DATA_ERROR).contains("fallback"))
        assertTrue(LibRawErrorCode.toFallbackMessage(LibRawErrorCode.FILE_UNSUPPORTED).contains("fallback"))
        assertTrue(LibRawErrorCode.toFallbackMessage(LibRawErrorCode.UNSUFFICIENT_MEMORY).contains("memory"))
    }

    @Test
    fun withTempRawFileAlwaysDeletesOnSuccessErrorAndCancel() = runTest {
        val cacheDir = Files.createTempDirectory("pixeledge_lr_test").toFile()
        try {
            val decoder = LibRawDecoder(cacheRootDir = cacheDir)
            var capturedFile: File? = null

            val ok = decoder.withTempRawFile("ARW", { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) }) { file ->
                capturedFile = file
                assertTrue(file.exists())
                assertEquals(4L, file.length())
                AppResult.Success("ok")
            }
            assertTrue(ok is AppResult.Success)
            assertFalse(capturedFile!!.exists())

            val err = decoder.withTempRawFile("CR3", { ByteArrayInputStream(byteArrayOf(9, 8)) }) { file ->
                capturedFile = file
                assertTrue(file.exists())
                AppResult.Error("boom")
            }
            assertTrue(err is AppResult.Error)
            assertFalse(capturedFile!!.exists())

            var cancelled = false
            try {
                decoder.withTempRawFile<Unit>("RAF", { ByteArrayInputStream(byteArrayOf(7, 6)) }) { file ->
                    capturedFile = file
                    throw CancellationException("user cancelled")
                }
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            assertFalse(capturedFile!!.exists())

            // Orphan cleanup test
            val tmpDir = File(cacheDir, LibRawDecoder.TEMP_DIR_NAME).apply { mkdirs() }
            val orphan = File(tmpDir, "${LibRawDecoder.TEMP_FILE_PREFIX}stale.nef").apply { writeBytes(byteArrayOf(1)) }
            val unrelated = File(tmpDir, "keep_me.txt").apply { writeBytes(byteArrayOf(1)) }
            assertEquals(1, LibRawDecoder.cleanupOrphanedTempFiles(cacheDir))
            assertFalse(orphan.exists())
            assertTrue(unrelated.exists())
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun subsampleBayerForPreviewPreservesEvenDimensionsAndQuadParity() {
        val w = 16
        val h = 12
        val samples = ShortArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            (((y and 1) shl 1) or (x and 1)).toShort()
        }
        val region = RawBayerRegion(w, h, 0, 0, samples)
        val sub = LibRawDecoder.subsampleBayerForPreview(region, maxDim = 8)
        assertTrue(sub.width % 2 == 0 && sub.height % 2 == 0)
        assertTrue(sub.width <= 8 && sub.height <= 8)
        // Every pixel must retain its exact 2x2 Bayer phase index
        for (y in 0 until sub.height) {
            for (x in 0 until sub.width) {
                val expectedPhase = ((y and 1) shl 1) or (x and 1)
                assertEquals(expectedPhase, sub.samples[y * sub.width + x].toInt())
            }
        }
    }

    @Test
    fun linearRgb16ToRgba16FRotatesAndConvertsRangeAccurately() {
        val w = 2
        val h = 1
        // Pixel (0,0) = full red, pixel (1,0) = full green
        val rgb16 = shortArrayOf(
            65535.toShort(), 0, 0,
            0, 65535.toShort(), 0
        )
        val rotated = LibRawDecoder.linearRgb16ToRgba16F(
            width = w,
            height = h,
            rgb16 = rgb16,
            orientation = ExifInterface.ORIENTATION_ROTATE_90
        )
        assertEquals(1, rotated.width)
        assertEquals(2, rotated.height)
        val buf = rotated.halfFloatRgba
        // (0,0) in source maps to (0,0); (1,0) maps to (0,1)
        assertEquals(1f, HalfFloatCodec.halfToFloat(buf.get(0)), 1e-2f)
        assertEquals(0f, HalfFloatCodec.halfToFloat(buf.get(1)), 1e-2f)
        assertEquals(0f, HalfFloatCodec.halfToFloat(buf.get(4)), 1e-2f)
        assertEquals(1f, HalfFloatCodec.halfToFloat(buf.get(5)), 1e-2f)
    }

    @Test
    fun decoderRoutesBayerAndXTransAndHandlesFallbacksAndCancel() = runTest {
        val bayerBridge = FakeLibRawBridge(
            probeHandler = { sampleProbe(rawWidth = 4, rawHeight = 4, width = 4, height = 4, isBayer = true, isXTrans = false) },
            bayerHandler = { _, cb ->
                cb?.onProgress(50, "Unpacking")
                RawNativeBayerResult(LibRawErrorCode.SUCCESS, 4, 4, ShortArray(16) { 2048 }, sampleProbe(rawWidth = 4, rawHeight = 4, width = 4, height = 4))
            }
        )
        val bayerRes = LibRawDecoder(bridge = bayerBridge).decodeFromFile("/fake/photo.arw")
        assertTrue(bayerRes is AppResult.Success && bayerRes.data is LibRawDecodedOutput.Bayer)
        val bayerOut = (bayerRes as AppResult.Success).data as LibRawDecodedOutput.Bayer
        assertEquals(14, bayerOut.cameraInfo.realBitDepth)
        assertEquals("Sony", bayerOut.cameraInfo.make)

        val xTransBridge = FakeLibRawBridge(
            probeHandler = { sampleProbe(rawWidth = 6, rawHeight = 6, width = 6, height = 6, isBayer = false, isXTrans = true, make = "Fujifilm", model = "X-T5") },
            linearHandler = { _, _ ->
                RawNativeLinearRgbResult(
                    LibRawErrorCode.SUCCESS, 6, 6, ShortArray(6 * 6 * 3) { 10000 },
                    sampleProbe(rawWidth = 6, rawHeight = 6, width = 6, height = 6, isBayer = false, isXTrans = true, make = "Fujifilm", model = "X-T5")
                )
            }
        )
        val xTransRes = LibRawDecoder(bridge = xTransBridge).decodeFromFile("/fake/photo.raf")
        assertTrue(xTransRes is AppResult.Success && xTransRes.data is LibRawDecodedOutput.LinearRgb16)
        assertTrue(((xTransRes as AppResult.Success).data as LibRawDecodedOutput.LinearRgb16).cameraInfo.isXTrans)

        val missingBridge = FakeLibRawBridge(
            isAvailable = false,
            unavailableReason = "not bundled",
            probeHandler = { sampleProbe(errorCode = LibRawErrorCode.NOT_IMPLEMENTED) }
        )
        val missingRes = LibRawDecoder(bridge = missingBridge).decodeFromFile("/fake/photo.cr3")
        assertTrue(missingRes is AppResult.Error)

        val corruptBridge = FakeLibRawBridge(
            probeHandler = { sampleProbe(errorCode = LibRawErrorCode.DATA_ERROR) }
        )
        val corruptRes = LibRawDecoder(bridge = corruptBridge).decodeFromFile("/fake/corrupt.nef")
        assertTrue(corruptRes is AppResult.Error)
        assertTrue((corruptRes as AppResult.Error).message.contains("corrupted"))

        val cancelBridge = FakeLibRawBridge(
            probeHandler = { sampleProbe(rawWidth = 4, rawHeight = 4, width = 4, height = 4) },
            bayerHandler = { _, _ -> RawNativeBayerResult(LibRawErrorCode.CANCELLED_BY_CALLBACK, 0, 0, null, null) }
        )
        var threwCancel = false
        try {
            LibRawDecoder(bridge = cancelBridge).decodeFromFile("/fake/photo.cr2")
        } catch (_: CancellationException) {
            threwCancel = true
        }
        assertTrue(threwCancel)

        val probeInfo = LibRawDecoder(bridge = bayerBridge).probeMetadataFromFile("/fake/photo.arw")
        assertTrue(probeInfo is AppResult.Success)
        val cam = (probeInfo as AppResult.Success).data
        assertEquals("Sony", cam.make)
        assertEquals("ILCE-7M4", cam.model)
        assertEquals("FE 35mm F1.4 GM", cam.lens)
        assertEquals(200, cam.iso)
        assertEquals(14, cam.realBitDepth)
    }
}
