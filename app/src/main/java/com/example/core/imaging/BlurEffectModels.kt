package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private fun finiteClamp(value: Float, minV: Float, maxV: Float, fallback: Float): Float =
    if (value.isFinite()) value.coerceIn(minV, maxV) else fallback

enum class LensBlurMode(val displayName: String, val shaderId: Int) {
    RADIAL("Radial", 0),
    LINEAR("Linear", 1),
    MASK("Mask", 2);

    companion object {
        fun fromStoredName(raw: String?): LensBlurMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: RADIAL
    }
}

enum class BokehApertureShape(val displayName: String, val shaderId: Int) {
    CIRCLE("Circle", 0),
    HEXAGON("Hexagon", 1);

    companion object {
        fun fromStoredName(raw: String?): BokehApertureShape =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: CIRCLE
    }
}

/**
 * Non-destructive parameters for the 16-bit linear GPU `LENS_BLUR` node.
 * Blur radius scales with the image diagonal so preview and full-res exports match.
 */
data class LensBlurParams(
    val amount: Float = 0f,
    val mode: LensBlurMode = LensBlurMode.RADIAL,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val radius: Float = 0.28f,
    val transition: Float = 0.22f,
    val angleDeg: Float = 0f,
    val bokehBrightness: Float = 0.20f,
    val shape: BokehApertureShape = BokehApertureShape.CIRCLE,
    val edgeSoftness: Float = 0.50f
) {
    fun isNeutral(): Boolean = !amount.isFinite() || amount <= 0.001f

    fun sanitized(): LensBlurParams = copy(
        amount = finiteClamp(amount, 0f, 1f, 0f),
        centerX = finiteClamp(centerX, 0f, 1f, 0.5f),
        centerY = finiteClamp(centerY, 0f, 1f, 0.5f),
        radius = finiteClamp(radius, 0.05f, 0.85f, 0.28f),
        transition = finiteClamp(transition, 0.02f, 0.80f, 0.22f),
        angleDeg = if (angleDeg.isFinite()) ((angleDeg % 360f) + 360f) % 360f else 0f,
        bokehBrightness = finiteClamp(bokehBrightness, 0f, 1f, 0.20f),
        edgeSoftness = finiteClamp(edgeSoftness, 0f, 1f, 0.50f)
    )

    fun toParameters(): Map<String, NodeParamValue> {
        val s = sanitized()
        return linkedMapOf(
            EditGraph.PARAM_LENS_BLUR_AMOUNT to NodeParamValue.FloatValue(s.amount),
            EditGraph.PARAM_LENS_BLUR_MODE to NodeParamValue.StringValue(s.mode.name),
            EditGraph.PARAM_LENS_BLUR_CENTER_X to NodeParamValue.FloatValue(s.centerX),
            EditGraph.PARAM_LENS_BLUR_CENTER_Y to NodeParamValue.FloatValue(s.centerY),
            EditGraph.PARAM_LENS_BLUR_RADIUS to NodeParamValue.FloatValue(s.radius),
            EditGraph.PARAM_LENS_BLUR_TRANSITION to NodeParamValue.FloatValue(s.transition),
            EditGraph.PARAM_LENS_BLUR_ANGLE to NodeParamValue.FloatValue(s.angleDeg),
            EditGraph.PARAM_LENS_BLUR_BOKEH_BRIGHTNESS to NodeParamValue.FloatValue(s.bokehBrightness),
            EditGraph.PARAM_LENS_BLUR_SHAPE to NodeParamValue.StringValue(s.shape.name),
            EditGraph.PARAM_LENS_BLUR_EDGE_SOFTNESS to NodeParamValue.FloatValue(s.edgeSoftness)
        )
    }

    companion object {
        fun fromNode(node: EditNode): LensBlurParams = LensBlurParams(
            amount = node.floatParam(EditGraph.PARAM_LENS_BLUR_AMOUNT, 0f),
            mode = LensBlurMode.fromStoredName(node.stringParam(EditGraph.PARAM_LENS_BLUR_MODE, "RADIAL")),
            centerX = node.floatParam(EditGraph.PARAM_LENS_BLUR_CENTER_X, 0.5f),
            centerY = node.floatParam(EditGraph.PARAM_LENS_BLUR_CENTER_Y, 0.5f),
            radius = node.floatParam(EditGraph.PARAM_LENS_BLUR_RADIUS, 0.28f),
            transition = node.floatParam(EditGraph.PARAM_LENS_BLUR_TRANSITION, 0.22f),
            angleDeg = node.floatParam(EditGraph.PARAM_LENS_BLUR_ANGLE, 0f),
            bokehBrightness = node.floatParam(EditGraph.PARAM_LENS_BLUR_BOKEH_BRIGHTNESS, 0.20f),
            shape = BokehApertureShape.fromStoredName(node.stringParam(EditGraph.PARAM_LENS_BLUR_SHAPE, "CIRCLE")),
            edgeSoftness = node.floatParam(EditGraph.PARAM_LENS_BLUR_EDGE_SOFTNESS, 0.50f)
        ).sanitized()
    }
}

