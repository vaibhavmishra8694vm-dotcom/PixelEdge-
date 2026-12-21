package com.example.core.imaging

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Deterministic result of analyzing an image for lateral chromatic aberration (red/cyan & blue/yellow
 * radial shifts) and purple/green high-contrast fringes.
 */
data class ChromaticAberrationEstimate(
    val redCyanShift: Float = 0f,
    val blueYellowShift: Float = 0f,
    val defringeAmount: Float = 0f,
    val analyzedEdgeCount: Int = 0
)

/**
 * Pure-Kotlin, 100% offline lateral Chromatic Aberration estimator.
 *
 * Analyzes strong radial edges away from the image center on a downscaled copy, solving for
 * radial R and B channel shifts relative to G along the edge's radial axis, and measures
 * purple/green fringe energy near high-contrast edges for automatic Defringe strength.
 */
object ChromaticAberrationEstimator {

    private const val DEFAULT_MAX_ANALYSIS_DIM = 384
    private const val MIN_RADIAL_NORM = 0.22f
    private const val MAX_RADIAL_NORM = 0.94f
    private const val MIN_GRADIENT_MAG = 0.08f
    private const val MIN_RADIAL_ALIGNMENT = 0.65f
    private const val MAX_SEARCH_SHIFT_PX = 4
    private const val MIN_EDGE_SAMPLES = 12
    private const val MAX_EDGE_SAMPLES = 1800

