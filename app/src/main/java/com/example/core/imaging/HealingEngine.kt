package com.example.core.imaging

import android.graphics.Bitmap
import android.graphics.Color
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Operating mode for a non-destructive healing/retouch stroke.
 */
enum class HealMode(val shaderId: Int, val displayName: String) {
    /** Frequency-aware Poisson/Laplacian-style seamless tonal & texture healing. */
    HEAL(0, "Heal"),

    /** Direct feathered clone stamp from source offset to target stroke. */
    CLONE(1, "Clone");

    companion object {
        fun fromShaderId(id: Int): HealMode = entries.firstOrNull { it.shaderId == id } ?: HEAL
        fun fromName(raw: String?): HealMode = entries.firstOrNull { it.name == raw } ?: HEAL
    }
}

/**
 * Immutable, resolution-independent healing/clone stroke stored in normalized image UV space [0..1].
 * Supports both single-tap circular blemishes (`endX == targetX && endY == targetY`) and short
 * capsule brush strokes (`target -> end`), with radius expressed relative to `min(width, height)`
 * so brush circles stay geometrically isotropic across all aspect ratios and export resolutions.
 */
data class HealStroke(
    val targetX: Float,
    val targetY: Float,
    val endX: Float = targetX,
    val endY: Float = targetY,
    val sourceOffsetX: Float = 0.06f,
    val sourceOffsetY: Float = 0f,
    val radius: Float = DEFAULT_RADIUS,
    val feather: Float = DEFAULT_FEATHER,
    val opacity: Float = DEFAULT_OPACITY,
    val mode: HealMode = HealMode.HEAL,
    val isManualSource: Boolean = false
) {
    val centerX: Float
        get() = (targetX + endX) * 0.5f

    val centerY: Float
        get() = (targetY + endY) * 0.5f

    val sourceCenterX: Float
        get() = (centerX + sourceOffsetX).coerceIn(0f, 1f)

    val sourceCenterY: Float
        get() = (centerY + sourceOffsetY).coerceIn(0f, 1f)

    fun sanitized(): HealStroke {
        val tx = sanitizeUnit(targetX, 0.5f)
        val ty = sanitizeUnit(targetY, 0.5f)
        val ex = sanitizeUnit(endX, tx)
        val ey = sanitizeUnit(endY, ty)
        val r = if (radius.isFinite()) radius.coerceIn(MIN_RADIUS, MAX_RADIUS) else DEFAULT_RADIUS
        val f = if (feather.isFinite()) feather.coerceIn(MIN_FEATHER, 1f) else DEFAULT_FEATHER
        val op = if (opacity.isFinite()) opacity.coerceIn(MIN_OPACITY, 1f) else DEFAULT_OPACITY
        val cx = (tx + ex) * 0.5f
        val cy = (ty + ey) * 0.5f
        val rawOx = if (sourceOffsetX.isFinite()) sourceOffsetX.coerceIn(-MAX_SOURCE_OFFSET, MAX_SOURCE_OFFSET) else 0f
        val rawOy = if (sourceOffsetY.isFinite()) sourceOffsetY.coerceIn(-MAX_SOURCE_OFFSET, MAX_SOURCE_OFFSET) else 0f
        // Keep source patch center safely inside [0..1]
        val clampedSrcX = (cx + rawOx).coerceIn(0.01f, 0.99f)
        val clampedSrcY = (cy + rawOy).coerceIn(0.01f, 0.99f)
        return HealStroke(
            targetX = tx,
            targetY = ty,
            endX = ex,
            endY = ey,
            sourceOffsetX = clampedSrcX - cx,
            sourceOffsetY = clampedSrcY - cy,
            radius = r,
            feather = f,
            opacity = op,
            mode = mode,
            isManualSource = isManualSource
        )
    }

    fun withSourceCenter(newSourceX: Float, newSourceY: Float): HealStroke {
        val sx = sanitizeUnit(newSourceX, sourceCenterX).coerceIn(0.01f, 0.99f)
        val sy = sanitizeUnit(newSourceY, sourceCenterY).coerceIn(0.01f, 0.99f)
        return copy(
            sourceOffsetX = (sx - centerX).coerceIn(-MAX_SOURCE_OFFSET, MAX_SOURCE_OFFSET),
            sourceOffsetY = (sy - centerY).coerceIn(-MAX_SOURCE_OFFSET, MAX_SOURCE_OFFSET),
            isManualSource = true
        ).sanitized()
    }

    companion object {
        const val MIN_RADIUS = 0.006f
        const val MAX_RADIUS = 0.14f
        const val DEFAULT_RADIUS = 0.032f
        const val MIN_FEATHER = 0.05f
        const val DEFAULT_FEATHER = 0.65f
        const val MIN_OPACITY = 0.05f
        const val DEFAULT_OPACITY = 1.0f
        const val MAX_SOURCE_OFFSET = 0.85f
    }
}

