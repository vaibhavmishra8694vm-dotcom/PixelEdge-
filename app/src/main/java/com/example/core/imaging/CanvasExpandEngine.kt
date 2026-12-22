package com.example.core.imaging

import android.graphics.Bitmap
import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

enum class ExpandFillMode(val key: String, val label: String) {
    SMART("smart", "Smart fill"),
    MIRROR("mirror", "Mirror"),
    EDGE_BLUR("edge_blur", "Blur edge"),
    SOLID_COLOR("solid_color", "Color");

    companion object {
        fun fromKey(key: String?): ExpandFillMode =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: SMART
    }
}

enum class ExpandAspectPreset(val label: String, val ratio: Float?) {
    FREE("Free", null),
    SQUARE("1:1", 1f),
    PORTRAIT_4_5("4:5", 4f / 5f),
    LANDSCAPE_16_9("16:9", 16f / 9f),
    STORY_9_16("9:16", 9f / 16f)
}

data class ExpandParams(
    val leftPct: Float = 0f,
    val topPct: Float = 0f,
    val rightPct: Float = 0f,
    val bottomPct: Float = 0f,
    val fillMode: ExpandFillMode = ExpandFillMode.SMART,
    val useAverageColor: Boolean = true,
    val solidColorArgb: Int = 0xFF141418.toInt(),
    val seed: Int = DEFAULT_SEED
) {
    fun sanitized(): ExpandParams = ExpandParams(
        leftPct = leftPct.takeIf { it.isFinite() }?.coerceIn(0f, MAX_EDGE_PCT) ?: 0f,
        topPct = topPct.takeIf { it.isFinite() }?.coerceIn(0f, MAX_EDGE_PCT) ?: 0f,
        rightPct = rightPct.takeIf { it.isFinite() }?.coerceIn(0f, MAX_EDGE_PCT) ?: 0f,
        bottomPct = bottomPct.takeIf { it.isFinite() }?.coerceIn(0f, MAX_EDGE_PCT) ?: 0f,
        fillMode = fillMode,
        useAverageColor = useAverageColor,
        solidColorArgb = solidColorArgb,
        seed = if (seed == 0) DEFAULT_SEED else seed
    )

    val isNeutral: Boolean
        get() = leftPct <= 0.0005f && topPct <= 0.0005f && rightPct <= 0.0005f && bottomPct <= 0.0005f

    fun toNodeParameters(): Map<String, NodeParamValue> {
        val s = sanitized()
        return mapOf(
            EditGraph.PARAM_EXPAND_LEFT to NodeParamValue.FloatValue(s.leftPct),
            EditGraph.PARAM_EXPAND_TOP to NodeParamValue.FloatValue(s.topPct),
            EditGraph.PARAM_EXPAND_RIGHT to NodeParamValue.FloatValue(s.rightPct),
            EditGraph.PARAM_EXPAND_BOTTOM to NodeParamValue.FloatValue(s.bottomPct),
            EditGraph.PARAM_EXPAND_FILL_MODE to NodeParamValue.StringValue(s.fillMode.key),
            EditGraph.PARAM_EXPAND_USE_AVG_COLOR to NodeParamValue.BoolValue(s.useAverageColor),
            EditGraph.PARAM_EXPAND_COLOR_ARGB to NodeParamValue.IntValue(s.solidColorArgb),
            EditGraph.PARAM_EXPAND_SEED to NodeParamValue.IntValue(s.seed)
        )
    }

    companion object {
        const val MAX_EDGE_PCT = 0.50f
        const val DEFAULT_SEED = 42071
        const val MAX_SMART_WORKING_EDGE = 768
        const val DEFAULT_MAX_PIXELS = 40_000_000L

        fun fromNode(node: EditNode): ExpandParams = ExpandParams(
            leftPct = node.floatParam(EditGraph.PARAM_EXPAND_LEFT, 0f),
            topPct = node.floatParam(EditGraph.PARAM_EXPAND_TOP, 0f),
            rightPct = node.floatParam(EditGraph.PARAM_EXPAND_RIGHT, 0f),
            bottomPct = node.floatParam(EditGraph.PARAM_EXPAND_BOTTOM, 0f),
            fillMode = ExpandFillMode.fromKey(node.stringParam(EditGraph.PARAM_EXPAND_FILL_MODE, "smart")),
            useAverageColor = node.boolParam(EditGraph.PARAM_EXPAND_USE_AVG_COLOR, true),
            solidColorArgb = node.intParam(EditGraph.PARAM_EXPAND_COLOR_ARGB, 0xFF141418.toInt()),
            seed = node.intParam(EditGraph.PARAM_EXPAND_SEED, DEFAULT_SEED)
        ).sanitized()

        /** Computes symmetric expansion percentages to reach [targetRatio] without cropping. */
        fun forAspectPreset(srcW: Int, srcH: Int, targetRatio: Float, current: ExpandParams): ExpandParams {
            if (srcW <= 0 || srcH <= 0 || !targetRatio.isFinite() || targetRatio <= 0.05f) return current
            val srcRatio = srcW.toFloat() / srcH.toFloat()
            return if (targetRatio > srcRatio) {
                val desiredW = srcH * targetRatio
                val addEach = ((desiredW - srcW) * 0.5f / srcW).coerceIn(0f, MAX_EDGE_PCT)
                current.copy(leftPct = addEach, rightPct = addEach, topPct = 0f, bottomPct = 0f).sanitized()
            } else {
                val desiredH = srcW / targetRatio
                val addEach = ((desiredH - srcH) * 0.5f / srcH).coerceIn(0f, MAX_EDGE_PCT)
                current.copy(leftPct = 0f, rightPct = 0f, topPct = addEach, bottomPct = addEach).sanitized()
            }
        }
    }
}

