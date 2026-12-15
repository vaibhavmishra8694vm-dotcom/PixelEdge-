package com.example

import com.example.core.imaging.ColorSpaceManager
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.InputColorProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorSpaceMathTest {

    @Test
    fun srgbTransferFunctionRoundTripMatchesWithinTolerance() {
        val samples = floatArrayOf(0.0f, 0.01f, 0.04045f, 0.18f, 0.5f, 0.82f, 1.0f)
        for (value in samples) {
            val linear = ColorSpaceManager.srgbToLinear(value)
            val encoded = ColorSpaceManager.linearToSrgb(linear)
            assertEquals("sRGB round-trip mismatch at $value", value, encoded, 1e-4f)
        }
    }

    @Test
    fun adobeRgbTransferFunctionRoundTripMatchesWithinTolerance() {
        val samples = floatArrayOf(0.0f, 0.05f, 0.18f, 0.5f, 0.9f, 1.0f)
        for (value in samples) {
            val linear = ColorSpaceManager.adobeRgbToLinear(value)
            val encoded = ColorSpaceManager.linearToAdobeRgb(linear)
            assertEquals("Adobe RGB round-trip mismatch at $value", value, encoded, 1e-4f)
        }
    }

    @Test
    fun displayP3AndLinearSrgbMatricesAreInversesAndPreserveWhitePoint() {
        val d65White = floatArrayOf(1f, 1f, 1f)
        val p3ToSrgbWhite = ColorSpaceManager.multiplyMat3Vec3(
            ColorSpaceManager.MATRIX_DISPLAY_P3_TO_LINEAR_SRGB,
            d65White
        )
        val srgbToP3White = ColorSpaceManager.multiplyMat3Vec3(
            ColorSpaceManager.MATRIX_LINEAR_SRGB_TO_DISPLAY_P3,
            d65White
        )
        assertTrue(ColorSpaceManager.isNearNeutralWhite(p3ToSrgbWhite, 1e-4f))
        assertTrue(ColorSpaceManager.isNearNeutralWhite(srgbToP3White, 1e-4f))
        assertEquals(1f, p3ToSrgbWhite[0], 1e-4f)
        assertEquals(1f, srgbToP3White[0], 1e-4f)

        val testColor = floatArrayOf(0.75f, 0.35f, 0.2f)
        val working = ColorSpaceManager.multiplyMat3Vec3(
            ColorSpaceManager.MATRIX_DISPLAY_P3_TO_LINEAR_SRGB,
            testColor
        )
        val roundTrip = ColorSpaceManager.multiplyMat3Vec3(
            ColorSpaceManager.MATRIX_LINEAR_SRGB_TO_DISPLAY_P3,
            working
        )
        assertEquals(testColor[0], roundTrip[0], 1e-3f)
        assertEquals(testColor[1], roundTrip[1], 1e-3f)
        assertEquals(testColor[2], roundTrip[2], 1e-3f)
    }

    @Test
    fun wideGamutMatricesPreserveD65NeutralWhiteAndExpandSaturatedPrimaries() {
        val white = floatArrayOf(1f, 1f, 1f)
        val adobeWhite = ColorSpaceManager.multiplyMat3Vec3(
            ColorSpaceManager.MATRIX_ADOBE_RGB_TO_LINEAR_SRGB,
            white
        )
        val bt2020White = ColorSpaceManager.multiplyMat3Vec3(
            ColorSpaceManager.MATRIX_BT2020_TO_LINEAR_SRGB,
            white
        )
        assertTrue(ColorSpaceManager.isNearNeutralWhite(adobeWhite, 1e-3f))
        assertTrue(ColorSpaceManager.isNearNeutralWhite(bt2020White, 1e-3f))

        // Pure Display P3 green lies outside sRGB gamut, so linear sRGB green > 1.0 & red < 0.0
        val p3Green = floatArrayOf(0f, 1f, 0f)
        val linearWorking = ColorSpaceManager.multiplyMat3Vec3(
            ColorSpaceManager.MATRIX_DISPLAY_P3_TO_LINEAR_SRGB,
            p3Green
        )
        assertTrue("Expected out-of-sRGB red component < 0 in scene linear space", linearWorking[0] < 0f)
        assertTrue("Expected expanded green > 1.0 in scene linear space", linearWorking[1] > 1f)
    }

    @Test
    fun softShoulderToneMapPreservesSdrAndCompressesHdrMonotonically() {
        // SDR region [0, 0.85] must remain exact
        assertEquals(0f, ColorSpaceManager.softShoulderToneMap(-0.25f), 1e-6f)
        assertEquals(0f, ColorSpaceManager.softShoulderToneMap(0f), 1e-6f)
        assertEquals(0.18f, ColorSpaceManager.softShoulderToneMap(0.18f), 1e-6f)
        assertEquals(0.85f, ColorSpaceManager.softShoulderToneMap(0.85f), 1e-6f)

        // Scene-referred HDR highlights > 0.85 compress strictly monotonically below 1.0
        val h1 = ColorSpaceManager.softShoulderToneMap(1.0f)
        val h2 = ColorSpaceManager.softShoulderToneMap(2.0f)
        val h3 = ColorSpaceManager.softShoulderToneMap(6.0f)
        val h4 = ColorSpaceManager.softShoulderToneMap(20.0f)

        assertTrue(h1 > 0.85f && h1 < 1.0f)
        assertTrue(h2 > h1 && h2 < 1.0f)
        assertTrue(h3 > h2 && h3 < 1.0f)
        assertTrue(h4 > h3 && h4 < 1.0f)
        assertTrue(!h4.isNaN() && h4.isFinite())
    }

    @Test
    fun transformRgbCpuIdentitySrgbPipelineMatchesInputInSdrRange() {
        val transform = ColorSpaceManager.buildTransform(
            inputProfile = InputColorProfile.SRGB,
            outputTarget = DisplayColorTarget.SRGB_DISPLAY,
            enableSceneToneMapping = true
        )
        // Mid-tone sRGB (0.5, 0.3, 0.7) has linear <= 0.45 (< 0.85 knee), so output must match input
        val input = floatArrayOf(0.5f, 0.3f, 0.7f)
        val output = ColorSpaceManager.transformRgbCpu(input, transform)
        assertEquals(input[0], output[0], 1e-3f)
        assertEquals(input[1], output[1], 1e-3f)
        assertEquals(input[2], output[2], 1e-3f)
    }
}