/**
 * Active brush defaults persisted on a [com.example.core.graph.EditNodeKind.HEAL_RETOUCH] node.
 */
data class HealBrushSettings(
    val radius: Float = HealStroke.DEFAULT_RADIUS,
    val feather: Float = HealStroke.DEFAULT_FEATHER,
    val opacity: Float = HealStroke.DEFAULT_OPACITY,
    val mode: HealMode = HealMode.HEAL
) {
    fun sanitized(): HealBrushSettings = HealBrushSettings(
        radius = if (radius.isFinite()) radius.coerceIn(HealStroke.MIN_RADIUS, HealStroke.MAX_RADIUS) else HealStroke.DEFAULT_RADIUS,
        feather = if (feather.isFinite()) feather.coerceIn(HealStroke.MIN_FEATHER, 1f) else HealStroke.DEFAULT_FEATHER,
        opacity = if (opacity.isFinite()) opacity.coerceIn(HealStroke.MIN_OPACITY, 1f) else HealStroke.DEFAULT_OPACITY,
        mode = mode
    )

    companion object {
        fun fromNode(node: EditNode): HealBrushSettings = HealBrushSettings(
            radius = node.floatParam(EditGraph.PARAM_HEAL_BRUSH_RADIUS, HealStroke.DEFAULT_RADIUS),
            feather = node.floatParam(EditGraph.PARAM_HEAL_BRUSH_FEATHER, HealStroke.DEFAULT_FEATHER),
            opacity = node.floatParam(EditGraph.PARAM_HEAL_BRUSH_OPACITY, HealStroke.DEFAULT_OPACITY),
            mode = HealMode.fromName(node.stringParam(EditGraph.PARAM_HEAL_MODE, HealMode.HEAL.name))
        ).sanitized()
    }
}

/**
 * Full typed parameter model for a non-destructive [com.example.core.graph.EditNodeKind.HEAL_RETOUCH] node.
 */
data class HealingNodeParams(
    val strokes: List<HealStroke> = emptyList(),
    val brush: HealBrushSettings = HealBrushSettings()
) {
    fun isNeutral(): Boolean = strokes.isEmpty()

    companion object {
        fun fromNode(node: EditNode): HealingNodeParams = HealingNodeParams(
            strokes = HealingEngine.decodeStrokes(node.floatListParam(EditGraph.PARAM_HEAL_STROKES)),
            brush = HealBrushSettings.fromNode(node)
        )
    }
}

/**
 * Pure, deterministic, 100% offline Healing, Spot Removal & Clone Patch math engine.
 * Handles compact `.pxe` stroke encoding, viewport <-> image UV projection, GPU-matching
 * radial capsule falloff, ring-based texture/luminance auto-source matching, and isolated
 * dust-spot scanning.
 */
object HealingEngine {

    const val FLOATS_PER_STROKE = 11
    const val MAX_STROKES = 64
    const val MAX_GPU_STROKES_PER_PASS = 32

    fun encodeStrokes(strokes: List<HealStroke>): List<Float> {
        val capped = strokes.takeLast(MAX_STROKES)
        val out = ArrayList<Float>(capped.size * FLOATS_PER_STROKE)
        for (raw in capped) {
            val s = raw.sanitized()
            out.add(s.targetX)
            out.add(s.targetY)
            out.add(s.endX)
            out.add(s.endY)
            out.add(s.sourceOffsetX)
            out.add(s.sourceOffsetY)
            out.add(s.radius)
            out.add(s.feather)
            out.add(s.opacity)
            out.add(s.mode.shaderId.toFloat())
            out.add(if (s.isManualSource) 1f else 0f)
        }
        return out
    }

