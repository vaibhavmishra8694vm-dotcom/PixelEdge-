package com.example

import com.example.core.imaging.ChromaticAberrationEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class ChromaticAberrationEstimatorTest {

    @Test
    fun `neutral synthetic radial edge image returns near zero CA and defringe`() {
        val w = 160
        val h = 160
        val rgb = buildRadialDiskImage(w, h, rScale = 1.0f, bScale = 1.0f)

        val est = ChromaticAberrationEstimator.estimate(w, h, rgb)

        assertTrue("Expected enough radial edges analyzed", est.analyzedEdgeCount >= 12)
        assertEquals(0f, est.redCyanShift, 0.02f)
        assertEquals(0f, est.blueYellowShift, 0.02f)
        assertEquals(0f, est.defringeAmount, 0.02f)
    }

    @Test
    fun `synthetic image with known radial RB shift recovers direction and magnitude`() {
        val w = 180
        val h = 180
        // R shifted outward by ~2% (rScale = 1.02), B shifted inward by ~2% (bScale = 0.98)
        val rgb = buildRadialDiskImage(w, h, rScale = 1.02f, bScale = 0.98f)

        val est = ChromaticAberrationEstimator.estimate(w, h, rgb)

        assertTrue("Expected enough radial edges analyzed", est.analyzedEdgeCount >= 12)
        assertTrue(
            "Expected positive redCyanShift to pull outward-shifted R back, got ${est.redCyanShift}",
            est.redCyanShift > 0.15f
        )
        assertTrue(
            "Expected negative blueYellowShift to pull inward-shifted B out, got ${est.blueYellowShift}",
            est.blueYellowShift < -0.15f
        )
        assertTrue(
            "Expected R and B estimates roughly symmetric in magnitude: R=${est.redCyanShift}, B=${est.blueYellowShift}",
            abs(est.redCyanShift + est.blueYellowShift) < 0.35f
        )
    }

    @Test
    fun `purple fringed edge triggers non-zero automatic defringe`() {
        val w = 128
        val h = 128
        val rgb = FloatArray(w * h * 3)
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        for (y in 0 until h) {
            for (x in 0 until w) {
                val r = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
                val o = (y * w + x) * 3
                when {
                    r < 34f -> {
                        rgb[o] = 0.9f
                        rgb[o + 1] = 0.9f
                        rgb[o + 2] = 0.9f
                    }
                    r < 38f -> {
                        // Strong purple fringe band right along the high-contrast ring
                        rgb[o] = 0.85f
                        rgb[o + 1] = 0.10f
                        rgb[o + 2] = 0.90f
                    }
                    else -> {
                        rgb[o] = 0.05f
                        rgb[o + 1] = 0.05f
                        rgb[o + 2] = 0.05f
                    }
                }
            }
        }

        val est = ChromaticAberrationEstimator.estimate(w, h, rgb)
        assertTrue("Expected positive defringe for purple-fringed edge, got ${est.defringeAmount}", est.defringeAmount > 0.10f)
    }

    @Test
    fun `cancellation callback short-circuits cleanly`() {
        val w = 96
        val h = 96
        val rgb = buildRadialDiskImage(w, h, rScale = 1.03f, bScale = 0.97f)
        val est = ChromaticAberrationEstimator.estimate(w, h, rgb, isCancelled = { true })
        assertEquals(0, est.analyzedEdgeCount)
        assertEquals(0f, est.redCyanShift, 0f)
        assertEquals(0f, est.blueYellowShift, 0f)
    }

    private fun buildRadialDiskImage(w: Int, h: Int, rScale: Float, bScale: Float): FloatArray {
        val rgb = FloatArray(w * h * 3)
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val radii = floatArrayOf(0.45f * min(cx, cy), 0.72f * min(cx, cy))
        fun ringValue(dist: Float): Float {
            var v = 0.08f
            for ((idx, ringR) in radii.withIndex()) {
                val edge = (ringR - dist) / 1.5f
                val t = ((edge + 0.5f).coerceIn(0f, 1f))
                val smooth = t * t * (3f - 2f * t)
                v = if (idx % 2 == 0) max(v, 0.1f + 0.85f * smooth) else (v * (1f - 0.8f * smooth))
            }
            return v.coerceIn(0f, 1f)
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dist = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
                val o = (y * w + x) * 3
                rgb[o] = ringValue(dist / rScale)
                rgb[o + 1] = ringValue(dist)
                rgb[o + 2] = ringValue(dist / bScale)
            }
        }
        return rgb
    }
}
