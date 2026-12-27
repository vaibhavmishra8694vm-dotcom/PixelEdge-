package com.example

import androidx.exifinterface.media.ExifInterface
import com.example.core.imaging.ColorSpaceManager
import com.example.core.imaging.CropAspectRatio
import com.example.core.imaging.CropDragHandle
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.FullResImageDecoder
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.InputColorProfile
import com.example.core.imaging.NormRect
import com.example.core.imaging.NormalizedCropRect
import com.example.core.imaging.PyramidProxyGenerator
import com.example.core.imaging.raw.CfaPattern
import com.example.core.imaging.raw.DngCompression
import com.example.core.imaging.raw.DngMetadata
import com.example.core.imaging.raw.DngRect
import com.example.core.imaging.raw.DngStorageLayout
import com.example.core.imaging.raw.RawColorMath
import com.example.core.imaging.raw.RawDecodePath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class Step4aColorOrientationCropTest {

    // --- BUG-013: RAW decoded to linear sRGB and converted to Display P3 only once ---

    @Test
    fun bug013_rawWorkingTargetIsLinearSrgbAndBuildTransformConvertsOnceToP3() {
        assertEquals(DisplayColorTarget.SRGB_DISPLAY, ColorSpaceManager.RAW_WORKING_TARGET)

        val rawTransformP3 = ColorSpaceManager.buildTransform(
            inputProfile = InputColorProfile.RAW_LINEAR,
            outputTarget = DisplayColorTarget.DISPLAY_P3_WIDE,
            enableSceneToneMapping = false
        )
        assertArrayEquals(ColorSpaceManager.MATRIX_IDENTITY, rawTransformP3.inputToWorkingMatrix3x3, 1e-6f)
        assertArrayEquals(
            ColorSpaceManager.MATRIX_LINEAR_SRGB_TO_DISPLAY_P3,
            rawTransformP3.workingToOutputMatrix3x3,
            1e-6f
        )

        val rawTransformSrgb = ColorSpaceManager.buildTransform(
            inputProfile = InputColorProfile.RAW_LINEAR,
            outputTarget = DisplayColorTarget.SRGB_DISPLAY,
            enableSceneToneMapping = false
        )
        assertArrayEquals(ColorSpaceManager.MATRIX_IDENTITY, rawTransformSrgb.inputToWorkingMatrix3x3, 1e-6f)
        assertArrayEquals(ColorSpaceManager.MATRIX_IDENTITY, rawTransformSrgb.workingToOutputMatrix3x3, 1e-6f)

        // Verify a lossy/linear DNG developed with RAW_WORKING_TARGET yields identity matrix,
        // so passing through rawTransformP3 applies sRGB->P3 exactly once (not squared).
        val meta = minimalDngMetadata(isLossyDng = true)
        val devParams = RawColorMath.buildLinearDevelopParams(meta, ColorSpaceManager.RAW_WORKING_TARGET)
        assertArrayEquals(ColorSpaceManager.MATRIX_IDENTITY, devParams.cameraToWorkingColMajor, 1e-6f)

        val pureLinearRed = floatArrayOf(1f, 0f, 0f)
        val afterDecode = ColorSpaceManager.multiplyMat3Vec3(devParams.cameraToWorkingColMajor, pureLinearRed)
        val afterDisplay = ColorSpaceManager.multiplyMat3Vec3(rawTransformP3.workingToOutputMatrix3x3, afterDecode)
        val expectedOnceP3 = ColorSpaceManager.multiplyMat3Vec3(
            ColorSpaceManager.MATRIX_LINEAR_SRGB_TO_DISPLAY_P3,
            pureLinearRed
        )
        assertArrayEquals(expectedOnceP3, afterDisplay, 1e-6f)
    }

    // --- BUG-014: PyramidProxyGenerator treats both RAW_LINEAR and RAW_LINEAR_CAMERA as linear RAW ---

    @Test
    fun bug014_isLinearRawSessionIncludesRawLinearCamera() {
        assertTrue(PyramidProxyGenerator.isLinearRawSession(true, RawDecodePath.RAW_LINEAR))
        assertTrue(PyramidProxyGenerator.isLinearRawSession(true, RawDecodePath.RAW_LINEAR_CAMERA))
        assertFalse(PyramidProxyGenerator.isLinearRawSession(true, RawDecodePath.PREVIEW_FALLBACK))
        assertFalse(PyramidProxyGenerator.isLinearRawSession(true, RawDecodePath.STANDARD))
        assertFalse(PyramidProxyGenerator.isLinearRawSession(false, RawDecodePath.RAW_LINEAR))
        assertFalse(PyramidProxyGenerator.isLinearRawSession(false, RawDecodePath.RAW_LINEAR_CAMERA))
    }

    // --- BUG-015: EXIF orientations 5 (TRANSPOSE) and 7 (TRANSVERSE) match FullResExportEngine ---

    @Test
    fun bug015_exifTransposeAndTransverseMatchExportOrientation() {
        val transpose = FullResImageDecoder.exifOrientationTransform(ExifInterface.ORIENTATION_TRANSPOSE)
        val transverse = FullResImageDecoder.exifOrientationTransform(ExifInterface.ORIENTATION_TRANSVERSE)
        assertNotNull(transpose)
        assertNotNull(transverse)
        assertEquals(270f, transpose!!.rotateDegrees, 0f)
        assertTrue(transpose.flipHorizontal)
        assertFalse(transpose.flipVertical)
        assertEquals(90f, transverse!!.rotateDegrees, 0f)
        assertTrue(transverse.flipHorizontal)
        assertFalse(transverse.flipVertical)
        assertNull(FullResImageDecoder.exifOrientationTransform(ExifInterface.ORIENTATION_NORMAL))

        // Verify matrix math (preScale(-1, 1) followed by postRotate(deg)) matches RawColorMath.mapOrientedPixel
        // on a non-square 4x3 image for both TRANSPOSE (5) and TRANSVERSE (7).
        val w = 4
        val h = 3
        for (orientation in listOf(ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE)) {
            val t = FullResImageDecoder.exifOrientationTransform(orientation)!!
            val rad = Math.toRadians(t.rotateDegrees.toDouble())
            val c = cos(rad)
            val s = sin(rad)
            val mapped = Array(h) { y ->
                Array(w) { x ->
                    val fx = if (t.flipHorizontal) -x.toDouble() else x.toDouble()
                    val fy = y.toDouble()
                    (fx * c - fy * s) to (fx * s + fy * c)
                }
            }
            val minX = mapped.flatten().minOf { it.first }
            val minY = mapped.flatten().minOf { it.second }
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val mx = (mapped[y][x].first - minX).roundToInt()
                    val my = (mapped[y][x].second - minY).roundToInt()
                    val (ex, ey) = RawColorMath.mapOrientedPixel(x, y, w, h, orientation)
                    assertEquals("orientation=$orientation x=$x y=$y mx", ex, mx)
                    assertEquals("orientation=$orientation x=$x y=$y my", ey, my)
                }
            }
        }
    }

    // --- BUG-019: NormRect.sanitized() never throws when left/top > 0.995 ---

    @Test
    fun bug019_normRectSanitizedHandlesExtremeLeftTopAndNonFiniteValues() {
        val cases = listOf(
            NormRect(0.996f, 0.996f, 1.0f, 1.0f),
            NormRect(0.999f, 0.5f, 1.0f, 0.8f),
            NormRect(1.5f, 2.0f, 3.0f, 4.0f),
            NormRect(1.0f, 1.0f, 0.0f, 0.0f),
            NormRect(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN),
            NormRect(0.998f, 0.998f, Float.NaN, Float.NaN),
            NormRect(-0.5f, -0.5f, -0.1f, -0.1f)
        )
        for (raw in cases) {
            val s = raw.sanitized()
            assertTrue("left out of range for $raw -> $s", s.left in 0f..1f)
            assertTrue("top out of range for $raw -> $s", s.top in 0f..1f)
            assertTrue("right out of range for $raw -> $s", s.right in 0f..1f)
            assertTrue("bottom out of range for $raw -> $s", s.bottom in 0f..1f)
            assertTrue("right <= left for $raw -> $s", s.right > s.left)
            assertTrue("bottom <= top for $raw -> $s", s.bottom > s.top)
        }
    }

    // --- BUG-020: Crop aspect fit & handle drag never throw coerceIn(min > max) ---

    @Test
    fun bug020_fitCropToAspectRatioSurvivesExtremeAspectRatiosAndEdges() {
        val extremeAspects = listOf(0.05f, 0.08f, 0.1f, 0.25f, 1f, 4f, 10f, 20f, 40f, Float.NaN)
        val rects = listOf(
            NormalizedCropRect.FULL,
            NormalizedCropRect(0f, 0f, 0.08f, 0.08f),
            NormalizedCropRect(0.92f, 0.92f, 1f, 1f),
            NormalizedCropRect(0f, 0.92f, 0.08f, 1f),
            NormalizedCropRect(0.92f, 0f, 1f, 0.08f)
        )
        for (rect in rects) {
            for (aspect in extremeAspects) {
                for (ratio in CropAspectRatio.entries) {
                    for (swapped in listOf(false, true)) {
                        val fitted = GeometryTransformEngine.fitCropToAspectRatio(rect, ratio, swapped, aspect)
                        assertValidCropRect(fitted, "fit rect=$rect asp=$aspect ratio=$ratio swap=$swapped")
                    }
                }
            }
        }
    }

    @Test
    fun bug020_applyCropHandleDragSurvivesExtremeRatiosAndEdgeCrops() {
        val extremeAspects = listOf(0.05f, 0.06f, 0.1f, 0.5f, 1f, 2f, 10f, 25f)
        val edgeRects = listOf(
            NormalizedCropRect(0f, 0f, 0.08f, 0.08f),
            NormalizedCropRect(0.92f, 0f, 1f, 0.08f),
            NormalizedCropRect(0f, 0.92f, 0.08f, 1f),
            NormalizedCropRect(0.92f, 0.92f, 1f, 1f),
            NormalizedCropRect(0f, 0.45f, 1f, 0.55f),
            NormalizedCropRect(0.45f, 0f, 0.55f, 1f),
            NormalizedCropRect.FULL
        )
        val deltas = listOf(-0.8f to -0.8f, 0.8f to 0.8f, -0.5f to 0.5f, 0.5f to -0.5f, 0f to 0f)
        for (rect in edgeRects) {
            for (aspect in extremeAspects) {
                for (ratio in listOf(CropAspectRatio.RATIO_16_9, CropAspectRatio.RATIO_3_2, CropAspectRatio.SQUARE_1_1)) {
                    for (swapped in listOf(false, true)) {
                        for (handle in CropDragHandle.entries) {
                            for ((dx, dy) in deltas) {
                                val next = GeometryTransformEngine.applyCropHandleDrag(
                                    startRect = rect,
                                    handle = handle,
                                    deltaNormX = dx,
                                    deltaNormY = dy,
                                    aspectRatio = ratio,
                                    swapped = swapped,
                                    orientedAspect = aspect
                                )
                                assertValidCropRect(
                                    next,
                                    "drag rect=$rect h=$handle asp=$aspect r=$ratio swap=$swapped d=($dx,$dy)"
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun assertValidCropRect(rect: NormalizedCropRect, context: String) {
        assertTrue("$context left=${rect.left}", rect.left in 0f..1f)
        assertTrue("$context top=${rect.top}", rect.top in 0f..1f)
        assertTrue("$context right=${rect.right}", rect.right in 0f..1f)
        assertTrue("$context bottom=${rect.bottom}", rect.bottom in 0f..1f)
        assertTrue("$context right <= left: $rect", rect.right > rect.left)
        assertTrue("$context bottom <= top: $rect", rect.bottom > rect.top)
    }

    private fun minimalDngMetadata(isLossyDng: Boolean): DngMetadata {
        val compression = if (isLossyDng) DngCompression.LOSSY_JPEG else DngCompression.UNCOMPRESSED
        return DngMetadata(
            width = 16,
            height = 16,
            bitsPerSample = 8,
            samplesPerPixel = 3,
            compression = compression,
            compressionTagValue = compression.tagValue,
            photometricInterpretation = DngMetadata.PHOTOMETRIC_LINEAR_RAW,
            cfaPattern = CfaPattern.RGGB,
            blackLevelRepeatRows = 1,
            blackLevelRepeatCols = 1,
            blackLevel = floatArrayOf(0f),
            whiteLevel = floatArrayOf(255f),
            asShotNeutral = floatArrayOf(1f, 1f, 1f),
            colorMatrix1 = null,
            colorMatrix2 = null,
            forwardMatrix1 = null,
            forwardMatrix2 = null,
            calibrationIlluminant1 = 21,
            calibrationIlluminant2 = 21,
            baselineExposureEv = 0f,
            activeArea = DngRect(0, 0, 16, 16),
            defaultCropOriginX = 0f,
            defaultCropOriginY = 0f,
            defaultCropWidth = 16f,
            defaultCropHeight = 16f,
            orientation = ExifInterface.ORIENTATION_NORMAL,
            dngVersion = "1.4.0.0",
            storage = DngStorageLayout(
                isTiled = false,
                blockWidth = 16,
                blockHeight = 16,
                blocksPerRow = 1,
                blocksPerCol = 1,
                offsets = longArrayOf(0L),
                byteCounts = longArrayOf(0L)
            )
        )
    }
}
