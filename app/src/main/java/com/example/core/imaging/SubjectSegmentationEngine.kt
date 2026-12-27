package com.example.core.imaging

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Target semantic region for smart subject/background segmentation masks.
 */
enum class SubjectMaskTarget(val displayName: String, val shortBadge: String) {
    SUBJECT("Subject", "SUB"),
    BACKGROUND("Background", "BG"),
    SKY("Sky", "SKY");

    fun usesForegroundSubjectMatte(): Boolean = this != SKY

    companion object {
        fun fromName(raw: String?): SubjectMaskTarget =
            entries.firstOrNull { it.name == raw } ?: SUBJECT
    }
}

/**
 * Compact, resolution-independent segmentation matte produced by [SubjectSegmentationEngine].
 * [alphaGrid] always stores the foreground subject probability in `[0..1]` (`row-major`).
 */
data class SubjectSegmentationResult(
    val width: Int,
    val height: Int,
    val alphaGrid: FloatArray,
    val alphaB64: String,
    val confidence: Float,
    val isFallback: Boolean,
    val engineLabel: String = "",
    val usedMlModel: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SubjectSegmentationResult) return false
        return width == other.width &&
            height == other.height &&
            alphaB64 == other.alphaB64 &&
            confidence == other.confidence &&
            isFallback == other.isFallback &&
            engineLabel == other.engineLabel &&
            usedMlModel == other.usedMlModel &&
            alphaGrid.contentEquals(other.alphaGrid)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + alphaGrid.contentHashCode()
        result = 31 * result + alphaB64.hashCode()
        result = 31 * result + confidence.hashCode()
        result = 31 * result + isFallback.hashCode()
        result = 31 * result + engineLabel.hashCode()
        result = 31 * result + usedMlModel.hashCode()
        return result
    }
}

/**
 * 100% offline, deterministic Foreground Subject vs. Background segmentation engine.
 *
 * Uses perceptual OKLab border prototype clustering, 4-sweep Minimum Barrier Geodesic Distance
 * from frame boundaries, focus sharpness energy, and joint bilateral edge-preserving smoothing
 * on a downscaled analysis raster (~128px long edge) so even 50MP photos segment smoothly in a few
 * milliseconds with zero network permissions and tiny `.pxe` recipe footprints.
 */
object SubjectSegmentationEngine {

    const val DEFAULT_ANALYSIS_LONG_EDGE = 128
    const val FALLBACK_GRID_SIZE = 64