enum class MotionBlurMode(val displayName: String, val shaderId: Int) {
    LINEAR("Linear", 0),
    RADIAL_SPIN("Spin", 1),
    ZOOM("Zoom", 2);

    companion object {
        fun fromStoredName(raw: String?): MotionBlurMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LINEAR
    }
}

/**
 * Non-destructive parameters for the 16-bit linear GPU `MOTION_BLUR` node.
 * Distance is expressed as a fraction of the image diagonal for preview/export parity.
 */
data class MotionBlurParams(
    val mode: MotionBlurMode = MotionBlurMode.LINEAR,
    val strength: Float = 0f,
    val distancePct: Float = 0.04f,
    val angleDeg: Float = 0f,
    val keepSubject: Boolean = false,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f
) {
    fun isNeutral(): Boolean = !strength.isFinite() || strength <= 0.001f || distancePct <= 0.0005f

    fun sanitized(): MotionBlurParams = copy(
        strength = finiteClamp(strength, 0f, 1f, 0f),
        distancePct = finiteClamp(distancePct, 0f, 0.12f, 0.04f),
        angleDeg = if (angleDeg.isFinite()) ((angleDeg % 360f) + 360f) % 360f else 0f,
        centerX = finiteClamp(centerX, 0f, 1f, 0.5f),
        centerY = finiteClamp(centerY, 0f, 1f, 0.5f)
    )

    fun toParameters(): Map<String, NodeParamValue> {
        val s = sanitized()
        return linkedMapOf(
            EditGraph.PARAM_MOTION_BLUR_MODE to NodeParamValue.StringValue(s.mode.name),
            EditGraph.PARAM_MOTION_BLUR_STRENGTH to NodeParamValue.FloatValue(s.strength),
            EditGraph.PARAM_MOTION_BLUR_DISTANCE to NodeParamValue.FloatValue(s.distancePct),
            EditGraph.PARAM_MOTION_BLUR_ANGLE to NodeParamValue.FloatValue(s.angleDeg),
            EditGraph.PARAM_MOTION_BLUR_KEEP_SUBJECT to NodeParamValue.BoolValue(s.keepSubject),
            EditGraph.PARAM_MOTION_BLUR_CENTER_X to NodeParamValue.FloatValue(s.centerX),
            EditGraph.PARAM_MOTION_BLUR_CENTER_Y to NodeParamValue.FloatValue(s.centerY)
        )
    }

    companion object {
        fun fromNode(node: EditNode): MotionBlurParams = MotionBlurParams(
            mode = MotionBlurMode.fromStoredName(node.stringParam(EditGraph.PARAM_MOTION_BLUR_MODE, "LINEAR")),
            strength = node.floatParam(EditGraph.PARAM_MOTION_BLUR_STRENGTH, 0f),
            distancePct = node.floatParam(EditGraph.PARAM_MOTION_BLUR_DISTANCE, 0.04f),
            angleDeg = node.floatParam(EditGraph.PARAM_MOTION_BLUR_ANGLE, 0f),
            keepSubject = node.boolParam(EditGraph.PARAM_MOTION_BLUR_KEEP_SUBJECT, false),
            centerX = node.floatParam(EditGraph.PARAM_MOTION_BLUR_CENTER_X, 0.5f),
            centerY = node.floatParam(EditGraph.PARAM_MOTION_BLUR_CENTER_Y, 0.5f)
        ).sanitized()
    }
}

data class BlurTapOffset(val dx: Float, val dy: Float, val weight: Float)

/**
 * Pure-Kotlin geometry, halo budget, and reference gather helpers for `LENS_BLUR` and `MOTION_BLUR`.
 * Ensures preview, tiled full-res export, and unit tests share identical math.
 */
object BlurEffectEngine {
    const val MAX_GPU_BLUR_RADIUS_PCT = com.example.core.gpu.StudioOpticalShaders.MAX_LENS_BLUR_RADIUS_PCT
    const val MAX_TILE_HALO_PX = com.example.core.gpu.StudioOpticalShaders.MAX_BLUR_HALO_PX

