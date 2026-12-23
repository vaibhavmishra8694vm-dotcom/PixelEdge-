package com.example.core.imaging

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import androidx.annotation.RequiresApi
import com.example.core.gpu.MemoryPressureTier
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.LinearRgba16FBuffer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Runtime & source-eligibility check for honest Ultra HDR JPEG export.
 *
 * Ultra HDR is offered ONLY on Android 14+ (API 34+) AND only when the source is a real
 * linear RAW image containing meaningful highlight values above `1.0`. Never fakes a gain map.
 */
data class UltraHdrEligibility(
    val supported: Boolean,
    val hasApiSupport: Boolean,
    val hasRealHdrSource: Boolean,
    val maxHighlightRatio: Float = 1f,
    val unavailableReason: String? = null
) {
    companion object {
        const val MIN_ULTRA_HDR_API = Build.VERSION_CODES.UPSIDE_DOWN_CAKE // API 34

        fun evaluate(
            sdkInt: Int,
            isLinearRawSource: Boolean,
            hasMeaningfulHighlights: Boolean,
            maxHighlightRatio: Float = 1f
        ): UltraHdrEligibility = when {
            sdkInt < MIN_ULTRA_HDR_API -> UltraHdrEligibility(
                supported = false,
                hasApiSupport = false,
                hasRealHdrSource = isLinearRawSource && hasMeaningfulHighlights,
                maxHighlightRatio = maxHighlightRatio,
                unavailableReason = "Ultra HDR JPEG export requires Android 14 (API 34) or newer."
            )
            !isLinearRawSource || !hasMeaningfulHighlights -> UltraHdrEligibility(
                supported = false,
                hasApiSupport = true,
                hasRealHdrSource = false,
                maxHighlightRatio = maxHighlightRatio,
                unavailableReason = "Needs a RAW photo with highlight detail."
            )
            else -> UltraHdrEligibility(
                supported = true,
                hasApiSupport = true,
                hasRealHdrSource = true,
                maxHighlightRatio = maxHighlightRatio,
                unavailableReason = null
            )
        }
    }
}

/**
 * Pure-Kotlin gain map math and API 34+ `android.graphics.Gainmap` encoder for Ultra HDR JPEGs.
 *
 * Standard single-plane log2 gain map formula:
 * - `hdr = clamp(max(R_hdr, G_hdr, B_hdr), 0, MAX_BOOST_RATIO)` (linear scene-referred, tone roll-off = 0)
 * - `sdr = clamp(max(R_sdr, G_sdr, B_sdr), 0, 1)` (linear soft-shoulder tone-mapped)
 * - `logGain = log2((hdr + EPS) / (sdr + EPS))`
 * - `u = clamp((logGain - LOG2_MIN_BOOST) / (LOG2_MAX_BOOST - LOG2_MIN_BOOST), 0, 1)`
 * - Stored as 8-bit `ALPHA_8` at half or quarter resolution under memory pressure.
 */
object UltraHdrGainMapEngine {

    const val MIN_BOOST_RATIO = 1.0f       // 0 stops
    const val MAX_BOOST_RATIO = 8.0f       // +3 stops max boost
    const val LOG2_MIN_BOOST = 0.0f
    const val LOG2_MAX_BOOST = 3.0f
    const val EPSILON = 1f / 64f           // 0.015625f avoids shadow noise / div-by-zero
    const val HIGHLIGHT_THRESHOLD = 1.05f
    const val MIN_HIGHLIGHT_FRACTION = 0.002f
    private const val LN2 = 0.6931471805599453

    const val MAX_LONG_EDGE_NORMAL = 4096
    const val MAX_LONG_EDGE_LOW_MEM = 2048

    fun maxLongEdgeForMemoryTier(tier: MemoryPressureTier): Int = when (tier) {
        MemoryPressureTier.LOW_MEMORY,
        MemoryPressureTier.CRITICAL -> MAX_LONG_EDGE_LOW_MEM
        else -> MAX_LONG_EDGE_NORMAL
    }

    fun gainMapDownscaleForMemoryTier(tier: MemoryPressureTier): Int = when (tier) {
        MemoryPressureTier.LOW_MEMORY,
        MemoryPressureTier.CRITICAL -> 4
        else -> 2
    }