data class ExpandedCanvasLayout(
    val srcW: Int,
    val srcH: Int,
    val newW: Int,
    val newH: Int,
    val offsetX: Int,
    val offsetY: Int,
    val wasClamped: Boolean
) {
    val isIdentity: Boolean get() = newW == srcW && newH == srcH && offsetX == 0 && offsetY == 0

    fun remapU(u: Float): Float = ((u * srcW + offsetX) / newW.coerceAtLeast(1)).coerceIn(0f, 1f)
    fun remapV(v: Float): Float = ((v * srcH + offsetY) / newH.coerceAtLeast(1)).coerceIn(0f, 1f)
    fun remapScaleX(sx: Float): Float = sx * srcW.toFloat() / newW.coerceAtLeast(1).toFloat()
    fun remapScaleY(sy: Float): Float = sy * srcH.toFloat() / newH.coerceAtLeast(1).toFloat()
    fun remapMinDimScale(r: Float): Float = r * min(srcW, srcH).toFloat() / min(newW, newH).coerceAtLeast(1).toFloat()
}

/**
 * Pure-Kotlin canvas expansion engine supporting Mirror, Edge Blur, Solid/Average Color,
 * and deterministic exemplar/patch-based Smart Fill (classical PatchMatch-style, NOT AI).
 * Also provides [remapGraphForCanvasExpand] so every coordinate-bearing edit stays locked to the
 * original photo interior.
 */
object CanvasExpandEngine {

    fun computeExpandedSize(
        srcW: Int,
        srcH: Int,
        params: ExpandParams,
        maxPixels: Long = ExpandParams.DEFAULT_MAX_PIXELS
    ): ExpandedCanvasLayout {
        val w = srcW.coerceAtLeast(1)
        val h = srcH.coerceAtLeast(1)
        val p = params.sanitized()
        var addL = (w * p.leftPct).roundToInt().coerceAtLeast(0)
        var addR = (w * p.rightPct).roundToInt().coerceAtLeast(0)
        var addT = (h * p.topPct).roundToInt().coerceAtLeast(0)
        var addB = (h * p.bottomPct).roundToInt().coerceAtLeast(0)

        var newW = w + addL + addR
        var newH = h + addT + addB
        var clamped = false
        val budget = maxPixels.coerceAtLeast(w.toLong() * h.toLong())
        val rawPixels = newW.toLong() * newH.toLong()
        if (rawPixels > budget && (addL + addR + addT + addB) > 0) {
            clamped = true
            // Binary-search largest uniform expansion scale that fits within budget
            var lo = 0f
            var hi = 1f
            repeat(18) {
                val mid = (lo + hi) * 0.5f
                val tw = w + (addL * mid).roundToInt() + (addR * mid).roundToInt()
                val th = h + (addT * mid).roundToInt() + (addB * mid).roundToInt()
                if (tw.toLong() * th.toLong() <= budget) lo = mid else hi = mid
            }
            addL = (addL * lo).roundToInt()
            addR = (addR * lo).roundToInt()
            addT = (addT * lo).roundToInt()
            addB = (addB * lo).roundToInt()
            newW = w + addL + addR
            newH = h + addT + addB
        }
        return ExpandedCanvasLayout(
            srcW = w,
            srcH = h,
            newW = newW,
            newH = newH,
            offsetX = addL,
            offsetY = addT,
            wasClamped = clamped
        )
    }