    fun decodeStrokes(raw: List<Float>?): List<HealStroke> {
        if (raw.isNullOrEmpty()) return emptyList()
        val count = (raw.size / FLOATS_PER_STROKE).coerceAtMost(MAX_STROKES)
        if (count <= 0) return emptyList()
        val result = ArrayList<HealStroke>(count)
        for (i in 0 until count) {
            val base = i * FLOATS_PER_STROKE
            val modeId = raw[base + 9].let { if (it.isFinite()) it.roundToInt() else 0 }
            val manualFlag = raw[base + 10].let { it.isFinite() && it > 0.5f }
            result.add(
                HealStroke(
                    targetX = raw[base],
                    targetY = raw[base + 1],
                    endX = raw[base + 2],
                    endY = raw[base + 3],
                    sourceOffsetX = raw[base + 4],
                    sourceOffsetY = raw[base + 5],
                    radius = raw[base + 6],
                    feather = raw[base + 7],
                    opacity = raw[base + 8],
                    mode = HealMode.fromShaderId(modeId),
                    isManualSource = manualFlag
                ).sanitized()
            )
        }
        return result
    }

    /**
     * Maps canvas screen coordinates `(screenX, screenY)` into normalized image UV `[0..1]` space,
     * matching `DISPLAY_VIEWPORT_VERTEX_SHADER` aspect-fit + zoom + pan math 1:1.
     * Returns `null` when [clampToImage] is false and the touch lies outside the displayed photo rect.
     */
    fun screenToImageUv(
        screenX: Float,
        screenY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        imageAspect: Float,
        scale: Float,
        panX: Float,
        panY: Float,
        clampToImage: Boolean = false
    ): Pair<Float, Float>? {
        val cw = canvasWidth.coerceAtLeast(1f)
        val ch = canvasHeight.coerceAtLeast(1f)
        val asp = if (imageAspect.isFinite() && imageAspect > 0.05f) imageAspect else 1f
        val vpAsp = cw / ch
        val fitScaleX = if (asp > vpAsp) 1f else (asp / vpAsp)
        val fitScaleY = if (asp > vpAsp) (vpAsp / asp) else 1f
        val safeScale = scale.coerceIn(1f, 8f)
        val imgW = (cw * fitScaleX * safeScale).coerceAtLeast(1f)
        val imgH = (ch * fitScaleY * safeScale).coerceAtLeast(1f)
        val imgLeft = (cw - imgW) * 0.5f + panX
        val imgTop = (ch - imgH) * 0.5f + panY

        val u = (screenX - imgLeft) / imgW
        val v = (screenY - imgTop) / imgH
        if (!clampToImage && (u < 0f || u > 1f || v < 0f || v > 1f)) {
            return null
        }
        return u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f)
    }

    /**
     * Inverse of [screenToImageUv]: projects a normalized image UV coordinate onto canvas screen pixels.
     */
    fun imageUvToScreen(
        u: Float,
        v: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        imageAspect: Float,
        scale: Float,
        panX: Float,
        panY: Float
    ): Pair<Float, Float> {
        val cw = canvasWidth.coerceAtLeast(1f)
        val ch = canvasHeight.coerceAtLeast(1f)
        val asp = if (imageAspect.isFinite() && imageAspect > 0.05f) imageAspect else 1f
        val vpAsp = cw / ch
        val fitScaleX = if (asp > vpAsp) 1f else (asp / vpAsp)
        val fitScaleY = if (asp > vpAsp) (vpAsp / asp) else 1f
        val safeScale = scale.coerceIn(1f, 8f)
        val imgW = (cw * fitScaleX * safeScale).coerceAtLeast(1f)
        val imgH = (ch * fitScaleY * safeScale).coerceAtLeast(1f)
        val imgLeft = (cw - imgW) * 0.5f + panX
        val imgTop = (ch - imgH) * 0.5f + panY
        return (imgLeft + u * imgW) to (imgTop + v * imgH)
    }

    /**
     * Converts a normalized brush radius (fraction of `min(imgWidth, imgHeight)`) into live
     * on-screen pixel radius scaled accurately with current viewport zoom.
     */
    fun imageRadiusToScreenPx(
        radiusNorm: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        imageAspect: Float,
        scale: Float
    ): Float {
        val cw = canvasWidth.coerceAtLeast(1f)
        val ch = canvasHeight.coerceAtLeast(1f)
        val asp = if (imageAspect.isFinite() && imageAspect > 0.05f) imageAspect else 1f
        val vpAsp = cw / ch
        val fitScaleX = if (asp > vpAsp) 1f else (asp / vpAsp)
        val fitScaleY = if (asp > vpAsp) (vpAsp / asp) else 1f
        val safeScale = scale.coerceIn(1f, 8f)
        val imgW = cw * fitScaleX * safeScale
        val imgH = ch * fitScaleY * safeScale
        return radiusNorm.coerceIn(HealStroke.MIN_RADIUS, HealStroke.MAX_RADIUS) * min(imgW, imgH)
    }

    /**
     * Pure-Kotlin reference implementation of the GPU radial capsule falloff & feather weight
     * in `[0..1]`, matching [com.example.core.gpu.StudioHealingShaders.HEALING_FUNCTIONS_GLSL].
     */
    fun computeCapsuleFalloffWeight(
        u: Float,
        v: Float,
        imageAspect: Float,
        stroke: HealStroke
    ): Float {
        val s = stroke.sanitized()
        val asp = if (imageAspect.isFinite() && imageAspect > 0.05f) imageAspect else 1f
        val scaleX = if (asp >= 1f) asp else 1f
        val scaleY = if (asp < 1f) (1f / asp) else 1f

        val px = u * scaleX
        val py = v * scaleY
        val ax = s.targetX * scaleX
        val ay = s.targetY * scaleY
        val bx = s.endX * scaleX
        val by = s.endY * scaleY
        val abx = bx - ax
        val aby = by - ay
        val abLen2 = abx * abx + aby * aby
        val proj = if (abLen2 > 1e-8f) {
            (((px - ax) * abx + (py - ay) * aby) / abLen2).coerceIn(0f, 1f)
        } else {
            0f
        }
        val cx = ax + abx * proj
        val cy = ay + aby * proj
        val dist = hypot(px - cx, py - cy)
        val r = s.radius.coerceAtLeast(0.002f)
        if (dist >= r) return 0f

        val innerR = r * (1f - s.feather * 0.88f).coerceIn(0.05f, 0.96f)
        val t = ((dist - innerR) / (r - innerR).coerceAtLeast(1e-5f)).coerceIn(0f, 1f)
        val smooth = t * t * (3f - 2f * t)
        return ((1f - smooth) * s.opacity).coerceIn(0f, 1f)
    }

    /**
     * Deterministic offline auto-source patch matcher:
     * Searches 16 surrounding candidates across 2 rings around the target stroke and picks the
     * clean nearby patch whose color/luminance best matches the target's clean outer ring with
     * minimal internal high-contrast edge clutter. Falls back cleanly to an edge-safe geometric
     * offset when [bitmap] is null.
     */
    fun findBestSourceOffset(
        targetX: Float,
        targetY: Float,
        endX: Float = targetX,
        endY: Float = targetY,
        radius: Float = HealStroke.DEFAULT_RADIUS,
        bitmap: Bitmap? = null
    ): Pair<Float, Float> {
        val tx = sanitizeUnit(targetX, 0.5f)
        val ty = sanitizeUnit(targetY, 0.5f)
        val ex = sanitizeUnit(endX, tx)
        val ey = sanitizeUnit(endY, ty)
        val cx = (tx + ex) * 0.5f
        val cy = (ty + ey) * 0.5f
        val r = if (radius.isFinite()) radius.coerceIn(HealStroke.MIN_RADIUS, HealStroke.MAX_RADIUS) else HealStroke.DEFAULT_RADIUS

        if (bitmap == null || bitmap.isRecycled || bitmap.width < 16 || bitmap.height < 16) {
            return computeGeometricFallbackOffset(cx, cy, r)
        }

        val w = bitmap.width
        val h = bitmap.height
        val asp = w.toFloat() / h.toFloat()
        val rxUv = if (asp >= 1f) r / asp else r
        val ryUv = if (asp < 1f) r * asp else r
        val strokeHalfSpanX = abs(ex - tx) * 0.5f
        val strokeHalfSpanY = abs(ey - ty) * 0.5f

        // Measure clean outer ring around target blemish (1.35 * radius)
        val targetRing = samplePatchStats(bitmap, cx, cy, rxUv * 1.35f, ryUv * 1.35f, ringOnly = true)

        var bestScore = Float.POSITIVE_INFINITY
        var bestOx = 0f
        var bestOy = 0f
        var found = false

        val ringMultipliers = floatArrayOf(2.45f, 3.60f)
        for (ringIdx in ringMultipliers.indices) {
            val mult = ringMultipliers[ringIdx]
            for (angleIdx in 0 until 8) {
                val theta = (angleIdx * (PI / 4.0)).toFloat()
                val ox = cos(theta) * (rxUv * mult + strokeHalfSpanX)
                val oy = sin(theta) * (ryUv * mult + strokeHalfSpanY)
                val candX = cx + ox
                val candY = cy + oy
                if (candX < rxUv * 1.15f || candX > 1f - rxUv * 1.15f ||
                    candY < ryUv * 1.15f || candY > 1f - ryUv * 1.15f
                ) {
                    continue
                }
                val stats = samplePatchStats(bitmap, candX, candY, rxUv * 0.85f, ryUv * 0.85f, ringOnly = false)
                val colorDiff = abs(stats.meanR - targetRing.meanR) +
                    abs(stats.meanG - targetRing.meanG) +
                    abs(stats.meanB - targetRing.meanB)
                val varPenalty = stats.lumaStdDev * 1.35f
                val distPenalty = ringIdx * 0.035f
                val score = colorDiff + varPenalty + distPenalty
                if (score < bestScore) {
                    bestScore = score
                    bestOx = ox
                    bestOy = oy
                    found = true
                }
            }
        }

        return if (found) {
            bestOx.coerceIn(-HealStroke.MAX_SOURCE_OFFSET, HealStroke.MAX_SOURCE_OFFSET) to
                bestOy.coerceIn(-HealStroke.MAX_SOURCE_OFFSET, HealStroke.MAX_SOURCE_OFFSET)
        } else {
            computeGeometricFallbackOffset(cx, cy, r)
        }
    }

    /**
     * Deterministic offline sensor-dust / isolated-speck detector for the `Auto` quick action.
     * Scans a coarse grid on the proxy bitmap to find tiny isolated bright or dark spots
     * surrounded by uniform background, returning up to [maxSpots] ready-to-apply [HealStroke]s.
     */
    fun detectAutoDustSpots(
        bitmap: Bitmap?,
        maxSpots: Int = 5
    ): List<HealStroke> {
        if (bitmap == null || bitmap.isRecycled || bitmap.width < 64 || bitmap.height < 64) {
            return emptyList()
        }
        val w = bitmap.width
        val h = bitmap.height
        val minDim = min(w, h)
        val sampleStep = (minDim / 96).coerceIn(4, 24)
        val ringOff = (sampleStep * 2).coerceIn(6, 36)
        val margin = ringOff + 4

        data class DustCandidate(val x: Int, val y: Int, val score: Float)
        val candidates = ArrayList<DustCandidate>(16)

        var y = margin
        while (y < h - margin) {
            var x = margin
            while (x < w - margin) {
                val cL = pixelLuma(bitmap.getPixel(x, y))
                val r0 = pixelLuma(bitmap.getPixel(x + ringOff, y))
                val r1 = pixelLuma(bitmap.getPixel(x - ringOff, y))
                val r2 = pixelLuma(bitmap.getPixel(x, y + ringOff))
                val r3 = pixelLuma(bitmap.getPixel(x, y - ringOff))
                val ringMean = (r0 + r1 + r2 + r3) * 0.25f
                val ringSpread = max(max(r0, r1), max(r2, r3)) - min(min(r0, r1), min(r2, r3))
                val centerContrast = abs(cL - ringMean)

                // Isolated speck: strong center contrast against a smooth, uniform surrounding ring
                if (ringSpread < 0.06f && centerContrast > 0.20f) {
                    candidates.add(DustCandidate(x, y, centerContrast - ringSpread * 2f))
                }
                x += sampleStep
            }
            y += sampleStep
        }

        if (candidates.isEmpty()) return emptyList()
        candidates.sortByDescending { it.score }

        val minDistPx = minDim * 0.05f
        val selected = ArrayList<HealStroke>(maxSpots)
        val spotRadius = 0.020f

        for (cand in candidates) {
            if (selected.size >= maxSpots) break
            val u = cand.x.toFloat() / w.toFloat()
            val v = cand.y.toFloat() / h.toFloat()
            val tooClose = selected.any { prev ->
                hypot((prev.targetX - u) * w, (prev.targetY - v) * h) < minDistPx
            }
            if (tooClose) continue
            val (ox, oy) = findBestSourceOffset(
                targetX = u,
                targetY = v,
                radius = spotRadius,
                bitmap = bitmap
            )
            selected.add(
                HealStroke(
                    targetX = u,
                    targetY = v,
                    endX = u,
                    endY = v,
                    sourceOffsetX = ox,
                    sourceOffsetY = oy,
                    radius = spotRadius,
                    feather = 0.68f,
                    opacity = 1f,
                    mode = HealMode.HEAL,
                    isManualSource = false
                ).sanitized()
            )
        }
        return selected
    }

    private fun computeGeometricFallbackOffset(cx: Float, cy: Float, radius: Float): Pair<Float, Float> {
        val dist = (radius * 2.6f).coerceIn(0.03f, 0.28f)
        val dirX = if (cx > 0.55f) -1f else 1f
        val dirY = if (cy > 0.55f) -0.35f else 0.35f
        val len = hypot(dirX, dirY).coerceAtLeast(1e-4f)
        val ox = (dirX / len) * dist
        val oy = (dirY / len) * dist
        val clampedX = (cx + ox).coerceIn(0.02f, 0.98f)
        val clampedY = (cy + oy).coerceIn(0.02f, 0.98f)
        return (clampedX - cx) to (clampedY - cy)
    }

    private data class PatchSampleStats(
        val meanR: Float,
        val meanG: Float,
        val meanB: Float,
        val lumaStdDev: Float
    )

    private fun samplePatchStats(
        bitmap: Bitmap,
        centerU: Float,
        centerV: Float,
        rxUv: Float,
        ryUv: Float,
        ringOnly: Boolean
    ): PatchSampleStats {
        val w = bitmap.width
        val h = bitmap.height
        var sumR = 0f
        var sumG = 0f
        var sumB = 0f
        var sumL = 0f
        var sumL2 = 0f
        var count = 0

        fun addSample(u: Float, v: Float) {
            val px = (u * (w - 1)).roundToInt().coerceIn(0, w - 1)
            val py = (v * (h - 1)).roundToInt().coerceIn(0, h - 1)
            val argb = bitmap.getPixel(px, py)
            val r = Color.red(argb) / 255f
            val g = Color.green(argb) / 255f
            val b = Color.blue(argb) / 255f
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            sumR += r
            sumG += g
            sumB += b
            sumL += lum
            sumL2 += lum * lum
            count++
        }

        if (!ringOnly) {
            addSample(centerU, centerV)
        }
        for (i in 0 until 8) {
            val a = (i * (PI / 4.0)).toFloat()
            addSample(centerU + cos(a) * rxUv, centerV + sin(a) * ryUv)
        }
        val inv = 1f / count.coerceAtLeast(1)
        val meanL = sumL * inv
        val variance = (sumL2 * inv - meanL * meanL).coerceAtLeast(0f)
        return PatchSampleStats(
            meanR = sumR * inv,
            meanG = sumG * inv,
            meanB = sumB * inv,
            lumaStdDev = sqrt(variance)
        )
    }

    private fun pixelLuma(argb: Int): Float =
        (0.2126f * Color.red(argb) + 0.7152f * Color.green(argb) + 0.0722f * Color.blue(argb)) / 255f
}

private fun sanitizeUnit(value: Float, fallback: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else fallback
