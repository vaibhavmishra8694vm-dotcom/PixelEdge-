package com.example.core.imaging

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Result of a Magic Wand flood-fill or global color-similarity selection.
 */
data class MagicWandResult(
    val width: Int,
    val height: Int,
    val alphaGrid: FloatArray,
    val alphaB64: String,
    val selectedFraction: Float
)

/**
 * Pure-Kotlin, resolution-independent engines for the Lasso, Shape, and Magic Wand mask tools.
 * All core geometry and flood-fill math runs identically on Android and local JVM unit tests.
 */
object SelectionMaskEngine {

    const val MAX_WAND_LONG_EDGE = 512
    const val MIN_LASSO_POINTS = 3
    const val MAX_LASSO_POINTS = 256

    // --- LASSO (Freehand / Polygon closed region) ---

    fun simplifyLassoPoints(
        rawPoints: List<MaskBrushPoint>,
        minSpacingUv: Float = 0.005f,
        maxPoints: Int = MAX_LASSO_POINTS
    ): List<MaskBrushPoint> {
        if (rawPoints.isEmpty()) return emptyList()
        val sanitized = rawPoints.map { it.sanitized() }
        if (sanitized.size <= 2) return sanitized

        val filtered = ArrayList<MaskBrushPoint>(min(sanitized.size, maxPoints))
        filtered.add(sanitized.first())
        val minSq = minSpacingUv.coerceAtLeast(0.001f).let { it * it }
        for (i in 1 until sanitized.lastIndex) {
            val prev = filtered.last()
            val cur = sanitized[i]
            val dx = cur.x - prev.x
            val dy = cur.y - prev.y
            if (dx * dx + dy * dy >= minSq) {
                filtered.add(cur)
            }
        }
        val last = sanitized.last()
        val first = filtered.first()
        val closeDx = last.x - first.x
        val closeDy = last.y - first.y
        if (filtered.last() != last && closeDx * closeDx + closeDy * closeDy >= minSq * 0.25f) {
            filtered.add(last)
        }
        if (filtered.size <= maxPoints) return filtered

        val resampled = ArrayList<MaskBrushPoint>(maxPoints)
        for (i in 0 until maxPoints) {
            val t = i.toFloat() / maxPoints.toFloat()
            val idx = (t * filtered.size).toInt().coerceIn(0, filtered.lastIndex)
            resampled.add(filtered[idx])
        }
        return resampled
    }