    /**
     * Scans a linear FP16 RGBA buffer (strided) to determine whether it contains genuine
     * scene-referred highlights above `1.0` suitable for an honest Ultra HDR gain map.
     */
    fun analyzeHdrHighlights(
        buffer: LinearRgba16FBuffer,
        threshold: Float = HIGHLIGHT_THRESHOLD,
        minFraction: Float = MIN_HIGHLIGHT_FRACTION
    ): Pair<Boolean, Float> {
        val totalPixels = buffer.width.toLong() * buffer.height.toLong()
        if (totalPixels <= 0L) return false to 1f
        val stride = max(1, (totalPixels / 16_384L).toInt())
        var sampled = 0
        var aboveThreshold = 0
        var maxPeak = 1f
        val half = buffer.halfFloatRgba
        val halfLimit = half.limit()
        var px = 0L
        while (px < totalPixels) {
            val base = (px * 4L).toInt()
            if (base + 2 >= halfLimit) break
            val r = HalfFloatCodec.halfToFloat(half.get(base))
            val g = HalfFloatCodec.halfToFloat(half.get(base + 1))
            val b = HalfFloatCodec.halfToFloat(half.get(base + 2))
            val peak = max(r, max(g, b))
            if (peak.isFinite()) {
                if (peak > maxPeak) maxPeak = peak
                if (peak > threshold) aboveThreshold++
            }
            sampled++
            px += stride.toLong()
        }
        val fraction = if (sampled > 0) aboveThreshold.toFloat() / sampled.toFloat() else 0f
        return (fraction >= minFraction && maxPeak > threshold) to maxPeak.coerceIn(1f, MAX_BOOST_RATIO)
    }

    /**
     * Computes a single normalized gain byte `[0..255]` from linear HDR & SDR pixel peaks.
     */
    fun computeGainByte(hdrLinearPeak: Float, sdrLinearPeak: Float): Int {
        val hdr = hdrLinearPeak.coerceIn(0f, MAX_BOOST_RATIO)
        val sdr = sdrLinearPeak.coerceIn(0f, 1f)
        val ratio = (hdr + EPSILON) / (sdr + EPSILON)
        val logGain = (ln(ratio.toDouble()) / LN2).toFloat()
        val norm = ((logGain - LOG2_MIN_BOOST) / (LOG2_MAX_BOOST - LOG2_MIN_BOOST)).coerceIn(0f, 1f)
        return (norm * 255f).roundToInt().coerceIn(0, 255)
    }

    /**
     * Inverse reconstruction math matching `android.graphics.Gainmap` with `gamma = 1.0`.
     */
    fun reconstructHdrPeak(sdrLinearPeak: Float, gainByte: Int): Float {
        val u = (gainByte.coerceIn(0, 255) / 255f)
        val logGain = LOG2_MIN_BOOST + u * (LOG2_MAX_BOOST - LOG2_MIN_BOOST)
        val gain = 2.0.pow(logGain.toDouble()).toFloat()
        val sdr = sdrLinearPeak.coerceIn(0f, 1f)
        return ((sdr + EPSILON) * gain - EPSILON).coerceAtLeast(0f)
    }

    /**
     * Builds a single-channel 8-bit gain-map plane at `1 / downscale` resolution directly
     * from matched linear HDR & SDR pixel luminance buffers.
     */
    fun buildGainMapBytes(
        width: Int,
        height: Int,
        downscale: Int,
        hdrLinearRgba16F: LinearRgba16FBuffer,
        sdrBitmap: Bitmap
    ): Triple<Int, Int, ByteArray> {
        val ds = downscale.coerceIn(1, 8)
        val gw = (width / ds).coerceAtLeast(1)
        val gh = (height / ds).coerceAtLeast(1)
        val out = ByteArray(gw * gh)
        val half = hdrLinearRgba16F.halfFloatRgba
        val hw = hdrLinearRgba16F.width.coerceAtLeast(1)
        val hh = hdrLinearRgba16F.height.coerceAtLeast(1)
        val sw = sdrBitmap.width.coerceAtLeast(1)
        val sh = sdrBitmap.height.coerceAtLeast(1)
        val sdrRow = IntArray(sw)

        for (gy in 0 until gh) {
            val sy = ((gy.toLong() * sh) / gh).toInt().coerceIn(0, sh - 1)
            val hy = ((gy.toLong() * hh) / gh).toInt().coerceIn(0, hh - 1)
            sdrBitmap.getPixels(sdrRow, 0, sw, 0, sy, sw, 1)
            val hdrRowBase = hy * hw
            val dstRow = gy * gw
            for (gx in 0 until gw) {
                val sx = ((gx.toLong() * sw) / gw).toInt().coerceIn(0, sw - 1)
                val hx = ((gx.toLong() * hw) / gw).toInt().coerceIn(0, hw - 1)
                val c = sdrRow[sx]
                val sdrR = ColorSpaceManager.srgbToLinear(((c ushr 16) and 0xFF) / 255f)
                val sdrG = ColorSpaceManager.srgbToLinear(((c ushr 8) and 0xFF) / 255f)
                val sdrB = ColorSpaceManager.srgbToLinear((c and 0xFF) / 255f)
                val sdrPeak = max(sdrR, max(sdrG, sdrB))

                val hIdx = (hdrRowBase + hx) * 4
                val hdrPeak = if (hIdx + 2 < half.limit()) {
                    val hr = HalfFloatCodec.halfToFloat(half.get(hIdx))
                    val hg = HalfFloatCodec.halfToFloat(half.get(hIdx + 1))
                    val hb = HalfFloatCodec.halfToFloat(half.get(hIdx + 2))
                    max(hr, max(hg, hb))
                } else {
                    sdrPeak
                }
                out[dstRow + gx] = computeGainByte(hdrPeak, sdrPeak).toByte()
            }
        }
        return Triple(gw, gh, out)
    }

