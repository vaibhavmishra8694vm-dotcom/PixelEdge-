package com.example.core.imaging

import android.graphics.Bitmap
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic luminance distribution summary computed locally from image pixels.
 */
data class LuminanceHistogram(
    val bins: IntArray,
    val sampleCount: Int
) {
    fun percentile(fraction: Float): Float {
        if (sampleCount <= 0 || bins.isEmpty()) return fraction.coerceIn(0f, 1f)
        val target = (fraction.coerceIn(0f, 1f) * sampleCount).toInt().coerceIn(0, sampleCount)
        var cumulative = 0
        for (i in bins.indices) {
            cumulative += bins[i]
            if (cumulative >= target) {
                return i.toFloat() / (bins.size - 1).coerceAtLeast(1).toFloat()
            }
        }
        return 1f
    }

    /**
     * Normalized 64-bin silhouette in `[0, 1]` suitable for compact histogram overlays.
     */
    fun normalizedBins(targetBinCount: Int = 64): FloatArray {
        val out = FloatArray(targetBinCount)
        if (sampleCount <= 0 || bins.isEmpty()) return out
        val groupSize = (bins.size / targetBinCount).coerceAtLeast(1)
        var maxVal = 1
        for (i in 0 until targetBinCount) {
            var sum = 0
            val start = i * groupSize
            val end = min(bins.size, start + groupSize)
            for (j in start until end) sum += bins[j]
            out[i] = sum.toFloat()
            if (sum > maxVal) maxVal = sum
        }
        val inv = 1f / maxVal.toFloat()
        for (i in out.indices) out[i] = (out[i] * inv).coerceIn(0f, 1f)
        return out
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LuminanceHistogram) return false
        return sampleCount == other.sampleCount && bins.contentEquals(other.bins)
    }

    override fun hashCode(): Int = 31 * bins.contentHashCode() + sampleCount
}

/**
 * Balanced pro tonal recommendation produced deterministically on-device.
 */
data class AutoToneSuggestion(
    val exposureEv: Float,
    val contrast: Float,
    val highlights: Float,
    val shadows: Float,
    val whites: Float,
    val blacks: Float
)

/**
 * Deterministic 100% on-device Auto-Tone analyzer using perceptual luminance percentiles.
 * Balances exposure, dynamic range, whites, and blacks while protecting highlight roll-off
 * and shadow texture with zero network or cloud dependencies.
 */
object AutoToneAnalyzer {

    private const val HISTOGRAM_BINS = 256
    private const val TARGET_MEDIAN_LUMA = 0.46f
    private const val TARGET_BLACK_FLOOR = 0.025f
    private const val TARGET_WHITE_CEILING = 0.965f
    private const val TARGET_SPREAD = 0.72f

    fun computeHistogramFromBitmap(bitmap: Bitmap): LuminanceHistogram {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return LuminanceHistogram(IntArray(HISTOGRAM_BINS), 0)
        }
        val w = bitmap.width
        val h = bitmap.height
        val stride = max(1, min(w, h) / 160)
        val rowBuffer = IntArray(w)
        val bins = IntArray(HISTOGRAM_BINS)
        var count = 0

        var y = 0
        while (y < h) {
            bitmap.getPixels(rowBuffer, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                val pixel = rowBuffer[x]
                val r = (pixel ushr 16) and 0xFF
                val g = (pixel ushr 8) and 0xFF
                val b = pixel and 0xFF
                val luma = ((54 * r + 183 * g + 19 * b) ushr 8).coerceIn(0, 255)
                bins[luma]++
                count++
                x += stride
            }
            y += stride
        }
        return LuminanceHistogram(bins = bins, sampleCount = count)
    }

    fun computeHistogramFromLumaSamples(samples: FloatArray): LuminanceHistogram {
        val bins = IntArray(HISTOGRAM_BINS)
        var count = 0
        for (raw in samples) {
            if (!raw.isFinite()) continue
            val idx = (raw.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
            bins[idx]++
            count++
        }
        return LuminanceHistogram(bins = bins, sampleCount = count)
    }

    fun analyze(histogram: LuminanceHistogram): AutoToneSuggestion {
        if (histogram.sampleCount <= 0) {
            return AutoToneSuggestion(0f, 0f, 0f, 0f, 0f, 0f)
        }

        val p01 = histogram.percentile(0.01f)
        val p05 = histogram.percentile(0.05f)
        val p50 = histogram.percentile(0.50f)
        val p95 = histogram.percentile(0.95f)
        val p99 = histogram.percentile(0.99f)

        // 1. Gentle perceptual-to-linear EV shift toward balanced midtone (~0.46 sRGB)
        val safeMedian = p50.coerceIn(0.06f, 0.92f)
        val logRatio = ln(TARGET_MEDIAN_LUMA / safeMedian) / ln(2.0).toFloat()
        // Dampen shift (0.62x) to respect artistic key while fixing under/over-exposure
        val exposureEv = (logRatio * 0.62f).coerceIn(-1.45f, 1.45f)

        // 2. Highlight roll-off protection when bright regions crowd the ceiling
        val highlights = when {
            p99 > 0.96f && p95 > 0.84f -> -((p95 - 0.80f) * 2.2f).coerceIn(0.08f, 0.55f)
            p95 < 0.62f -> ((0.68f - p95) * 0.65f).coerceIn(0f, 0.25f)
            else -> 0f
        }

        // 3. Shadow detail recovery when deep tones cluster near black
        val shadows = when {
            p05 < 0.12f && p50 < 0.42f -> ((0.16f - p05) * 2.6f).coerceIn(0.06f, 0.52f)
            p05 > 0.30f -> -((p05 - 0.26f) * 0.9f).coerceIn(0f, 0.28f)
            else -> 0f
        }

        // 4. Whites & Blacks dynamic-range anchoring without harsh clipping
        val whites = when {
            p99 < 0.86f -> ((TARGET_WHITE_CEILING - p99) * 1.35f).coerceIn(0f, 0.48f)
            p99 > 0.985f -> -0.18f
            else -> 0f
        }

        val blacks = when {
            p01 > 0.08f -> -((p01 - TARGET_BLACK_FLOOR) * 1.45f).coerceIn(0f, 0.48f)
            p01 < 0.008f && p05 < 0.06f -> 0.14f
            else -> 0f
        }

        // 5. Contrast modulation from mid-spread (p95 - p05)
        val spread = (p95 - p05).coerceIn(0.05f, 1f)
        val contrast = ((TARGET_SPREAD - spread) * 0.72f).coerceIn(-0.28f, 0.42f)

        return AutoToneSuggestion(
            exposureEv = round2(exposureEv),
            contrast = round2(contrast),
            highlights = round2(highlights),
            shadows = round2(shadows),
            whites = round2(whites),
            blacks = round2(blacks)
        )
    }

    private fun round2(value: Float): Float =
        if (value.isFinite()) kotlin.math.round(value * 100f) / 100f else 0f
}