    /**
     * Exact point-in-polygon check (ray casting) for a closed polygon in normalized UV or metric space.
     */
    fun isPointInsidePolygon(
        px: Float,
        py: Float,
        polyX: FloatArray,
        polyY: FloatArray
    ): Boolean {
        val n = min(polyX.size, polyY.size)
        if (n < MIN_LASSO_POINTS) return false
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = polyX[i]
            val yi = polyY[i]
            val xj = polyX[j]
            val yj = polyY[j]
            val crossesY = (yi > py) != (yj > py)
            if (crossesY) {
                val xIntersect = (xj - xi) * (py - yi) / ((yj - yi).let { if (abs(it) < 1e-9f) 1e-9f else it }) + xi
                if (px < xIntersect) inside = !inside
            }
            j = i
        }
        return inside
    }

    /**
     * Evaluates a [MaskComponent.Lasso] at UV `(u, v)` with isotropic metric feathering.
     */
    fun evaluateLassoWeight(
        comp: MaskComponent.Lasso,
        u: Float,
        v: Float,
        imageAspect: Float
    ): Float {
        val c = comp.sanitized()
        if (c.points.size < MIN_LASSO_POINTS) return if (c.inverted) 1f else 0f
        val (sx, sy) = MaskEngine.metricScaleForAspect(imageAspect)
        val n = c.points.size
        val mx = FloatArray(n) { c.points[it].x * sx }
        val my = FloatArray(n) { c.points[it].y * sy }
        val px = u * sx
        val py = v * sy

        val inside = isPointInsidePolygon(px, py, mx, my)
        val featherRadius = featherToMetricRadius(c.feather)
        val raw = if (featherRadius <= 0.0008f) {
            if (inside) 1f else 0f
        } else {
            val dist = minDistanceToPolygonEdges(px, py, mx, my)
            val signed = if (inside) -dist else dist
            // Smooth C1 transition centered on polygon edge [-featherRadius..+featherRadius]
            val t = ((signed + featherRadius) / (2f * featherRadius)).coerceIn(0f, 1f)
            MaskEngine.cosineFalloff(t)
        }
        return if (c.inverted) 1f - raw else raw
    }

    /**
     * Resolution-independent, tile-seamless rasterizer for [MaskComponent.Lasso].
     */
    fun rasterizeLassoMask(
        comp: MaskComponent.Lasso,
        width: Int,
        height: Int,
        fullImageAspect: Float,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): FloatArray {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val out = FloatArray(w * h)
        val c = comp.sanitized()
        if (c.points.size < MIN_LASSO_POINTS) return out

        val (sx, sy) = MaskEngine.metricScaleForAspect(fullImageAspect)
        val safeUvW = uvWidth.coerceAtLeast(1e-5f)
        val safeUvH = uvHeight.coerceAtLeast(1e-5f)
        val n = c.points.size
        val mx = FloatArray(n) { c.points[it].x * sx }
        val my = FloatArray(n) { c.points[it].y * sy }

        var minU = 1f
        var maxU = 0f
        var minV = 1f
        var maxV = 0f
        for (pt in c.points) {
            if (pt.x < minU) minU = pt.x
            if (pt.x > maxU) maxU = pt.x
            if (pt.y < minV) minV = pt.y
            if (pt.y > maxV) maxV = pt.y
        }

        val featherRadius = featherToMetricRadius(c.feather)
        val padU = featherRadius / sx + (safeUvW / w) * 2f
        val padV = featherRadius / sy + (safeUvH / h) * 2f
        val x0 = floor(((minU - padU - uvLeft) / safeUvW) * w).toInt().coerceIn(0, w - 1)
        val x1 = ceil(((maxU + padU - uvLeft) / safeUvW) * w).toInt().coerceIn(0, w - 1)
        val y0 = floor(((minV - padV - uvTop) / safeUvH) * h).toInt().coerceIn(0, h - 1)
        val y1 = ceil(((maxV + padV - uvTop) / safeUvH) * h).toInt().coerceIn(0, h - 1)
        if (x1 < x0 || y1 < y0) return out

        val featherSq = featherRadius * featherRadius
        val invBand = if (featherRadius > 0.0008f) 1f / (2f * featherRadius) else 0f

        for (pyIdx in y0..y1) {
            val v = uvTop + ((pyIdx + 0.5f) / h) * safeUvH
            val py = v * sy
            val rowOffset = pyIdx * w
            for (pxIdx in x0..x1) {
                val u = uvLeft + ((pxIdx + 0.5f) / w) * safeUvW
                val px = u * sx
                val inside = isPointInsidePolygon(px, py, mx, my)
                val alpha = if (featherRadius <= 0.0008f) {
                    if (inside) 1f else 0f
                } else {
                    val minDistSq = minDistanceSqToPolygonEdges(px, py, mx, my)
                    if (minDistSq >= featherSq) {
                        if (inside) 1f else 0f
                    } else {
                        val dist = sqrt(minDistSq)
                        val signed = if (inside) -dist else dist
                        val t = ((signed + featherRadius) * invBand).coerceIn(0f, 1f)
                        MaskEngine.cosineFalloff(t)
                    }
                }
                if (alpha > 0.0001f) {
                    out[rowOffset + pxIdx] = alpha
                }
            }
        }
        return out
    }

    // --- SHAPE (Rectangle / Ellipse with rotation & feather) ---

    /**
     * Evaluates a [MaskComponent.Shape] (Rectangle or Ellipse) at UV `(u, v)` in isotropic metric space.
     */
    fun evaluateShapeWeight(
        comp: MaskComponent.Shape,
        u: Float,
        v: Float,
        imageAspect: Float
    ): Float {
        val c = comp.sanitized()
        val (sx, sy) = MaskEngine.metricScaleForAspect(imageAspect)
        val dx = (u - c.centerX) * sx
        val dy = (v - c.centerY) * sy
        val rad = c.rotationDeg * (PI.toFloat() / 180f)
        val cosR = cos(rad)
        val sinR = sin(rad)
        val lx = dx * cosR + dy * sinR
        val ly = -dx * sinR + dy * cosR

        val hw = max(c.halfWidth, MaskComponent.MIN_SHAPE_HALF_SIZE)
        val hh = max(c.halfHeight, MaskComponent.MIN_SHAPE_HALF_SIZE)
        val featherRadius = featherToMetricRadius(c.feather, min(hw, hh))

        val signedDist = when (c.shapeKind) {
            MaskShapeKind.RECTANGLE -> {
                val cr = c.cornerRadius.coerceIn(0f, 1f) * min(hw, hh)
                val qx = abs(lx) - (hw - cr)
                val qy = abs(ly) - (hh - cr)
                hypot(max(qx, 0f), max(qy, 0f)) + min(max(qx, qy), 0f) - cr
            }
            MaskShapeKind.ELLIPSE -> {
                // Smooth normalized ellipse signed distance mapped into metric units
                val norm = hypot(lx / hw, ly / hh)
                (norm - 1f) * min(hw, hh)
            }
        }

        val raw = if (featherRadius <= 0.0008f) {
            if (signedDist <= 0f) 1f else 0f
        } else {
            val t = ((signedDist + featherRadius) / (2f * featherRadius)).coerceIn(0f, 1f)
            MaskEngine.cosineFalloff(t)
        }
        return if (c.inverted) 1f - raw else raw
    }

    /**
     * Resolution-independent, tile-seamless rasterizer for [MaskComponent.Shape].
     * Always stores un-inverted mask alpha (the shader applies `inverted` cleanly).
     */
    fun rasterizeShapeMask(
        comp: MaskComponent.Shape,
        width: Int,
        height: Int,
        fullImageAspect: Float,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): FloatArray {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val out = FloatArray(w * h)
        val c = comp.sanitized().copy(inverted = false)
        val (sx, sy) = MaskEngine.metricScaleForAspect(fullImageAspect)
        val safeUvW = uvWidth.coerceAtLeast(1e-5f)
        val safeUvH = uvHeight.coerceAtLeast(1e-5f)
        val rad = c.rotationDeg * (PI.toFloat() / 180f)
        val cosR = cos(rad)
        val sinR = sin(rad)
        val hw = max(c.halfWidth, MaskComponent.MIN_SHAPE_HALF_SIZE)
        val hh = max(c.halfHeight, MaskComponent.MIN_SHAPE_HALF_SIZE)
        val minHalf = min(hw, hh)
        val cr = c.cornerRadius.coerceIn(0f, 1f) * minHalf
        val featherRadius = featherToMetricRadius(c.feather, minHalf)
        val invBand = if (featherRadius > 0.0008f) 1f / (2f * featherRadius) else 0f

        val cxM = c.centerX * sx
        val cyM = c.centerY * sy

        for (pyIdx in 0 until h) {
            val v = uvTop + ((pyIdx + 0.5f) / h) * safeUvH
            val dy = v * sy - cyM
            val rowOffset = pyIdx * w
            for (pxIdx in 0 until w) {
                val u = uvLeft + ((pxIdx + 0.5f) / w) * safeUvW
                val dx = u * sx - cxM
                val lx = dx * cosR + dy * sinR
                val ly = -dx * sinR + dy * cosR

                val signedDist = when (c.shapeKind) {
                    MaskShapeKind.RECTANGLE -> {
                        val qx = abs(lx) - (hw - cr)
                        val qy = abs(ly) - (hh - cr)
                        hypot(max(qx, 0f), max(qy, 0f)) + min(max(qx, qy), 0f) - cr
                    }
                    MaskShapeKind.ELLIPSE -> {
                        val norm = hypot(lx / hw, ly / hh)
                        (norm - 1f) * minHalf
                    }
                }

                val alpha = if (featherRadius <= 0.0008f) {
                    if (signedDist <= 0f) 1f else 0f
                } else {
                    val t = ((signedDist + featherRadius) * invBand).coerceIn(0f, 1f)
                    MaskEngine.cosineFalloff(t)
                }
                if (alpha > 0.0001f) {
                    out[rowOffset + pxIdx] = alpha
                }
            }
        }
        return out
    }

    // --- MAGIC WAND (OKLab Flood Fill / Global Color Selection) ---

    /**
     * Pure-Kotlin perceptual OKLab flood-fill (contiguous = true) or global selection
     * (contiguous = false) over a packed RGB `[0..1]` float buffer.
     * Uses 4-neighbor BFS so thin diagonal borders (e.g. branches, window frames) do not leak.
     */
    fun computeMagicWandMask(
        rgb: FloatArray,
        width: Int,
        height: Int,
        seedU: Float,
        seedV: Float,
        tolerance: Float,
        contiguous: Boolean,
        feather: Float = 0f
    ): MagicWandResult {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val count = w * h
        if (rgb.size < count * 3) {
            val empty = FloatArray(count)
            return MagicWandResult(w, h, empty, SubjectSegmentationEngine.encodeAlphaB64(empty), 0f)
        }

        val okL = FloatArray(count)
        val okA = FloatArray(count)
        val okB = FloatArray(count)
        for (i in 0 until count) {
            val o = i * 3
            val lr = MaskEngine.srgbChannelToLinear(rgb[o])
            val lg = MaskEngine.srgbChannelToLinear(rgb[o + 1])
            val lb = MaskEngine.srgbChannelToLinear(rgb[o + 2])
            val (l, a, b) = MaskEngine.linearRgbToOkLab(lr, lg, lb)
            okL[i] = l
            okA[i] = a
            okB[i] = b
        }

        val sx = (seedU.coerceIn(0f, 1f) * (w - 1)).roundToInt().coerceIn(0, w - 1)
        val sy = (seedV.coerceIn(0f, 1f) * (h - 1)).roundToInt().coerceIn(0, h - 1)

        // Average a 3x3 neighborhood around seed for stable sampling on slightly noisy skies/walls
        var seedL = 0f
        var seedA = 0f
        var seedB = 0f
        var nSamples = 0
        for (dy in -1..1) {
            val py = (sy + dy).coerceIn(0, h - 1)
            for (dx in -1..1) {
                val px = (sx + dx).coerceIn(0, w - 1)
                val idx = py * w + px
                seedL += okL[idx]
                seedA += okA[idx]
                seedB += okB[idx]
                nSamples++
            }
        }
        val invS = 1f / nSamples.coerceAtLeast(1)
        seedL *= invS
        seedA *= invS
        seedB *= invS

        // Map user tolerance [0.01..1.0] into perceptual OKLab distance [0.012..0.52]
        val clampedTol = tolerance.coerceIn(0.01f, 1f)
        val distThreshold = 0.012f + clampedTol * 0.50f
        val softInner = distThreshold * 0.78f
        val softSpan = max(distThreshold - softInner, 0.004f)
        // Slight chroma boost keeps blue sky distinct from neutral white clouds/walls
        val lumaWeight = 0.65f

        val alpha = FloatArray(count)
        if (contiguous) {
            val visited = BooleanArray(count)
            val queue = IntArray(count)
            var head = 0
            var tail = 0
            val startIdx = sy * w + sx
            visited[startIdx] = true
            queue[tail++] = startIdx

            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % w
                val cy = cur / w
                val dL = okL[cur] - seedL
                val dA = okA[cur] - seedA
                val dB = okB[cur] - seedB
                val dist = sqrt(lumaWeight * dL * dL + dA * dA + dB * dB)
                val matchesSeed = cur == startIdx || dist <= distThreshold
                if (!matchesSeed) continue

                alpha[cur] = if (dist <= softInner) {
                    1f
                } else {
                    MaskEngine.cosineFalloff(((dist - softInner) / softSpan).coerceIn(0f, 1f))
                }

                if (cx > 0 && !visited[cur - 1]) {
                    visited[cur - 1] = true
                    queue[tail++] = cur - 1
                }
                if (cx + 1 < w && !visited[cur + 1]) {
                    visited[cur + 1] = true
                    queue[tail++] = cur + 1
                }
                if (cy > 0 && !visited[cur - w]) {
                    visited[cur - w] = true
                    queue[tail++] = cur - w
                }
                if (cy + 1 < h && !visited[cur + w]) {
                    visited[cur + w] = true
                    queue[tail++] = cur + w
                }
            }
        } else {
            for (i in 0 until count) {
                val dL = okL[i] - seedL
                val dA = okA[i] - seedA
                val dB = okB[i] - seedB
                val dist = sqrt(lumaWeight * dL * dL + dA * dA + dB * dB)
                if (dist <= distThreshold) {
                    alpha[i] = if (dist <= softInner) {
                        1f
                    } else {
                        MaskEngine.cosineFalloff(((dist - softInner) / softSpan).coerceIn(0f, 1f))
                    }
                }
            }
        }

        val finalAlpha = if (feather > 0.01f) {
            val radiusPx = (feather.coerceIn(0f, 1f) * max(1f, min(w, h) * 0.04f)).roundToInt().coerceIn(1, 12)
            boxBlurAlpha(alpha, w, h, radiusPx)
        } else {
            alpha
        }

        var selectedSum = 0f
        for (i in 0 until count) {
            if (finalAlpha[i] > 0.5f) selectedSum += 1f
        }
        return MagicWandResult(
            width = w,
            height = h,
            alphaGrid = finalAlpha,
            alphaB64 = SubjectSegmentationEngine.encodeAlphaB64(finalAlpha),
            selectedFraction = (selectedSum / count.coerceAtLeast(1)).coerceIn(0f, 1f)
        )
    }

    /**
     * Convenience wrapper operating on an Android [Bitmap] preview image capped at [maxEdge]
     * (default 512px to stay crisp on edges and within the compressed matte codec cap).
     */
    fun computeMagicWandFromBitmap(
        bitmap: Bitmap,
        seedU: Float,
        seedV: Float,
        tolerance: Float,
        contiguous: Boolean,
        feather: Float = 0f,
        maxEdge: Int = MAX_WAND_LONG_EDGE
    ): MagicWandResult {
        val srcW = bitmap.width.coerceAtLeast(1)
        val srcH = bitmap.height.coerceAtLeast(1)
        val scale = maxEdge.toFloat() / maxOf(srcW, srcH).toFloat()
        val dstW = if (scale < 1f) (srcW * scale).toInt().coerceAtLeast(8) else srcW
        val dstH = if (scale < 1f) (srcH * scale).toInt().coerceAtLeast(8) else srcH
        // Ensure width * height stays comfortably under SubjectSegmentationEngine's 262,144 pixel limit
        val pixelCapScale = if (dstW * dstH > 260_000) sqrt(260_000f / (dstW * dstH)) else 1f
        val safeW = (dstW * pixelCapScale).toInt().coerceAtLeast(8)
        val safeH = (dstH * pixelCapScale).toInt().coerceAtLeast(8)

        val target = if (safeW != srcW || safeH != srcH) {
            Bitmap.createScaledBitmap(bitmap, safeW, safeH, true)
        } else {
            bitmap
        }
        return try {
            val count = safeW * safeH
            val argb = IntArray(count)
            target.getPixels(argb, 0, safeW, 0, 0, safeW, safeH)
            val rgb = FloatArray(count * 3)
            val inv255 = 1f / 255f
            for (i in 0 until count) {
                val px = argb[i]
                val o = i * 3
                rgb[o] = ((px shr 16) and 0xFF) * inv255
                rgb[o + 1] = ((px shr 8) and 0xFF) * inv255
                rgb[o + 2] = (px and 0xFF) * inv255
            }
            computeMagicWandMask(
                rgb = rgb,
                width = safeW,
                height = safeH,
                seedU = seedU,
                seedV = seedV,
                tolerance = tolerance,
                contiguous = contiguous,
                feather = feather
            )
        } finally {
            if (target !== bitmap && !target.isRecycled) {
                runCatching { target.recycle() }
            }
        }
    }

    private fun featherToMetricRadius(feather: Float, scaleCap: Float = 0.25f): Float {
        val f = if (feather.isFinite()) feather.coerceIn(0f, 1f) else 0f
        if (f <= 0.005f) return 0f
        return f * min(scaleCap, 0.22f)
    }

    private fun minDistanceToPolygonEdges(
        px: Float,
        py: Float,
        polyX: FloatArray,
        polyY: FloatArray
    ): Float = sqrt(minDistanceSqToPolygonEdges(px, py, polyX, polyY))

    private fun minDistanceSqToPolygonEdges(
        px: Float,
        py: Float,
        polyX: FloatArray,
        polyY: FloatArray
    ): Float {
        val n = min(polyX.size, polyY.size)
        var minDistSq = Float.POSITIVE_INFINITY
        var j = n - 1
        for (i in 0 until n) {
            val ax = polyX[j]
            val ay = polyY[j]
            val bx = polyX[i]
            val by = polyY[i]
            val abx = bx - ax
            val aby = by - ay
            val lenSq = abx * abx + aby * aby
            val dSq = if (lenSq <= 1e-8f) {
                val dx = px - ax
                val dy = py - ay
                dx * dx + dy * dy
            } else {
                val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
                val dx = px - (ax + abx * t)
                val dy = py - (ay + aby * t)
                dx * dx + dy * dy
            }
            if (dSq < minDistSq) minDistSq = dSq
            j = i
        }
        return minDistSq
    }

    private fun boxBlurAlpha(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val r = radius.coerceIn(1, 16)
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (x in -r..r) {
                sum += src[row + x.coerceIn(0, w - 1)]
            }
            val inv = 1f / (2 * r + 1)
            for (x in 0 until w) {
                tmp[row + x] = sum * inv
                val outIdx = (x - r).coerceIn(0, w - 1)
                val inIdx = (x + r + 1).coerceIn(0, w - 1)
                sum += src[row + inIdx] - src[row + outIdx]
            }
        }
        // Vertical pass
        val inv = 1f / (2 * r + 1)
        for (x in 0 until w) {
            var sum = 0f
            for (y in -r..r) {
                sum += tmp[y.coerceIn(0, h - 1) * w + x]
            }
            for (y in 0 until h) {
                out[y * w + x] = (sum * inv).coerceIn(0f, 1f)
                val outIdx = (y - r).coerceIn(0, h - 1)
                val inIdx = (y + r + 1).coerceIn(0, h - 1)
                sum += tmp[inIdx * w + x] - tmp[outIdx * w + x]
            }
        }
        return out
    }
}