    fun computeDiagonalPx(width: Int, height: Int): Float =
        hypot(width.coerceAtLeast(1).toFloat(), height.coerceAtLeast(1).toFloat())

    fun computeRequiredHaloPx(
        width: Int,
        height: Int,
        lensBlur: LensBlurParams? = null,
        motionBlur: MotionBlurParams? = null
    ): Int {
        val activeLens = lensBlur?.sanitized()?.takeIf { !it.isNeutral() }
        val activeMotion = motionBlur?.sanitized()?.takeIf { !it.isNeutral() }
        return com.example.core.gpu.StudioOpticalShaders.requiredBlurHaloPx(
            imageWidth = width,
            imageHeight = height,
            lensBlurAmount = activeLens?.amount ?: 0f,
            motionBlurStrength = activeMotion?.strength ?: 0f,
            motionBlurDistancePct = activeMotion?.distancePct ?: 0f,
            motionBlurIsRadial = activeMotion != null && activeMotion.mode != MotionBlurMode.LINEAR
        )
    }

    /**
     * Evaluates the `[0..1]` out-of-focus strength at normalized coordinate `(u, v)`.
     * In `MASK` mode, the entire region receives full blur weight so the attached node/layer mask scopes it.
     */
    fun computeLensBlurFocusMask(
        u: Float,
        v: Float,
        aspect: Float,
        params: LensBlurParams
    ): Float {
        val p = params.sanitized()
        if (p.mode == LensBlurMode.MASK) return 1f
        val dx = (u - p.centerX) * aspect.coerceAtLeast(0.1f)
        val dy = v - p.centerY
        val dist = if (p.mode == LensBlurMode.RADIAL) {
            hypot(dx, dy) / max(1f, aspect.coerceAtLeast(1f) * 0.72f)
        } else {
            val rad = p.angleDeg * (PI / 180.0)
            abs(dx * (-sin(rad)).toFloat() + dy * cos(rad).toFloat())
        }
        val inner = p.radius
        val outer = inner + p.transition.coerceAtLeast(0.02f)
        return smoothstep(inner, outer, dist)
    }

