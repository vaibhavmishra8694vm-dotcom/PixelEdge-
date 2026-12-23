package com.example.core.imaging

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 100% offline, deterministic Smart Sky & Upper-Horizon Scene-Zone segmentation engine.
 *
 * Uses perceptual OKLab sky tonal/chromatic priors (blue sky, overcast/hazy cloud deck, and warm
 * sunset/golden-hour horizons), top-band seed clustering, 4-sweep edge-barrier propagation from
 * upper sky seeds, and joint bilateral edge-preserving refinement so mountain peaks, trees,
 * buildings, and foreground silhouettes are cleanly excluded with zero network permissions.
 */
object SkyZoneSegmentationEngine {

    const val DEFAULT_ANALYSIS_LONG_EDGE = SubjectSegmentationEngine.DEFAULT_ANALYSIS_LONG_EDGE
    const val FALLBACK_GRID_SIZE = SubjectSegmentationEngine.FALLBACK_GRID_SIZE

    fun segmentSkyBitmap(
        bitmap: Bitmap?,
        analysisMaxDim: Int = DEFAULT_ANALYSIS_LONG_EDGE
    ): SubjectSegmentationResult {
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return buildSkyFallbackResult()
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
                if (readBitmap.isRecycled) return buildSkyFallbackResult()
                val w = readBitmap.width
                val h = readBitmap.height
                val pixels = IntArray(w * h)
                readBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                segmentSkyRgbPixels(pixels, w, h, analysisMaxDim = maxEdge)
            } finally {
                if (scaledBitmap != null && scaledBitmap !== bitmap && !scaledBitmap.isRecycled) {
                    scaledBitmap.recycle()
                }
            }
        } catch (_: Throwable) {
            buildSkyFallbackResult()
        }
    }

    /**
     * Pure-Kotlin deterministic sky / upper-horizon zone segmentation directly testable on JVM.
     */
    fun segmentSkyRgbPixels(
        argbPixels: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        analysisMaxDim: Int = DEFAULT_ANALYSIS_LONG_EDGE
    ): SubjectSegmentationResult {
        if (srcWidth <= 0 || srcHeight <= 0 || argbPixels.size < srcWidth * srcHeight) {
            return buildSkyFallbackResult()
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
            pixels = SubjectSegmentationEngine.downsampleArgbBilinear(argbPixels, srcWidth, srcHeight, gw, gh)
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
            return buildSkyFallbackResult(
                width = gw.coerceIn(16, FALLBACK_GRID_SIZE),
                height = gh.coerceIn(16, FALLBACK_GRID_SIZE)
            )
        }

        val grad = computeLocalLuminanceGradient(okL, gw, gh)
        val skyColorPrior = FloatArray(count)
        var topStripSkySum = 0f
        var bottomStripSkySum = 0f
        val topBandRows = max(2, (gh * 0.36f).roundToInt())
        val bottomBandStart = (gh * 0.68f).roundToInt().coerceIn(0, gh - 1)
        var topSeedCandidates = 0

        for (y in 0 until gh) {
            val v = (y + 0.5f) / gh.toFloat()
            val verticalPrior = (1f - (v / 0.85f).coerceIn(0f, 1f)).let { 0.25f + 0.75f * it * it }
            val rowOff = y * gw
            for (x in 0 until gw) {
                val i = rowOff + x
                val l = okL[i]
                val a = okA[i]
                val b = okB[i]
                val g = grad[i]
                val chroma = hypot(a, b)
                val smoothScore = (1f - (g / 0.14f)).coerceIn(0f, 1f)

                // Daylight blue sky in OKLab (negative B, low-to-moderate |A|, mid/high L)
                val blueAffinity = (((-b - 0.005f) / 0.12f).coerceIn(0f, 1f)) *
                    (1f - (abs(a) / 0.11f).coerceIn(0f, 1f)) *
                    ((l - 0.28f) / 0.35f).coerceIn(0f, 1f)

                // Overcast / misty bright sky (bright L, low chroma, smooth gradient)
                val overcastAffinity = ((l - 0.55f) / 0.30f).coerceIn(0f, 1f) *
                    (1f - (chroma / 0.08f).coerceIn(0f, 1f)) *
                    smoothScore

                // Golden-hour / sunset sky (warm amber/magenta hue in upper horizon, smooth)
                val sunsetAffinity = (((b + a * 0.6f) - 0.015f) / 0.14f).coerceIn(0f, 1f) *
                    ((l - 0.42f) / 0.35f).coerceIn(0f, 1f) *
                    smoothScore *
                    (if (v < 0.62f) 1f else 0.45f)

                val tonalSky = max(blueAffinity, max(overcastAffinity * 0.92f, sunsetAffinity * 0.88f))
                val lumaGate = ((l - 0.24f) / 0.22f).coerceIn(0f, 1f)
                val score = (tonalSky * lumaGate * (0.45f + 0.55f * smoothScore) * (0.40f + 0.60f * verticalPrior))
                    .coerceIn(0f, 1f)
                skyColorPrior[i] = score

                if (y < topBandRows) {
                    topStripSkySum += score
                    if (score >= 0.34f && g < 0.09f) {
                        topSeedCandidates++
                    }
                } else if (y >= bottomBandStart) {
                    bottomStripSkySum += score
                }
            }
        }

        val topArea = (topBandRows * gw).coerceAtLeast(1).toFloat()
        val bottomArea = ((gh - bottomBandStart) * gw).coerceAtLeast(1).toFloat()
        val topMean = topStripSkySum / topArea
        val bottomMean = bottomStripSkySum / bottomArea
        val topSeedFraction = topSeedCandidates / topArea

        // Guard: if the upper region contains no credible sky seeds or is dominated by foreground
        if (topSeedFraction < 0.045f || topMean < 0.16f || (topMean < bottomMean * 0.72f && topMean < 0.32f)) {
            return buildSkyFallbackResult(width = gw, height = gh)
        }

        val isSeed = BooleanArray(count)
        val prototypes = ArrayList<SkyLabProto>(6)
        for (y in 0 until topBandRows) {
            val rowOff = y * gw
            for (x in 0 until gw) {
                val i = rowOff + x
                if (skyColorPrior[i] >= 0.34f && grad[i] < 0.09f) {
                    isSeed[i] = true
                    if (prototypes.size < 6) {
                        val l = okL[i]
                        val a = okA[i]
                        val b = okB[i]
                        val distinct = prototypes.none { p ->
                            hypot(l - p.l, hypot(a - p.a, b - p.b)) < 0.085f
                        }
                        if (distinct) {
                            prototypes.add(SkyLabProto(l, a, b))
                        }
                    }
                }
            }
        }
        if (prototypes.isEmpty()) {
            return buildSkyFallbackResult(width = gw, height = gh)
        }

        val barrier = computeSkyBarrierDistance(okL, okA, okB, grad, isSeed, gw, gh)
        val rawSky = FloatArray(count)
        for (y in 0 until gh) {
            val v = (y + 0.5f) / gh.toFloat()
            val horizonEnvelope = MaskEngine.cosineFalloff(((v - 0.50f) / 0.42f).coerceIn(0f, 1f))
            val rowOff = y * gw
            for (x in 0 until gw) {
                val i = rowOff + x
                var minProtoDist = Float.POSITIVE_INFINITY
                val l = okL[i]
                val a = okA[i]
                val b = okB[i]
                for (p in prototypes) {
                    val dl = l - p.l
                    val da = a - p.a
                    val db = b - p.b
                    val d = sqrt(0.75f * dl * dl + 1.45f * (da * da + db * db))
                    if (d < minProtoDist) minProtoDist = d
                }
                val protoAffinity = exp(-(minProtoDist * minProtoDist) / (2f * 0.14f * 0.14f))
                val connectivity = exp(-barrier[i] / 0.16f)
                val smoothScore = (1f - (grad[i] / 0.16f)).coerceIn(0f, 1f)
                val combined = (
                    connectivity * 0.48f +
                        protoAffinity * 0.32f +
                        skyColorPrior[i] * 0.14f +
                        smoothScore * 0.06f
                    ) * (0.28f + 0.72f * horizonEnvelope)
                rawSky[i] = if (combined.isFinite()) combined.coerceIn(0f, 1f) else 0f
            }
        }

        val smooth1 = SubjectSegmentationEngine.jointBilateralSmooth(rawSky, okL, okA, okB, gw, gh)
        val smooth2 = SubjectSegmentationEngine.jointBilateralSmooth(smooth1, okL, okA, okB, gw, gh)

        val (thresh, sep) = computeAdaptiveThreshold(smooth2)
        val lowCut = (thresh - 0.11f).coerceIn(0.18f, 0.72f)
        val highCut = max(thresh + 0.11f, lowCut + 0.08f).coerceIn(0.28f, 0.92f)
        val invSpan = 1f / (highCut - lowCut).coerceAtLeast(0.04f)

        val rawAlpha = FloatArray(count)
        for (i in 0 until count) {
            val s = ((smooth2[i] - lowCut) * invSpan).coerceIn(0f, 1f)
            val matte = s * s * (3f - 2f * s)
            rawAlpha[i] = if (matte.isFinite()) matte else 0f
        }

        val alphaGrid = filterTopConnectedSkyComponents(
            alphaGrid = rawAlpha,
            w = gw,
            h = gh,
            activeThreshold = 0.15f,
            minComponentFraction = MIN_SKY_COMPONENT_AREA_FRACTION
        )
        var skyAreaSum = 0f
        for (v in alphaGrid) {
            skyAreaSum += v
        }

        val skyRatio = skyAreaSum / count.toFloat()
        if (!skyRatio.isFinite() || skyRatio < 0.025f || skyRatio > 0.94f) {
            return buildSkyFallbackResult(width = gw, height = gh)
        }

        val confidence = ((sep * 1.45f + min(skyRatio, 1f - skyRatio) * 1.6f + topSeedFraction * 0.45f) * 0.62f)
            .coerceIn(0.28f, 0.98f)
        return SubjectSegmentationResult(
            width = gw,
            height = gh,
            alphaGrid = alphaGrid,
            alphaB64 = SubjectSegmentationEngine.encodeAlphaB64(alphaGrid),
            confidence = confidence,
            isFallback = false
        )
    }

    private const val MIN_SKY_COMPONENT_AREA_FRACTION = 0.02f

    /**
     * Keeps only 4-connected sky regions that touch the top image border (rows 0..1) and cover
     * at least [minComponentFraction] of the analysis grid. Disconnected bright windows, lamps,
     * and small flecks are zeroed out cleanly.
     */
    internal fun filterTopConnectedSkyComponents(
        alphaGrid: FloatArray,
        w: Int,
        h: Int,
        activeThreshold: Float = 0.15f,
        minComponentFraction: Float = MIN_SKY_COMPONENT_AREA_FRACTION
    ): FloatArray {
        val count = w * h
        if (count == 0) return alphaGrid
        val minArea = max(4, (count * minComponentFraction).roundToInt())
        val visited = BooleanArray(count)
        val keep = BooleanArray(count)
        val queue = IntArray(count)
        val component = IntArray(count)

        for (start in 0 until count) {
            if (visited[start] || alphaGrid[start] < activeThreshold) continue
            var qHead = 0
            var qTail = 0
            var compLen = 0
            var touchesTop = false

            visited[start] = true
            queue[qTail++] = start
            while (qHead < qTail) {
                val cur = queue[qHead++]
                component[compLen++] = cur
                val cy = cur / w
                val cx = cur % w
                if (cy <= 1) touchesTop = true

                if (cx > 0) {
                    val nb = cur - 1
                    if (!visited[nb] && alphaGrid[nb] >= activeThreshold) {
                        visited[nb] = true
                        queue[qTail++] = nb
                    }
                }
                if (cx + 1 < w) {
                    val nb = cur + 1
                    if (!visited[nb] && alphaGrid[nb] >= activeThreshold) {
                        visited[nb] = true
                        queue[qTail++] = nb
                    }
                }
                if (cy > 0) {
                    val nb = cur - w
                    if (!visited[nb] && alphaGrid[nb] >= activeThreshold) {
                        visited[nb] = true
                        queue[qTail++] = nb
                    }
                }
                if (cy + 1 < h) {
                    val nb = cur + w
                    if (!visited[nb] && alphaGrid[nb] >= activeThreshold) {
                        visited[nb] = true
                        queue[qTail++] = nb
                    }
                }
            }

            if (touchesTop && compLen >= minArea) {
                for (k in 0 until compLen) {
                    keep[component[k]] = true
                }
            }
        }

        // Preserve 1-pixel soft feather fringe directly adjacent to kept sky components.
        val filtered = FloatArray(count)
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val i = rowOff + x
                val a = alphaGrid[i]
                if (a <= 0f) continue
                if (keep[i]) {
                    filtered[i] = a
                } else if (a < activeThreshold) {
                    val hasKeptNeighbor =
                        (x > 0 && keep[i - 1]) ||
                            (x + 1 < w && keep[i + 1]) ||
                            (y > 0 && keep[i - w]) ||
                            (y + 1 < h && keep[i + w])
                    if (hasKeptNeighbor) filtered[i] = a
                }
            }
        }
        return filtered
    }

    /**
     * Deterministic, zero-NaN upper-horizon soft gradient fallback used when a scene has no clear
     * sky region (e.g., indoor portraits, macro close-ups, or blank/invalid bitmaps).
     */
    fun buildSkyFallbackResult(
        width: Int = FALLBACK_GRID_SIZE,
        height: Int = FALLBACK_GRID_SIZE
    ): SubjectSegmentationResult {
        val w = width.coerceIn(8, 256)
        val h = height.coerceIn(8, 256)
        val grid = FloatArray(w * h)
        for (y in 0 until h) {
            val v = (y + 0.5f) / h.toFloat()
            val t = ((v - 0.16f) / 0.42f).coerceIn(0f, 1f)
            val weight = MaskEngine.cosineFalloff(t)
            val rowOff = y * w
            for (x in 0 until w) {
                grid[rowOff + x] = weight
            }
        }
        return SubjectSegmentationResult(
            width = w,
            height = h,
            alphaGrid = grid,
            alphaB64 = SubjectSegmentationEngine.encodeAlphaB64(grid),
            confidence = 0.24f,
            isFallback = true
        )
    }

    private data class SkyLabProto(val l: Float, val a: Float, val b: Float)

    private fun computeLocalLuminanceGradient(okL: FloatArray, w: Int, h: Int): FloatArray {
        val grad = FloatArray(w * h)
        for (y in 0 until h) {
            val ym = (y - 1).coerceAtLeast(0)
            val yp = (y + 1).coerceAtMost(h - 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val xm = (x - 1).coerceAtLeast(0)
                val xp = (x + 1).coerceAtMost(w - 1)
                val gx = okL[rowOff + xp] - okL[rowOff + xm]
                val gy = okL[yp * w + x] - okL[ym * w + x]
                grad[rowOff + x] = hypot(gx, gy)
            }
        }
        return grad
    }

    private fun computeSkyBarrierDistance(
        okL: FloatArray,
        okA: FloatArray,
        okB: FloatArray,
        grad: FloatArray,
        isSeed: BooleanArray,
        w: Int,
        h: Int
    ): FloatArray {
        val count = w * h
        val dist = FloatArray(count) { i -> if (isSeed[i]) 0f else 1e6f }

        fun relax(cur: Int, nbr: Int) {
            val nd = dist[nbr]
            if (!nd.isFinite() || nd >= 1e5f) return
            val dl = okL[cur] - okL[nbr]
            val da = okA[cur] - okA[nbr]
            val db = okB[cur] - okB[nbr]
            val gCur = if (grad[cur].isFinite()) grad[cur] else 0f
            val edgeSq = 0.85f * dl * dl + 1.50f * (da * da + db * db)
            val edgeStep = sqrt(if (edgeSq.isFinite() && edgeSq >= 0f) edgeSq else 0f) + gCur * 0.55f
            val candidate = max(nd, edgeStep * 1.15f) + edgeStep * 0.18f
            if (candidate.isFinite() && candidate < dist[cur]) {
                dist[cur] = candidate
            }
        }

        repeat(2) {
            for (y in 0 until h) {
                val r = y * w
                for (x in 0 until w) {
                    val i = r + x
                    if (x > 0) relax(i, i - 1)
                    if (y > 0) relax(i, i - w)
                }
            }
            for (y in h - 1 downTo 0) {
                val r = y * w
                for (x in w - 1 downTo 0) {
                    val i = r + x
                    if (x + 1 < w) relax(i, i + 1)
                    if (y + 1 < h) relax(i, i + w)
                }
            }
            for (y in 0 until h) {
                val r = y * w
                for (x in w - 1 downTo 0) {
                    val i = r + x
                    if (x + 1 < w) relax(i, i + 1)
                    if (y > 0) relax(i, i - w)
                }
            }
            for (y in h - 1 downTo 0) {
                val r = y * w
                for (x in 0 until w) {
                    val i = r + x
                    if (x > 0) relax(i, i - 1)
                    if (y + 1 < h) relax(i, i + w)
                }
            }
        }
        return dist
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
        val thresh = (bestBin / 63f).coerceIn(0.24f, 0.78f)
        val sep = (sqrt(max(bestVar, 0f)) / 32f).coerceIn(0f, 1f)
        return thresh to sep
    }
}