    /** Computes mean ARGB color along the four outer border edges of the source image. */
    fun averageBorderColorArgb(pixels: IntArray, w: Int, h: Int): Int {
        if (w <= 0 || h <= 0 || pixels.size < w * h) return 0xFF141418.toInt()
        var rSum = 0L; var gSum = 0L; var bSum = 0L; var count = 0L
        val band = max(1, min(w, h) / 48).coerceAtMost(8)
        for (y in 0 until h) {
            val isEdgeY = y < band || y >= h - band
            val stepX = if (isEdgeY) max(1, w / 96) else w - 1
            var x = 0
            while (x < w) {
                val c = pixels[y * w + x]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
                count++
                if (!isEdgeY && x == 0) {
                    x = max(1, w - band)
                } else {
                    x += if (isEdgeY) stepX else 1
                }
            }
        }
        if (count == 0L) return 0xFF141418.toInt()
        return (0xFF shl 24) or
            (((rSum / count).toInt().coerceIn(0, 255)) shl 16) or
            (((gSum / count).toInt().coerceIn(0, 255)) shl 8) or
            (bSum / count).toInt().coerceIn(0, 255)
    }

    /**
     * Pure-JVM pixel buffer expansion. Guarantees that pixels inside the original rectangle
     * `[offsetX, offsetX + srcW) x [offsetY, offsetY + srcH)` are copied verbatim without changes.
     */
    fun expandPixelsArgb(
        srcPixels: IntArray,
        srcW: Int,
        srcH: Int,
        params: ExpandParams,
        maxPixels: Long = ExpandParams.DEFAULT_MAX_PIXELS,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {}
    ): Pair<ExpandedCanvasLayout, IntArray>? {
        val layout = computeExpandedSize(srcW, srcH, params, maxPixels)
        if (layout.isIdentity) {
            onProgress(1f)
            return layout to srcPixels.copyOf()
        }
        val out = IntArray(layout.newW * layout.newH)
        val p = params.sanitized()
        when (p.fillMode) {
            ExpandFillMode.MIRROR -> fillMirror(srcPixels, layout, out, onProgress)
            ExpandFillMode.SOLID_COLOR -> {
                val fill = if (p.useAverageColor) averageBorderColorArgb(srcPixels, layout.srcW, layout.srcH) else p.solidColorArgb
                out.fill(fill)
                onProgress(1f)
            }
            ExpandFillMode.EDGE_BLUR -> {
                fillClampedEdgeBlur(srcPixels, layout, out, isCancelled, onProgress) ?: return null
            }
            ExpandFillMode.SMART -> {
                fillSmartExemplar(srcPixels, layout, out, p.seed, isCancelled, onProgress) ?: return null
            }
        }
        // Guarantee original interior pixels stay 100% untouched.
        for (sy in 0 until layout.srcH) {
            System.arraycopy(
                srcPixels,
                sy * layout.srcW,
                out,
                (layout.offsetY + sy) * layout.newW + layout.offsetX,
                layout.srcW
            )
        }
        return layout to out
    }