    /**
     * Generates a normalized, strictly symmetric sampling kernel matching the GPU shader.
     */
    fun buildSymmetricBokehKernel(
        shape: BokehApertureShape,
        ringCount: Int = 2
    ): List<BlurTapOffset> {
        val raw = ArrayList<BlurTapOffset>(1 + ringCount * 12)
        raw.add(BlurTapOffset(0f, 0f, 1f))
        val angles = if (shape == BokehApertureShape.HEXAGON) 6 else 12
        for (ring in 1..ringCount) {
            val r = ring.toFloat() / ringCount.toFloat()
            val ringWeight = 1f / (1f + ring * 0.15f)
            for (i in 0 until angles) {
                val theta = (i.toDouble() / angles.toDouble()) * 2.0 * PI
                val dx = (cos(theta) * r).toFloat()
                val dy = (sin(theta) * r).toFloat()
                raw.add(BlurTapOffset(dx, dy, ringWeight))
            }
        }
        val wSum = raw.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1e-6f)
        return raw.map { it.copy(weight = it.weight / wSum) }
    }

    /**
     * Generates a normalized, strictly symmetric directional motion blur kernel.
     */
    fun buildSymmetricMotionKernel(
        angleDeg: Float,
        halfTaps: Int = 6
    ): List<BlurTapOffset> {
        val rad = angleDeg * (PI / 180.0)
        val dirX = cos(rad).toFloat()
        val dirY = sin(rad).toFloat()
        val raw = ArrayList<BlurTapOffset>(halfTaps * 2 + 1)
        for (i in -halfTaps..halfTaps) {
            val t = i.toFloat() / halfTaps.coerceAtLeast(1).toFloat()
            raw.add(BlurTapOffset(dirX * t, dirY * t, 1f))
        }
        val wSum = raw.size.toFloat().coerceAtLeast(1f)
        return raw.map { it.copy(weight = it.weight / wSum) }
    }

    /**
     * Deterministic CPU reference for tiled `LENS_BLUR` parity & energy-preservation tests.
     */
    fun applyLensBlurTileReference(
        fullImage: FloatArray,
        fullW: Int,
        fullH: Int,
        tileLeft: Int,
        tileTop: Int,
        tileW: Int,
        tileH: Int,
        params: LensBlurParams
    ): FloatArray {
        val p = params.sanitized()
        val out = FloatArray(tileW * tileH * 3)
        val aspect = fullW.toFloat() / fullH.coerceAtLeast(1).toFloat()
        val radiusPx = (computeDiagonalPx(fullW, fullH) * MAX_GPU_BLUR_RADIUS_PCT * p.amount).coerceAtMost(MAX_TILE_HALO_PX.toFloat())
        val kernel = buildSymmetricBokehKernel(p.shape, ringCount = 2)
        for (ty in 0 until tileH) {
            val gy = (tileTop + ty).coerceIn(0, fullH - 1)
            val v = gy.toFloat() / (fullH - 1).coerceAtLeast(1).toFloat()
            for (tx in 0 until tileW) {
                val gx = (tileLeft + tx).coerceIn(0, fullW - 1)
                val u = gx.toFloat() / (fullW - 1).coerceAtLeast(1).toFloat()
                val blurAmt = p.amount * computeLensBlurFocusMask(u, v, aspect, p)
                val baseIdx = (gy * fullW + gx) * 3
                val dstIdx = (ty * tileW + tx) * 3
                if (blurAmt <= 0.001f || radiusPx <= 0.25f) {
                    out[dstIdx] = fullImage[baseIdx]
                    out[dstIdx + 1] = fullImage[baseIdx + 1]
                    out[dstIdx + 2] = fullImage[baseIdx + 2]
                    continue
                }
                var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
                val effR = radiusPx * computeLensBlurFocusMask(u, v, aspect, p)
                for (tap in kernel) {
                    val sx = (gx + tap.dx * effR).roundToInt().coerceIn(0, fullW - 1)
                    val sy = (gy + tap.dy * effR).roundToInt().coerceIn(0, fullH - 1)
                    val sIdx = (sy * fullW + sx) * 3
                    val r = fullImage[sIdx]; val g = fullImage[sIdx + 1]; val b = fullImage[sIdx + 2]
                    val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    val bokehW = tap.weight * (1f + p.bokehBrightness * lum * lum * 2.5f)
                    sr += r * bokehW; sg += g * bokehW; sb += b * bokehW; sw += bokehW
                }
                out[dstIdx] = sr / max(sw, 1e-6f)
                out[dstIdx + 1] = sg / max(sw, 1e-6f)
                out[dstIdx + 2] = sb / max(sw, 1e-6f)
            }
        }
        return out
    }

    /**
     * Deterministic CPU reference for tiled `MOTION_BLUR` parity & energy-preservation tests.
     */
    fun applyMotionBlurTileReference(
        fullImage: FloatArray,
        fullW: Int,
        fullH: Int,
        tileLeft: Int,
        tileTop: Int,
        tileW: Int,
        tileH: Int,
        params: MotionBlurParams
    ): FloatArray {
        val p = params.sanitized()
        val out = FloatArray(tileW * tileH * 3)
        val maxSpanPx = (computeDiagonalPx(fullW, fullH) * p.distancePct * 0.5f * p.strength).coerceAtMost(MAX_TILE_HALO_PX.toFloat())
        val kernel = buildSymmetricMotionKernel(p.angleDeg, halfTaps = 6)
        for (ty in 0 until tileH) {
            val gy = (tileTop + ty).coerceIn(0, fullH - 1)
            for (tx in 0 until tileW) {
                val gx = (tileLeft + tx).coerceIn(0, fullW - 1)
                val baseIdx = (gy * fullW + gx) * 3
                val dstIdx = (ty * tileW + tx) * 3
                if (p.isNeutral() || maxSpanPx <= 0.25f) {
                    out[dstIdx] = fullImage[baseIdx]
                    out[dstIdx + 1] = fullImage[baseIdx + 1]
                    out[dstIdx + 2] = fullImage[baseIdx + 2]
                    continue
                }
                var sr = 0f; var sg = 0f; var sb = 0f
                for (tap in kernel) {
                    val sx = (gx + tap.dx * maxSpanPx).roundToInt().coerceIn(0, fullW - 1)
                    val sy = (gy + tap.dy * maxSpanPx).roundToInt().coerceIn(0, fullH - 1)
                    val sIdx = (sy * fullW + sx) * 3
                    sr += fullImage[sIdx] * tap.weight
                    sg += fullImage[sIdx + 1] * tap.weight
                    sb += fullImage[sIdx + 2] * tap.weight
                }
                out[dstIdx] = sr
                out[dstIdx + 1] = sg
                out[dstIdx + 2] = sb
            }
        }
        return out
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(edge1 - edge0, 1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