    /**
     * Convenience wrapper running [estimate] on a downscaled copy of [bitmap] (must be called off UI thread).
     */
    fun estimateFromBitmap(
        bitmap: Bitmap,
        maxDim: Int = DEFAULT_MAX_ANALYSIS_DIM,
        isCancelled: () -> Boolean = { false }
    ): ChromaticAberrationEstimate {
        if (bitmap.isRecycled || bitmap.width < 16 || bitmap.height < 16 || isCancelled()) {
            return ChromaticAberrationEstimate()
        }
        val safeMax = maxDim.coerceIn(64, 512)
        val scale = min(1f, safeMax.toFloat() / max(bitmap.width, bitmap.height).toFloat())
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(16)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(16)
        val scaled = if (w == bitmap.width && h == bitmap.height) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        }
        return try {
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            val rgb = FloatArray(w * h * 3)
            for (i in pixels.indices) {
                val c = pixels[i]
                val o = i * 3
                rgb[o] = ((c ushr 16) and 0xFF) / 255f
                rgb[o + 1] = ((c ushr 8) and 0xFF) / 255f
                rgb[o + 2] = (c and 0xFF) / 255f
            }
            estimate(w, h, rgb, isCancelled)
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) {
                scaled.recycle()
            }
        }
    }

    /**
     * Estimates lateral CA parameters from a row-major interleaved RGB buffer (`0..1` float per channel).
     *
     * Sign convention matches `StudioOpticalShaders.applyChromaticAberration`:
     * - `redShift = radialDir * (redCyanShift * 8.0) * texelSize`
     * - Positive `redCyanShift` samples R further outward (corrects outward-shifted R).
     * - Positive `blueYellowShift` samples B further outward (corrects outward-shifted B).
     */
    fun estimate(
        width: Int,
        height: Int,
        rgb: FloatArray,
        isCancelled: () -> Boolean = { false }
    ): ChromaticAberrationEstimate {
        if (width < 16 || height < 16 || rgb.size < width * height * 3 || isCancelled()) {
            return ChromaticAberrationEstimate()
        }

        val cx = (width - 1) * 0.5f
        val cy = (height - 1) * 0.5f
        val invHalfW = 1f / max(cx, 1f)
        val invHalfH = 1f / max(cy, 1f)
        val stride = max(1, min(width, height) / 96)
        val margin = MAX_SEARCH_SHIFT_PX + 2

        var sumRNum = 0.0
        var sumBNum = 0.0
        var sumDen = 0.0
        var edgeCount = 0
        var fringeEnergySum = 0.0
        var fringeSampleCount = 0

        var y = margin
        while (y < height - margin && edgeCount < MAX_EDGE_SAMPLES) {
            if (isCancelled()) return ChromaticAberrationEstimate()
            val ny = (y - cy) * invHalfH
            var x = margin
            while (x < width - margin && edgeCount < MAX_EDGE_SAMPLES) {
                val nx = (x - cx) * invHalfW
                val rSq = nx * nx + ny * ny
                val rNorm = sqrt(rSq)
                if (rNorm in MIN_RADIAL_NORM..MAX_RADIAL_NORM) {
                    val idx = (y * width + x) * 3
                    val gL = rgb[(y * width + (x - 1)) * 3 + 1]
                    val gR = rgb[(y * width + (x + 1)) * 3 + 1]
                    val gT = rgb[((y - 1) * width + x) * 3 + 1]
                    val gB = rgb[((y + 1) * width + x) * 3 + 1]
                    val gx = (gR - gL) * 0.5f
                    val gy = (gB - gT) * 0.5f
                    val gradMag = sqrt(gx * gx + gy * gy)

                    if (gradMag >= MIN_GRADIENT_MAG) {
                        val ux = nx / rNorm
                        val uy = ny / rNorm
                        val radialGrad = abs(gx * ux + gy * uy)
                        if (radialGrad / gradMag >= MIN_RADIAL_ALIGNMENT) {
                            // Measure local fringe energy regardless of radial alignment threshold
                            val rC = rgb[idx]
                            val gC = rgb[idx + 1]
                            val bC = rgb[idx + 2]
                            val purpleExcess = max(min(rC, bC) - gC, 0f)
                            val greenExcess = max(gC - max(rC, bC), 0f)
                            fringeEnergySum += max(purpleExcess, greenExcess).toDouble()
                            fringeSampleCount++

                            // Normalize edge direction into pixel space using (dx, dy) from image center
                            val dxPx = x - cx
                            val dyPx = y - cy
                            val dPxLen = sqrt(dxPx * dxPx + dyPx * dyPx).coerceAtLeast(1f)
                            val dirX = dxPx / dPxLen
                            val dirY = dyPx / dPxLen

                            val shiftR = findBestRadialShift(width, height, rgb, x, y, dirX, dirY, channel = 0)
                            val shiftB = findBestRadialShift(width, height, rgb, x, y, dirX, dirY, channel = 2)

                            // Shader radial profile magnitude in pixels:
                            // radialScale = 0.5 * rNorm * (0.35 + 0.65 * rSq) * 8.0 = 4.0 * rNorm * (0.35 + 0.65 * rSq)
                            val shaderCoeff = (4.0 * rNorm * (0.35 + 0.65 * rSq))
                            val weight = gradMag.toDouble() * shaderCoeff
                            sumRNum += weight * shiftR
                            sumBNum += weight * shiftB
                            sumDen += weight * shaderCoeff
                            edgeCount++
                        }
                    }
                }
                x += stride
            }
            y += stride
        }

        if (edgeCount < MIN_EDGE_SAMPLES || sumDen <= 1e-6) {
            return ChromaticAberrationEstimate(analyzedEdgeCount = edgeCount)
        }

        val rawR = (sumRNum / sumDen).toFloat()
        val rawB = (sumBNum / sumDen).toFloat()

        // Suppress tiny sensor/resampling noise so neutral images cleanly return 0
        val deadzone = 0.015f
        val cleanR = if (abs(rawR) < deadzone) 0f else rawR.coerceIn(-1f, 1f)
        val cleanB = if (abs(rawB) < deadzone) 0f else rawB.coerceIn(-1f, 1f)

        val avgFringe = if (fringeSampleCount > 0) (fringeEnergySum / fringeSampleCount).toFloat() else 0f
        val defringe = if (avgFringe > 0.025f) {
            ((avgFringe - 0.025f) / 0.16f).coerceIn(0f, 0.85f)
        } else {
            0f
        }

        return ChromaticAberrationEstimate(
            redCyanShift = cleanR,
            blueYellowShift = cleanB,
            defringeAmount = defringe,
            analyzedEdgeCount = edgeCount
        )
    }

    /**
     * Sub-pixel 1D SSD match along the radial vector `(dirX, dirY)` comparing `channel(p + s*dir)`
     * against the green channel `G(p)` over a 3-tap window centered on `(x, y)`.
     * Positive returned shift means the channel sits further outward than green.
     */
    private fun findBestRadialShift(
        width: Int,
        height: Int,
        rgb: FloatArray,
        x: Int,
        y: Int,
        dirX: Float,
        dirY: Float,
        channel: Int
    ): Double {
        val count = MAX_SEARCH_SHIFT_PX * 2 + 1
        val errors = DoubleArray(count)
        var bestIdx = MAX_SEARCH_SHIFT_PX
        var bestErr = Double.POSITIVE_INFINITY

        for (i in 0 until count) {
            val s = (i - MAX_SEARCH_SHIFT_PX).toFloat()
            var ssd = 0.0
            for (t in -1..1) {
                val gx = x + dirX * t
                val gy = y + dirY * t
                val cx = x + dirX * (t + s)
                val cy = y + dirY * (t + s)
                val gVal = sampleChannelBilinear(width, height, rgb, gx, gy, 1)
                val cVal = sampleChannelBilinear(width, height, rgb, cx, cy, channel)
                val diff = (cVal - gVal).toDouble()
                ssd += diff * diff
            }
            errors[i] = ssd
            if (ssd < bestErr) {
                bestErr = ssd
                bestIdx = i
            }
        }

        // Parabolic sub-pixel refinement around the discrete minimum
        var refined = (bestIdx - MAX_SEARCH_SHIFT_PX).toDouble()
        if (bestIdx in 1 until count - 1) {
            val eL = errors[bestIdx - 1]
            val eC = errors[bestIdx]
            val eR = errors[bestIdx + 1]
            val denom = eL - 2.0 * eC + eR
            if (abs(denom) > 1e-6) {
                val delta = (0.5 * (eL - eR) / denom).coerceIn(-0.5, 0.5)
                refined += delta
            }
        }
        return refined
    }

    private fun sampleChannelBilinear(
        width: Int,
        height: Int,
        rgb: FloatArray,
        x: Float,
        y: Float,
        channel: Int
    ): Float {
        val sx = x.coerceIn(0f, (width - 1).toFloat())
        val sy = y.coerceIn(0f, (height - 1).toFloat())
        val x0 = sx.toInt()
        val y0 = sy.toInt()
        val x1 = (x0 + 1).coerceAtMost(width - 1)
        val y1 = (y0 + 1).coerceAtMost(height - 1)
        val fx = sx - x0
        val fy = sy - y0
        val v00 = rgb[(y0 * width + x0) * 3 + channel]
        val v10 = rgb[(y0 * width + x1) * 3 + channel]
        val v01 = rgb[(y1 * width + x0) * 3 + channel]
        val v11 = rgb[(y1 * width + x1) * 3 + channel]
        val top = v00 + (v10 - v00) * fx
        val bot = v01 + (v11 - v01) * fx
        return top + (bot - top) * fy
    }
}