    /**
     * Encodes an Ultra HDR JPEG using `android.graphics.Gainmap` on API 34+, embeds ICC via
     * [IccEmbedder] (preserving trailing gain-map JPEG & MPF offsets byte-for-byte), and writes
     * to [outputFile]. Throws loudly if API < 34 or if encoding fails — never silently outputs
     * a plain SDR JPEG labeled as Ultra HDR.
     */
    fun encodeUltraHdrJpegToFile(
        sdrBitmap: Bitmap,
        gainMapWidth: Int,
        gainMapHeight: Int,
        gainMapBytes: ByteArray,
        quality: Int,
        colorTarget: DisplayColorTarget,
        outputFile: File
    ) {
        if (Build.VERSION.SDK_INT < UltraHdrEligibility.MIN_ULTRA_HDR_API) {
            throw IllegalStateException("Ultra HDR JPEG export requires Android 14 (API 34) or newer.")
        }
        val encoded = Api34UltraHdrBridge.compressWithGainmap(
            sdrBitmap = sdrBitmap,
            gainMapWidth = gainMapWidth,
            gainMapHeight = gainMapHeight,
            gainMapBytes = gainMapBytes,
            quality = quality.coerceIn(ExportOptions.MIN_QUALITY, ExportOptions.MAX_QUALITY)
        )
        val icc = IccProfileBuilder.forColorTarget(colorTarget)
        val withIcc = IccEmbedder.embedInJpeg(encoded, icc)
        val finalBytes = if (withIcc.embedded) withIcc.bytes else encoded
        FileOutputStream(outputFile).use { fos ->
            fos.write(finalBytes)
            fos.flush()
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private object Api34UltraHdrBridge {
        fun compressWithGainmap(
            sdrBitmap: Bitmap,
            gainMapWidth: Int,
            gainMapHeight: Int,
            gainMapBytes: ByteArray,
            quality: Int
        ): ByteArray {
            val gainBitmap = Bitmap.createBitmap(gainMapWidth, gainMapHeight, Bitmap.Config.ALPHA_8)
            var workingSdr: Bitmap? = null
            try {
                gainBitmap.copyPixelsFromBuffer(ByteBuffer.wrap(gainMapBytes))
                val gainmap = Gainmap(gainBitmap).apply {
                    setRatioMin(MIN_BOOST_RATIO, MIN_BOOST_RATIO, MIN_BOOST_RATIO)
                    setRatioMax(MAX_BOOST_RATIO, MAX_BOOST_RATIO, MAX_BOOST_RATIO)
                    setGamma(1f, 1f, 1f)
                    setEpsilonSdr(EPSILON, EPSILON, EPSILON)
                    setEpsilonHdr(EPSILON, EPSILON, EPSILON)
                    setMinDisplayRatioForHdrTransition(1f)
                    setDisplayRatioForFullHdr(MAX_BOOST_RATIO)
                }
                workingSdr = if (sdrBitmap.isMutable) {
                    sdrBitmap
                } else {
                    sdrBitmap.copy(Bitmap.Config.ARGB_8888, true)
                }
                workingSdr.setGainmap(gainmap)

                val baos = ByteArrayOutputStream(128 * 1024)
                val ok = workingSdr.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                if (!ok) {
                    throw IllegalStateException("Android Ultra HDR JPEG encoder returned false.")
                }
                return baos.toByteArray()
            } finally {
                if (workingSdr != null && workingSdr !== sdrBitmap) {
                    runCatching { workingSdr.recycle() }
                }
                runCatching { gainBitmap.recycle() }
            }
        }
    }
}