    /** Android Bitmap convenience wrapper for preview and full-resolution export. */
    fun expandBitmap(
        source: Bitmap,
        params: ExpandParams,
        maxPixels: Long = ExpandParams.DEFAULT_MAX_PIXELS,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {}
    ): Bitmap? {
        if (source.isRecycled || params.isNeutral) return source
        val w = source.width
        val h = source.height
        val srcPixels = IntArray(w * h)
        source.getPixels(srcPixels, 0, w, 0, 0, w, h)
        val (layout, outPixels) = expandPixelsArgb(srcPixels, w, h, params, maxPixels, isCancelled, onProgress)
            ?: return null
        if (layout.isIdentity) return source
        return runCatching {
            Bitmap.createBitmap(outPixels, layout.newW, layout.newH, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }

    private fun fillMirror(
        src: IntArray,
        layout: ExpandedCanvasLayout,
        out: IntArray,
        onProgress: (Float) -> Unit
    ) {
        val nw = layout.newW; val nh = layout.newH
        val sw = layout.srcW; val sh = layout.srcH
        for (y in 0 until nh) {
            val sy = reflectIndex(y - layout.offsetY, sh)
            val rowOff = y * nw
            val srcRow = sy * sw
            for (x in 0 until nw) {
                val sx = reflectIndex(x - layout.offsetX, sw)
                out[rowOff + x] = src[srcRow + sx]
            }
        }
        onProgress(1f)
    }

    private fun reflectIndex(i: Int, len: Int): Int {
        if (len <= 1) return 0
        var v = i
        val period = (len - 1) * 2
        v %= period
        if (v < 0) v += period
        return if (v >= len) period - v else v
    }

    private fun fillClampedEdgeBlur(
        src: IntArray,
        layout: ExpandedCanvasLayout,
        out: IntArray,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ): Boolean {
        val nw = layout.newW; val nh = layout.newH
        val sw = layout.srcW; val sh = layout.srcH
        for (y in 0 until nh) {
            val sy = (y - layout.offsetY).coerceIn(0, sh - 1)
            val rowOff = y * nw
            val srcRow = sy * sw
            for (x in 0 until nw) {
                val sx = (x - layout.offsetX).coerceIn(0, sw - 1)
                out[rowOff + x] = src[srcRow + sx]
            }
        }
        val radius = max(3, min(nw, nh) / 28).coerceAtMost(24)
        val tmp = IntArray(nw * nh)
        onProgress(0.35f)
        if (isCancelled()) return false
        boxBlurHorizontal(out, tmp, nw, nh, radius)
        onProgress(0.7f)
        if (isCancelled()) return false
        boxBlurVertical(tmp, out, nw, nh, radius)
        onProgress(1f)
        return true
    }

    /**
     * Classical deterministic exemplar-based fill on a downscaled working grid (long edge <= 768 px):
     * propagates border textures outward using seeded randomized candidate offsets matching neighboring
     * known pixels, then smooths seams across the outer border and upsamples cleanly.
     */
    private fun fillSmartExemplar(
        src: IntArray,
        layout: ExpandedCanvasLayout,
        out: IntArray,
        seed: Int,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ): Boolean {
        val nw = layout.newW; val nh = layout.newH
        val longEdge = max(nw, nh)
        val scale = if (longEdge > ExpandParams.MAX_SMART_WORKING_EDGE) {
            ExpandParams.MAX_SMART_WORKING_EDGE.toFloat() / longEdge.toFloat()
        } else {
            1f
        }
        val gw = max(8, (nw * scale).roundToInt())
        val gh = max(8, (nh * scale).roundToInt())
        val gx0 = (layout.offsetX * scale).roundToInt().coerceIn(0, gw - 1)
        val gy0 = (layout.offsetY * scale).roundToInt().coerceIn(0, gh - 1)
        val gsw = max(1, (layout.srcW * scale).roundToInt()).coerceAtMost(gw - gx0)
        val gsh = max(1, (layout.srcH * scale).roundToInt()).coerceAtMost(gh - gy0)

        val grid = IntArray(gw * gh)
        val known = BooleanArray(gw * gh)
        // Downsample original interior into working grid
        for (y in 0 until gsh) {
            val sy = (y.toFloat() / gsh * layout.srcH).toInt().coerceIn(0, layout.srcH - 1)
            for (x in 0 until gsw) {
                val sx = (x.toFloat() / gsw * layout.srcW).toInt().coerceIn(0, layout.srcW - 1)
                val idx = (gy0 + y) * gw + (gx0 + x)
                grid[idx] = src[sy * layout.srcW + sx]
                known[idx] = true
            }
        }

        // Seed border with mirror initialization so patches always have smooth context
        val rng = Random(seed)
        val totalBorder = max(1, gw * gh - gsw * gsh)
        var filled = 0
        // Onion-peel outward rings from the known interior using deterministic patch matching
        val maxRing = max(max(gx0, gw - (gx0 + gsw)), max(gy0, gh - (gy0 + gsh)))
        for (ring in 1..maxRing) {
            if (isCancelled()) return false
            val yLo = max(0, gy0 - ring)
            val yHi = min(gh - 1, gy0 + gsh - 1 + ring)
            val xLo = max(0, gx0 - ring)
            val xHi = min(gw - 1, gx0 + gsw - 1 + ring)
            val ringCoords = ArrayList<Int>()
            for (y in yLo..yHi) {
                for (x in xLo..xHi) {
                    val idx = y * gw + x
                    if (!known[idx]) ringCoords.add(idx)
                }
            }
            for (idx in ringCoords) {
                val x = idx % gw
                val y = idx / gw
                grid[idx] = pickBestExemplarPixel(grid, known, gw, gh, gx0, gy0, gsw, gsh, x, y, rng)
            }
            for (idx in ringCoords) known[idx] = true
            filled += ringCoords.size
            onProgress((filled.toFloat() / totalBorder).coerceIn(0.05f, 0.88f))
        }

        // Light bilateral-like smoothing pass strictly outside the interior to soften seams
        val smoothed = grid.copyOf()
        for (y in 0 until gh) {
            for (x in 0 until gw) {
                val inside = x >= gx0 && x < gx0 + gsw && y >= gy0 && y < gy0 + gsh
                if (inside) continue
                var r = 0; var g = 0; var b = 0; var wSum = 0
                for (dy in -1..1) {
                    val ny = (y + dy).coerceIn(0, gh - 1)
                    for (dx in -1..1) {
                        val nx = (x + dx).coerceIn(0, gw - 1)
                        val wt = if (dx == 0 && dy == 0) 4 else 1
                        val c = grid[ny * gw + nx]
                        r += ((c ushr 16) and 0xFF) * wt
                        g += ((c ushr 8) and 0xFF) * wt
                        b += (c and 0xFF) * wt
                        wSum += wt
                    }
                }
                smoothed[y * gw + x] = (0xFF shl 24) or ((r / wSum) shl 16) or ((g / wSum) shl 8) or (b / wSum)
            }
        }

        if (isCancelled()) return false
        // Bilinearly upsample working grid onto full output canvas (interior overwritten verbatim afterward)
        for (y in 0 until nh) {
            val fy = if (nh > 1) y.toFloat() / (nh - 1) * (gh - 1) else 0f
            val y0 = fy.toInt().coerceIn(0, gh - 1)
            val y1 = min(gh - 1, y0 + 1)
            val ty = fy - y0
            for (x in 0 until nw) {
                val inside = x >= layout.offsetX && x < layout.offsetX + layout.srcW &&
                    y >= layout.offsetY && y < layout.offsetY + layout.srcH
                if (inside) continue
                val fx = if (nw > 1) x.toFloat() / (nw - 1) * (gw - 1) else 0f
                val x0 = fx.toInt().coerceIn(0, gw - 1)
                val x1 = min(gw - 1, x0 + 1)
                val tx = fx - x0
                out[y * nw + x] = bilerpArgb(
                    smoothed[y0 * gw + x0],
                    smoothed[y0 * gw + x1],
                    smoothed[y1 * gw + x0],
                    smoothed[y1 * gw + x1],
                    tx,
                    ty
                )
            }
        }
        onProgress(1f)
        return true
    }

    private fun pickBestExemplarPixel(
        grid: IntArray,
        known: BooleanArray,
        gw: Int,
        gh: Int,
        gx0: Int,
        gy0: Int,
        gsw: Int,
        gsh: Int,
        px: Int,
        py: Int,
        rng: Random
    ): Int {
        val clampedX = px.coerceIn(gx0, gx0 + gsw - 1)
        val clampedY = py.coerceIn(gy0, gy0 + gsh - 1)
        val mirX = reflectIndex(px - gx0, gsw) + gx0
        val mirY = reflectIndex(py - gy0, gsh) + gy0

        // Sample nearest known neighbor patch anchor
        var bestC = grid[mirY * gw + mirX]
        var bestScore = Long.MAX_VALUE
        val bandDepth = max(4, min(gsw, gsh) / 6)

        val candidates = 10
        for (i in 0 until candidates) {
            val cx: Int
            val cy: Int
            when (i) {
                0 -> { cx = mirX; cy = mirY }
                1 -> { cx = clampedX; cy = clampedY }
                else -> {
                    val jitterX = rng.nextInt(-bandDepth, bandDepth + 1)
                    val jitterY = rng.nextInt(-bandDepth, bandDepth + 1)
                    cx = (clampedX + jitterX).coerceIn(gx0, gx0 + gsw - 1)
                    cy = (clampedY + jitterY).coerceIn(gy0, gy0 + gsh - 1)
                }
            }
            var score = 0L
            var matches = 0
            for (dy in -2..2) {
                val ny = py + dy
                val sy = cy + dy
                if (ny !in 0 until gh || sy !in 0 until gh) continue
                for (dx in -2..2) {
                    if (dx == 0 && dy == 0) continue
                    val nx = px + dx
                    val sx = cx + dx
                    if (nx !in 0 until gw || sx !in 0 until gw) continue
                    val nIdx = ny * gw + nx
                    if (!known[nIdx]) continue
                    val sIdx = sy * gw + sx
                    val nc = grid[nIdx]
                    val sc = grid[sIdx]
                    val dr = ((nc ushr 16) and 0xFF) - ((sc ushr 16) and 0xFF)
                    val dg = ((nc ushr 8) and 0xFF) - ((sc ushr 8) and 0xFF)
                    val db = (nc and 0xFF) - (sc and 0xFF)
                    score += (dr * dr + dg * dg + db * db).toLong()
                    matches++
                }
            }
            if (matches > 0) {
                val norm = score * 16L / matches
                if (norm < bestScore) {
                    bestScore = norm
                    bestC = grid[cy * gw + cx]
                }
            }
        }
        return bestC
    }

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val diam = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var rs = 0; var gs = 0; var bs = 0
            for (dx in -r..r) {
                val c = src[row + dx.coerceIn(0, w - 1)]
                rs += (c ushr 16) and 0xFF; gs += (c ushr 8) and 0xFF; bs += c and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or ((rs / diam) shl 16) or ((gs / diam) shl 8) or (bs / diam)
                val addC = src[row + min(w - 1, x + r + 1)]
                val remC = src[row + max(0, x - r)]
                rs += ((addC ushr 16) and 0xFF) - ((remC ushr 16) and 0xFF)
                gs += ((addC ushr 8) and 0xFF) - ((remC ushr 8) and 0xFF)
                bs += (addC and 0xFF) - (remC and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val diam = r * 2 + 1
        for (x in 0 until w) {
            var rs = 0; var gs = 0; var bs = 0
            for (dy in -r..r) {
                val c = src[dy.coerceIn(0, h - 1) * w + x]
                rs += (c ushr 16) and 0xFF; gs += (c ushr 8) and 0xFF; bs += c and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or ((rs / diam) shl 16) or ((gs / diam) shl 8) or (bs / diam)
                val addC = src[min(h - 1, y + r + 1) * w + x]
                val remC = src[max(0, y - r) * w + x]
                rs += ((addC ushr 16) and 0xFF) - ((remC ushr 16) and 0xFF)
                gs += ((addC ushr 8) and 0xFF) - ((remC ushr 8) and 0xFF)
                bs += (addC and 0xFF) - (remC and 0xFF)
            }
        }
    }

    private fun bilerpArgb(c00: Int, c10: Int, c01: Int, c11: Int, tx: Float, ty: Float): Int {
        fun ch(shift: Int): Int {
            val v00 = (c00 ushr shift) and 0xFF
            val v10 = (c10 ushr shift) and 0xFF
            val v01 = (c01 ushr shift) and 0xFF
            val v11 = (c11 ushr shift) and 0xFF
            val top = v00 + (v10 - v00) * tx
            val bot = v01 + (v11 - v01) * tx
            return (top + (bot - top) * ty).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /**
     * Remaps all normalized canvas coordinates in [graph] from the pre-expand `[0..1]²` canvas
     * into the post-expand `[0..1]²` canvas so masks, pins, healing strokes, brush strokes,
     * blur centers, double exposure placement, and text overlays stay locked on the original photo.
     */
    fun remapGraphForCanvasExpand(graph: EditGraph, layout: ExpandedCanvasLayout): EditGraph {
        if (layout.isIdentity) return graph
        val remappedNodes = graph.nodes.map { remapNode(it, layout) }
        val remappedLayers = graph.layers.map { remapLayer(it, layout) }
        return graph.copy(nodes = remappedNodes, layers = remappedLayers)
    }

    private fun remapLayer(layer: EditLayer, layout: ExpandedCanvasLayout): EditLayer =
        layer.copy(maskStack = remapMaskStack(layer.maskStack, layout))

    private fun remapNode(node: EditNode, layout: ExpandedCanvasLayout): EditNode {
        val nextMask = node.maskStack?.let { remapMaskStack(it, layout) }
        val nextParams = when (node.kind) {
            EditNodeKind.SELECTIVE_POINTS -> {
                val sel = SelectivePointsNodeParams.fromNode(node)
                val mapped = sel.points.map { pt ->
                    pt.copy(
                        centerX = layout.remapU(pt.centerX),
                        centerY = layout.remapV(pt.centerY),
                        radius = layout.remapMinDimScale(pt.radius).coerceIn(SelectiveControlPoint.MIN_RADIUS, SelectiveControlPoint.MAX_RADIUS)
                    )
                }
                node.parameters + (EditGraph.PARAM_SELECTIVE_POINTS to NodeParamValue.FloatListValue(SelectiveControlPointEngine.encodePoints(mapped)))
            }
            EditNodeKind.HEAL_RETOUCH -> {
                val hp = HealingNodeParams.fromNode(node)
                val mapped = hp.strokes.map { s ->
                    s.copy(
                        targetX = layout.remapU(s.targetX),
                        targetY = layout.remapV(s.targetY),
                        endX = layout.remapU(s.endX),
                        endY = layout.remapV(s.endY),
                        sourceOffsetX = layout.remapScaleX(s.sourceOffsetX),
                        sourceOffsetY = layout.remapScaleY(s.sourceOffsetY),
                        radius = layout.remapMinDimScale(s.radius).coerceIn(HealStroke.MIN_RADIUS, HealStroke.MAX_RADIUS)
                    )
                }
                node.parameters + (EditGraph.PARAM_HEAL_STROKES to NodeParamValue.FloatListValue(HealingEngine.encodeStrokes(mapped)))
            }
            EditNodeKind.BRUSH_ADJUST -> {
                val bp = BrushAdjustParams.fromNode(node)
                val mapped = bp.strokes.map { s ->
                    s.copy(
                        radius = layout.remapMinDimScale(s.radius).coerceIn(0.01f, 0.25f),
                        points = s.points.map { pt ->
                            BrushAdjustPoint(layout.remapU(pt.u), layout.remapV(pt.v))
                        }
                    )
                }
                bp.copy(strokes = mapped).toNodeParameters()
            }
            EditNodeKind.LENS_BLUR -> {
                val lb = LensBlurParams.fromNode(node)
                node.parameters + mapOf(
                    EditGraph.PARAM_LENS_BLUR_CENTER_X to NodeParamValue.FloatValue(layout.remapU(lb.centerX)),
                    EditGraph.PARAM_LENS_BLUR_CENTER_Y to NodeParamValue.FloatValue(layout.remapV(lb.centerY)),
                    EditGraph.PARAM_LENS_BLUR_RADIUS to NodeParamValue.FloatValue(layout.remapMinDimScale(lb.radius))
                )
            }
            EditNodeKind.MOTION_BLUR -> {
                val mb = MotionBlurParams.fromNode(node)
                node.parameters + mapOf(
                    EditGraph.PARAM_MOTION_BLUR_CENTER_X to NodeParamValue.FloatValue(layout.remapU(mb.centerX)),
                    EditGraph.PARAM_MOTION_BLUR_CENTER_Y to NodeParamValue.FloatValue(layout.remapV(mb.centerY))
                )
            }
            EditNodeKind.TEXT_OVERLAY -> {
                val raw = node.stringParam(EditGraph.PARAM_TEXT_ITEMS_JSON, "")
                val items = TextOverlayCodec.decodeItems(raw)
                val mapped = items.map { item ->
                    item.copy(
                        posX = layout.remapU(item.posX),
                        posY = layout.remapV(item.posY)
                    )
                }
                TextOverlayCodec.toNodeParameters(mapped)
            }
            EditNodeKind.DOUBLE_EXPOSURE -> {
                val dp = DoubleExposureParams.fromNode(node)
                dp.copy(
                    centerX = layout.remapU(dp.centerX),
                    centerY = layout.remapV(dp.centerY)
                ).toNodeParameters()
            }
            else -> node.parameters
        }
        return node.copy(maskStack = nextMask, parameters = nextParams)
    }

    private fun remapMaskStack(stack: NodeMaskStack, layout: ExpandedCanvasLayout): NodeMaskStack =
        stack.copy(components = stack.components.map { remapMaskComponent(it, layout) })

    private fun remapMaskComponent(comp: MaskComponent, layout: ExpandedCanvasLayout): MaskComponent = when (comp) {
        is MaskComponent.RadialGradient -> comp.copy(
            centerX = layout.remapU(comp.centerX),
            centerY = layout.remapV(comp.centerY),
            radiusX = layout.remapScaleX(comp.radiusX),
            radiusY = layout.remapScaleY(comp.radiusY)
        ).sanitized()
        is MaskComponent.LinearGradient -> comp.copy(
            startX = layout.remapU(comp.startX),
            startY = layout.remapV(comp.startY),
            endX = layout.remapU(comp.endX),
            endY = layout.remapV(comp.endY)
        ).sanitized()
        is MaskComponent.BrushLayer -> comp.copy(
            strokes = comp.strokes.map { s ->
                s.copy(
                    size = layout.remapMinDimScale(s.size),
                    points = s.points.map { pt -> MaskBrushPoint(layout.remapU(pt.x), layout.remapV(pt.y)) }
                )
            }
        ).sanitized()
        is MaskComponent.Lasso -> comp.copy(
            points = comp.points.map { pt -> MaskBrushPoint(layout.remapU(pt.x), layout.remapV(pt.y)) }
        ).sanitized()
        is MaskComponent.Shape -> comp.copy(
            centerX = layout.remapU(comp.centerX),
            centerY = layout.remapV(comp.centerY),
            halfWidth = layout.remapScaleX(comp.halfWidth),
            halfHeight = layout.remapScaleY(comp.halfHeight)
        ).sanitized()
        is MaskComponent.MagicWand -> {
            val remappedAlpha = remapRasterMaskGrid(comp.decodedAlphaOrNull(), comp.maskWidth, comp.maskHeight, layout)
            comp.copy(
                seedX = layout.remapU(comp.seedX),
                seedY = layout.remapV(comp.seedY),
                alphaB64 = remappedAlpha ?: comp.alphaB64
            ).sanitized()
        }
        is MaskComponent.SubjectSegmentation -> {
            val remappedAlpha = if (comp.alphaB64.isNotBlank()) {
                remapRasterMaskGrid(comp.decodedAlphaOrFallback(), comp.maskWidth, comp.maskHeight, layout)
            } else {
                null
            }
            comp.copy(alphaB64 = remappedAlpha ?: comp.alphaB64).sanitized()
        }
        is MaskComponent.LuminanceRange,
        is MaskComponent.ColorRange -> comp
    }

    private fun remapRasterMaskGrid(
        srcGrid: FloatArray?,
        gridW: Int,
        gridH: Int,
        layout: ExpandedCanvasLayout
    ): String? {
        if (srcGrid == null || gridW <= 0 || gridH <= 0 || srcGrid.size < gridW * gridH) return null
        val dst = FloatArray(gridW * gridH)
        for (y in 0 until gridH) {
            val newV = (y + 0.5f) / gridH
            val oldV = (newV * layout.newH - layout.offsetY) / layout.srcH.coerceAtLeast(1)
            if (oldV < 0f || oldV > 1f) continue
            val sy = (oldV * (gridH - 1)).toInt().coerceIn(0, gridH - 1)
            for (x in 0 until gridW) {
                val newU = (x + 0.5f) / gridW
                val oldU = (newU * layout.newW - layout.offsetX) / layout.srcW.coerceAtLeast(1)
                if (oldU < 0f || oldU > 1f) continue
                val sx = (oldU * (gridW - 1)).toInt().coerceIn(0, gridW - 1)
                dst[y * gridW + x] = srcGrid[sy * gridW + sx]
            }
        }
        return SubjectSegmentationEngine.encodeAlphaB64(dst)
    }

    /** Returns the active non-neutral ExpandParams from [graph], if any. */
    fun activeExpandParams(graph: EditGraph?): ExpandParams? {
        val node = graph?.nodes?.firstOrNull {
            it.kind == EditNodeKind.CANVAS_EXPAND && it.isEnabled && it.clampedOpacity > 0.001f
        } ?: return null
        return ExpandParams.fromNode(node).takeUnless { it.isNeutral }
    }
}