    fun segmentBitmap(
        bitmap: Bitmap?,
        analysisMaxDim: Int = DEFAULT_ANALYSIS_LONG_EDGE
    ): SubjectSegmentationResult {
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return buildFallbackResult()
        }
        return try {
            val srcW = bitmap.width
            val srcH = bitmap.height
            val maxEdge = analysisMaxDim.coerceIn(32, 256)
            val longEdge = max(srcW, srcH)
            val (targetW, targetH) = if (longEdge > maxEdge) {
                val scale = maxEdge.toFloat() / longEdge.toFloat()
                (srcW * scale).roundToInt().coerceAtLeast(8) to
                    (srcH * scale).roundToInt().coerceAtLeast(8)
            } else {
                srcW.coerceAtLeast(8) to srcH.coerceAtLeast(8)
            }

            var scaledBitmap: Bitmap? = null
            val readBitmap = if (targetW != srcW || targetH != srcH) {
                scaledBitmap = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
                scaledBitmap
            } else {
                bitmap
            }

            try {
                val w = readBitmap.width
                val h = readBitmap.height
                val pixelCount = w.toLong() * h.toLong()
                if (w <= 0 || h <= 0 || pixelCount > Int.MAX_VALUE.toLong()) {
                    return buildFallbackResult()
                }
                val pixels = IntArray(pixelCount.toInt())
                readBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                segmentRgbPixels(pixels, w, h, analysisMaxDim = maxEdge)
            } finally {
                if (scaledBitmap != null && scaledBitmap !== bitmap && !scaledBitmap.isRecycled) {
                    scaledBitmap.recycle()
                }
            }
        } catch (_: Throwable) {
            buildFallbackResult()
        }
    }

    /**
     * Pure-Kotlin deterministic segmentation entry point directly testable on the JVM without
     * Android graphics dependencies.
     */
    fun segmentRgbPixels(
        argbPixels: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        analysisMaxDim: Int = DEFAULT_ANALYSIS_LONG_EDGE
    ): SubjectSegmentationResult {
        if (srcWidth <= 0 || srcHeight <= 0 || srcWidth.toLong() * srcHeight.toLong() > argbPixels.size.toLong()) {
            return buildFallbackResult()
        }

        val maxDim = analysisMaxDim.coerceIn(24, 256)
        val longEdge = max(srcWidth, srcHeight)
        val gw: Int
        val gh: Int
        val pixels: IntArray
        if (longEdge > maxDim || srcWidth < 8 || srcHeight < 8) {
            val scale = maxDim.toFloat() / longEdge.coerceAtLeast(1).toFloat()
            gw = (srcWidth * scale).roundToInt().coerceIn(8, maxDim)
            gh = (srcHeight * scale).roundToInt().coerceIn(8, maxDim)
            pixels = downsampleArgbBilinear(argbPixels, srcWidth, srcHeight, gw, gh)
        } else {
            gw = srcWidth
            gh = srcHeight
            pixels = argbPixels
        }

        val count = gw * gh
        val okL = FloatArray(count)
        val okA = FloatArray(count)
        val okB = FloatArray(count)
        var minL = Float.POSITIVE_INFINITY
        var maxL = Float.NEGATIVE_INFINITY
        var minA = Float.POSITIVE_INFINITY
        var maxA = Float.NEGATIVE_INFINITY
        var minB = Float.POSITIVE_INFINITY
        var maxB = Float.NEGATIVE_INFINITY

        for (i in 0 until count) {
            val argb = pixels[i]
            val r = MaskEngine.srgbChannelToLinear(((argb ushr 16) and 0xFF) / 255f)
            val g = MaskEngine.srgbChannelToLinear(((argb ushr 8) and 0xFF) / 255f)
            val b = MaskEngine.srgbChannelToLinear((argb and 0xFF) / 255f)
            val (l, a, cb) = MaskEngine.linearRgbToOkLab(r, g, b)
            okL[i] = l
            okA[i] = a
            okB[i] = cb
            if (l < minL) minL = l
            if (l > maxL) maxL = l
            if (a < minA) minA = a
            if (a > maxA) maxA = a
            if (cb < minB) minB = cb
            if (cb > maxB) maxB = cb
        }

        val dynamicSpan = hypot(maxL - minL, hypot(maxA - minA, maxB - minB))
        if (!dynamicSpan.isFinite() || dynamicSpan < 0.035f) {
            return buildFallbackResult(width = gw.coerceIn(16, FALLBACK_GRID_SIZE), height = gh.coerceIn(16, FALLBACK_GRID_SIZE))
        }

        // 1. Border background prototypes in perceptual OKLab
        val prototypes = extractBorderPrototypes(okL, okA, okB, gw, gh, maxClusters = 8)
        val borderContrast = FloatArray(count)
        var maxBorderDist = 1e-4f
        for (i in 0 until count) {
            val l = okL[i]
            val a = okA[i]
            val b = okB[i]
            var best = Float.POSITIVE_INFINITY
            for (p in prototypes) {
                val dl = l - p.l
                val da = a - p.a
                val db = b - p.b
                val d = sqrt(0.55f * dl * dl + 1.35f * (da * da + db * db))
                if (d < best) best = d
            }
            borderContrast[i] = best
            if (best > maxBorderDist) maxBorderDist = best
        }

        // 2. Minimum Barrier Geodesic Distance from image perimeter
        val mbd = computeMinimumBarrierDistance(okL, okA, okB, gw, gh)
        var maxMbd = 1e-4f
        for (i in 0 until count) {
            if (mbd[i] > maxMbd) maxMbd = mbd[i]
        }

        // 3. Local focus / gradient energy (subjects tend to carry crisp edges vs bokeh/sky)
        val focusEnergy = computeLocalFocusEnergy(okL, gw, gh)
        var maxFocus = 1e-4f
        for (i in 0 until count) {
            if (focusEnergy[i] > maxFocus) maxFocus = focusEnergy[i]
        }

        // 4. Fuse cues + gentle center prior
        val rawSalience = FloatArray(count)
        for (y in 0 until gh) {
            val ny = (y + 0.5f) / gh.toFloat() - 0.5f
            val rowOff = y * gw
            for (x in 0 until gw) {
                val nx = (x + 0.5f) / gw.toFloat() - 0.5f
                val idx = rowOff + x
                val mbdNorm = (mbd[idx] / maxMbd).coerceIn(0f, 1f)
                val borderNorm = (borderContrast[idx] / maxBorderDist).coerceIn(0f, 1f)
                val focusNorm = (focusEnergy[idx] / maxFocus).coerceIn(0f, 1f)
                val centerPrior = exp(-(nx * nx / 0.14f + ny * ny / 0.18f))

                val combined = mbdNorm * 0.52f +
                    borderNorm * 0.28f +
                    focusNorm * 0.10f +
                    centerPrior * 0.10f
                rawSalience[idx] = combined.coerceIn(0f, 1f)
            }
        }

        // 5. Edge-preserving joint bilateral smoothing (2 passes) guided by OKLab colors
        val smooth1 = jointBilateralSmooth(rawSalience, okL, okA, okB, gw, gh)
        val smooth2 = jointBilateralSmooth(smooth1, okL, okA, okB, gw, gh)

        // 6. Adaptive thresholding & soft matte shaping around foreground/background boundary
        val (otsuThresh, separation) = computeAdaptiveThreshold(smooth2)
        val lowCut = (otsuThresh - 0.14f).coerceIn(0.05f, 0.80f)
        val highCut = max(otsuThresh + 0.14f, lowCut + 0.08f).coerceIn(0.15f, 0.96f)
        val invSpan = 1f / (highCut - lowCut).coerceAtLeast(0.04f)

        val alphaGrid = FloatArray(count)
        var fgAreaSum = 0f
        for (i in 0 until count) {
            val t = ((smooth2[i] - lowCut) * invSpan).coerceIn(0f, 1f)
            val s = t * t * (3f - 2f * t)
            alphaGrid[i] = s
            fgAreaSum += s
        }

        val fgRatio = fgAreaSum / count.toFloat()
        if (!fgRatio.isFinite() || fgRatio < 0.015f || fgRatio > 0.96f) {
            return buildFallbackResult(width = gw, height = gh)
        }

        val confidence = ((separation * 1.4f + min(fgRatio, 1f - fgRatio) * 1.8f) * 0.65f)
            .coerceIn(0.25f, 0.98f)
        val b64 = encodeAlphaB64(alphaGrid)

        return SubjectSegmentationResult(
            width = gw,
            height = gh,
            alphaGrid = alphaGrid,
            alphaB64 = b64,
            confidence = confidence,
            isFallback = false
        )
    }

    /**
     * Graceful deterministic soft center elliptical fallback when segmentation cannot isolate a
     * distinct foreground/background (e.g., uniform wall, null bitmap, or corrupted recipe).
     */
    fun buildFallbackResult(
        width: Int = FALLBACK_GRID_SIZE,
        height: Int = FALLBACK_GRID_SIZE
    ): SubjectSegmentationResult {
        val w = width.coerceIn(8, 256)
        val h = height.coerceIn(8, 256)
        val grid = FloatArray(w * h)
        for (y in 0 until h) {
            val v = (y + 0.5f) / h.toFloat()
            val dy = (v - 0.48f) / 0.36f
            val rowOff = y * w
            for (x in 0 until w) {
                val u = (x + 0.5f) / w.toFloat()
                val dx = (u - 0.50f) / 0.32f
                val dist = hypot(dx, dy)
                val t = ((dist - 0.35f) / 0.65f).coerceIn(0f, 1f)
                grid[rowOff + x] = MaskEngine.cosineFalloff(t)
            }
        }
        return SubjectSegmentationResult(
            width = w,
            height = h,
            alphaGrid = grid,
            alphaB64 = encodeAlphaB64(grid),
            confidence = 0.25f,
            isFallback = true
        )
    }

    /**
     * Evaluates an alpha grid at continuous normalized UV `(u, v)` using bilinear interpolation
     * with clamped edge semantics, guaranteeing zero seams across tile boundaries.
     */
    fun sampleAtUv(
        alphaGrid: FloatArray,
        gridWidth: Int,
        gridHeight: Int,
        u: Float,
        v: Float
    ): Float {
        if (gridWidth <= 0 || gridHeight <= 0 || alphaGrid.size.toLong() < gridWidth.toLong() * gridHeight.toLong()) return 0f
        val cu = if (u.isFinite()) u.coerceIn(0f, 1f) else 0.5f
        val cv = if (v.isFinite()) v.coerceIn(0f, 1f) else 0.5f
        val gx = (cu * gridWidth - 0.5f).coerceIn(0f, (gridWidth - 1).toFloat())
        val gy = (cv * gridHeight - 0.5f).coerceIn(0f, (gridHeight - 1).toFloat())
        val x0 = floor(gx).toInt().coerceIn(0, gridWidth - 1)
        val y0 = floor(gy).toInt().coerceIn(0, gridHeight - 1)
        val x1 = (x0 + 1).coerceAtMost(gridWidth - 1)
        val y1 = (y0 + 1).coerceAtMost(gridHeight - 1)
        val fx = gx - x0
        val fy = gy - y0

        val a00 = alphaGrid[y0 * gridWidth + x0].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val a10 = alphaGrid[y0 * gridWidth + x1].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val a01 = alphaGrid[y1 * gridWidth + x0].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val a11 = alphaGrid[y1 * gridWidth + x1].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }

        val top = a00 + (a10 - a00) * fx
        val bot = a01 + (a11 - a01) * fx
        val sampled = top + (bot - top) * fy
        return if (sampled.isFinite()) sampled.coerceIn(0f, 1f) else 0f
    }

    /**
     * Samples the global foreground matte across an arbitrary normalized tile window
     * `[uvLeft..uvLeft+uvWidth, uvTop..uvTop+uvHeight]` at pixel centers for GPU texture upload.
     */
    fun sampleTileAlphaGrid(
        alphaGrid: FloatArray,
        gridWidth: Int,
        gridHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): FloatArray {
        if (targetWidth <= 0 || targetHeight <= 0) return FloatArray(0)
        val outPixels = targetWidth.toLong() * targetHeight.toLong()
        if (outPixels > Int.MAX_VALUE.toLong()) return FloatArray(0)
        val w = targetWidth
        val h = targetHeight
        val out = FloatArray(outPixels.toInt())
        if (gridWidth <= 0 || gridHeight <= 0 || alphaGrid.size.toLong() < gridWidth.toLong() * gridHeight.toLong()) return out
        val safeW = uvWidth.coerceAtLeast(1e-5f)
        val safeH = uvHeight.coerceAtLeast(1e-5f)
        for (py in 0 until h) {
            val v = uvTop + ((py + 0.5f) / h.toFloat()) * safeH
            val rowOff = py * w
            for (px in 0 until w) {
                val u = uvLeft + ((px + 0.5f) / w.toFloat()) * safeW
                out[rowOff + px] = sampleAtUv(alphaGrid, gridWidth, gridHeight, u, v)
            }
        }
        return out
    }

    fun encodeAlphaB64(alphaGrid: FloatArray): String {
        if (alphaGrid.isEmpty()) return ""
        val quantized = ByteArray(alphaGrid.size)
        for (i in alphaGrid.indices) {
            val v = alphaGrid[i]
            val byteVal = if (v.isFinite()) (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255) else 0
            quantized[i] = byteVal.toByte()
        }
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        return try {
            deflater.setInput(quantized)
            deflater.finish()
            val baos = ByteArrayOutputStream(quantized.size / 2 + 32)
            val buf = ByteArray(512)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n <= 0) break
                baos.write(buf, 0, n)
            }
            Base64.getEncoder().encodeToString(baos.toByteArray())
        } finally {
            deflater.end()
        }
    }

    fun decodeAlphaB64(alphaB64: String, width: Int, height: Int): FloatArray? {
        if (alphaB64.isBlank() || width <= 0 || height <= 0) return null
        val expectedCountLong = width.toLong() * height.toLong()
        if (expectedCountLong <= 0L || expectedCountLong > 262_144L) return null
        val expectedCount = expectedCountLong.toInt()
        val inflater = Inflater()
        return try {
            val compressed = Base64.getDecoder().decode(alphaB64)
            inflater.setInput(compressed)
            val raw = ByteArray(expectedCount)
            var total = 0
            while (!inflater.finished() && total < expectedCount) {
                val read = inflater.inflate(raw, total, expectedCount - total)
                if (read <= 0) break
                total += read
            }
            if (total != expectedCount) return null
            FloatArray(expectedCount) { i -> (raw[i].toInt() and 0xFF) / 255f }
        } catch (_: Throwable) {
            null
        } finally {
            inflater.end()
        }
    }

    private data class LabProto(val l: Float, val a: Float, val b: Float)

    private fun extractBorderPrototypes(
        okL: FloatArray,
        okA: FloatArray,
        okB: FloatArray,
        w: Int,
        h: Int,
        maxClusters: Int
    ): List<LabProto> {
        val samples = ArrayList<LabProto>(w * 4 + h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < 2 || x >= w - 2 || y < 2 || y >= h - 2) {
                    val idx = y * w + x
                    samples.add(LabProto(okL[idx], okA[idx], okB[idx]))
                }
            }
        }
        if (samples.isEmpty()) return listOf(LabProto(okL[0], okA[0], okB[0]))

        val protos = ArrayList<LabProto>(maxClusters)
        protos.add(samples.first())
        val mergeDist = 0.11f
        for (s in samples) {
            var nearest = Float.POSITIVE_INFINITY
            for (p in protos) {
                val d = hypot(s.l - p.l, hypot(s.a - p.a, s.b - p.b))
                if (d < nearest) nearest = d
            }
            if (nearest > mergeDist) {
                protos.add(s)
                if (protos.size >= maxClusters) break
            }
        }
        return protos
    }

    private fun computeMinimumBarrierDistance(
        okL: FloatArray,
        okA: FloatArray,
        okB: FloatArray,
        w: Int,
        h: Int
    ): FloatArray {
        val count = w * h
        val minL = FloatArray(count)
        val maxL = FloatArray(count)
        val minA = FloatArray(count)
        val maxA = FloatArray(count)
        val minB = FloatArray(count)
        val maxB = FloatArray(count)
        val dist = FloatArray(count)

        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val i = rowOff + x
                minL[i] = okL[i]
                maxL[i] = okL[i]
                minA[i] = okA[i]
                maxA[i] = okA[i]
                minB[i] = okB[i]
                maxB[i] = okB[i]
                val isBorder = x == 0 || y == 0 || x == w - 1 || y == h - 1
                dist[i] = if (isBorder) 0f else 1e6f
            }
        }

        fun relax(cur: Int, nbr: Int) {
            if (dist[nbr] >= 1e5f) return
            val nMinL = min(minL[nbr], okL[cur])
            val nMaxL = max(maxL[nbr], okL[cur])
            val nMinA = min(minA[nbr], okA[cur])
            val nMaxA = max(maxA[nbr], okA[cur])
            val nMinB = min(minB[nbr], okB[cur])
            val nMaxB = max(maxB[nbr], okB[cur])
            val dL = nMaxL - nMinL
            val dA = nMaxA - nMinA
            val dB = nMaxB - nMinB
            val barrier = sqrt(0.55f * dL * dL + 1.35f * (dA * dA + dB * dB))
            if (barrier < dist[cur]) {
                dist[cur] = barrier
                minL[cur] = nMinL
                maxL[cur] = nMaxL
                minA[cur] = nMinA
                maxA[cur] = nMaxA
                minB[cur] = nMinB
                maxB[cur] = nMaxB
            }
        }

        repeat(2) {
            for (y in 1 until h - 1) {
                val r = y * w
                for (x in 1 until w - 1) {
                    val i = r + x
                    relax(i, i - 1)
                    relax(i, i - w)
                }
            }
            for (y in h - 2 downTo 1) {
                val r = y * w
                for (x in w - 2 downTo 1) {
                    val i = r + x
                    relax(i, i + 1)
                    relax(i, i + w)
                }
            }
            for (y in 1 until h - 1) {
                val r = y * w
                for (x in w - 2 downTo 1) {
                    val i = r + x
                    relax(i, i + 1)
                    relax(i, i - w)
                }
            }
            for (y in h - 2 downTo 1) {
                val r = y * w
                for (x in 1 until w - 1) {
                    val i = r + x
                    relax(i, i - 1)
                    relax(i, i + w)
                }
            }
        }
        return dist
    }

    private fun computeLocalFocusEnergy(okL: FloatArray, w: Int, h: Int): FloatArray {
        val raw = FloatArray(w * h)
        for (y in 1 until h - 1) {
            val r = y * w
            for (x in 1 until w - 1) {
                val i = r + x
                val gx = okL[i + 1] - okL[i - 1]
                val gy = okL[i + w] - okL[i - w]
                raw[i] = hypot(gx, gy)
            }
        }
        val blurred = FloatArray(w * h)
        val radius = 3
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) {
                var sum = 0f
                var cnt = 0
                val y0 = (y - radius).coerceAtLeast(0)
                val y1 = (y + radius).coerceAtMost(h - 1)
                val x0 = (x - radius).coerceAtLeast(0)
                val x1 = (x + radius).coerceAtMost(w - 1)
                for (yy in y0..y1) {
                    val rr = yy * w
                    for (xx in x0..x1) {
                        sum += raw[rr + xx]
                        cnt++
                    }
                }
                blurred[r + x] = sum / cnt.coerceAtLeast(1)
            }
        }
        return blurred
    }

    internal fun jointBilateralSmooth(
        src: FloatArray,
        okL: FloatArray,
        okA: FloatArray,
        okB: FloatArray,
        w: Int,
        h: Int
    ): FloatArray {
        val dst = FloatArray(w * h)
        val invColorVar = 1f / (2f * 0.085f * 0.085f)
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) {
                val cIdx = r + x
                val cL = if (okL[cIdx].isFinite()) okL[cIdx] else 0.5f
                val cA = if (okA[cIdx].isFinite()) okA[cIdx] else 0f
                val cB = if (okB[cIdx].isFinite()) okB[cIdx] else 0f
                val cSrc = if (src[cIdx].isFinite()) src[cIdx].coerceIn(0f, 1f) else 0f
                var wSum = 0f
                var vSum = 0f
                for (dy in -2..2) {
                    val yy = (y + dy).coerceIn(0, h - 1)
                    val rr = yy * w
                    for (dx in -2..2) {
                        val xx = (x + dx).coerceIn(0, w - 1)
                        val nIdx = rr + xx
                        val nL = if (okL[nIdx].isFinite()) okL[nIdx] else cL
                        val nA = if (okA[nIdx].isFinite()) okA[nIdx] else cA
                        val nB = if (okB[nIdx].isFinite()) okB[nIdx] else cB
                        val nSrc = if (src[nIdx].isFinite()) src[nIdx].coerceIn(0f, 1f) else cSrc
                        val dL = nL - cL
                        val dA = nA - cA
                        val dB = nB - cB
                        val colorDistSq = dL * dL + 1.4f * (dA * dA + dB * dB)
                        val spatial = 1f / (1f + (dx * dx + dy * dy) * 0.35f)
                        val weight = spatial * exp(-colorDistSq * invColorVar)
                        if (weight.isFinite()) {
                            vSum += nSrc * weight
                            wSum += weight
                        }
                    }
                }
                val filtered = if (wSum > 1e-6f) (vSum / wSum) else cSrc
                dst[cIdx] = if (filtered.isFinite()) filtered.coerceIn(0f, 1f) else cSrc
            }
        }
        return dst
    }

    private fun computeAdaptiveThreshold(values: FloatArray): Pair<Float, Float> {
        val bins = IntArray(64)
        for (v in values) {
            val b = (v.coerceIn(0f, 1f) * 63f).roundToInt().coerceIn(0, 63)
            bins[b]++
        }
        val total = values.size.coerceAtLeast(1).toFloat()
        var totalMean = 0f
        for (i in 0 until 64) {
            totalMean += i * (bins[i] / total)
        }
        var wBg = 0f
        var sumBg = 0f
        var bestVar = -1f
        var bestBin = 32
        for (i in 0 until 63) {
            val p = bins[i] / total
            wBg += p
            if (wBg <= 1e-5f) continue
            val wFg = 1f - wBg
            if (wFg <= 1e-5f) break
            sumBg += i * p
            val mBg = sumBg / wBg
            val mFg = (totalMean - sumBg) / wFg
            val between = wBg * wFg * (mBg - mFg) * (mBg - mFg)
            if (between > bestVar) {
                bestVar = between
                bestBin = i
            }
        }
        val thresh = (bestBin / 63f).coerceIn(0.22f, 0.78f)
        val sep = (sqrt(max(bestVar, 0f)) / 32f).coerceIn(0f, 1f)
        return thresh to sep
    }

    internal fun downsampleArgbBilinear(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ): IntArray {
        val out = IntArray(dstW * dstH)
        for (y in 0 until dstH) {
            val sy = ((y + 0.5f) / dstH.toFloat()) * srcH - 0.5f
            val y0 = floor(sy).toInt().coerceIn(0, srcH - 1)
            val y1 = (y0 + 1).coerceAtMost(srcH - 1)
            val fy = (sy - y0).coerceIn(0f, 1f)
            val rowOff = y * dstW
            for (x in 0 until dstW) {
                val sx = ((x + 0.5f) / dstW.toFloat()) * srcW - 0.5f
                val x0 = floor(sx).toInt().coerceIn(0, srcW - 1)
                val x1 = (x0 + 1).coerceAtMost(srcW - 1)
                val fx = (sx - x0).coerceIn(0f, 1f)

                val c00 = src[y0 * srcW + x0]
                val c10 = src[y0 * srcW + x1]
                val c01 = src[y1 * srcW + x0]
                val c11 = src[y1 * srcW + x1]

                val r = bilerpChannel(c00, c10, c01, c11, 16, fx, fy)
                val g = bilerpChannel(c00, c10, c01, c11, 8, fx, fy)
                val b = bilerpChannel(c00, c10, c01, c11, 0, fx, fy)
                out[rowOff + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    private fun bilerpChannel(
        c00: Int,
        c10: Int,
        c01: Int,
        c11: Int,
        shift: Int,
        fx: Float,
        fy: Float
    ): Int {
        val v00 = (c00 ushr shift) and 0xFF
        val v10 = (c10 ushr shift) and 0xFF
        val v01 = (c01 ushr shift) and 0xFF
        val v11 = (c11 ushr shift) and 0xFF
        val top = v00 + (v10 - v00) * fx
        val bot = v01 + (v11 - v01) * fx
        return (top + (bot - top) * fy + 0.5f).toInt().coerceIn(0, 255)
    }
}
