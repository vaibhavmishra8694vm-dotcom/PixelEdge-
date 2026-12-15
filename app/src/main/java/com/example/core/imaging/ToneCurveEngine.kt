package com.example.core.imaging

import com.example.core.graph.EditGraph
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Editable tone-curve channel inside a [com.example.core.graph.EditNodeKind.CURVE] node.
 */
enum class CurveChannel(
    val displayName: String,
    val shortLabel: String,
    val paramKey: String
) {
    MASTER("Master", "RGB", EditGraph.PARAM_CURVE_MASTER),
    RED("Red", "R", EditGraph.PARAM_CURVE_RED),
    GREEN("Green", "G", EditGraph.PARAM_CURVE_GREEN),
    BLUE("Blue", "B", EditGraph.PARAM_CURVE_BLUE)
}

/**
 * Normalized 2D control knot in `[0, 1] x [0, 1]` for a spline tone curve.
 */
data class CurvePoint(
    val x: Float,
    val y: Float
)

/**
 * Input/Output levels and midtone gamma descriptor with safe mathematical bounds.
 */
data class LevelsParams(
    val inputBlack: Float = 0f,
    val inputWhite: Float = 1f,
    val midtoneGamma: Float = 1f,
    val outputBlack: Float = 0f,
    val outputWhite: Float = 1f
) {
    fun sanitized(): LevelsParams {
        val safeInBlack = sanitizeUnit(inputBlack, 0f).coerceIn(0f, 1f - MIN_LEVEL_SPAN)
        val safeInWhite = sanitizeUnit(inputWhite, 1f).coerceIn(safeInBlack + MIN_LEVEL_SPAN, 1f)
        val safeGamma = (if (midtoneGamma.isFinite()) midtoneGamma else 1f)
            .coerceIn(MIN_GAMMA, MAX_GAMMA)
        val safeOutBlack = sanitizeUnit(outputBlack, 0f)
        val safeOutWhite = sanitizeUnit(outputWhite, 1f)
        return LevelsParams(
            inputBlack = safeInBlack,
            inputWhite = safeInWhite,
            midtoneGamma = safeGamma,
            outputBlack = safeOutBlack,
            outputWhite = safeOutWhite
        )
    }

    fun isIdentity(): Boolean {
        val s = sanitized()
        return abs(s.inputBlack) < EPS &&
            abs(s.inputWhite - 1f) < EPS &&
            abs(s.midtoneGamma - 1f) < EPS &&
            abs(s.outputBlack) < EPS &&
            abs(s.outputWhite - 1f) < EPS
    }

    companion object {
        const val MIN_LEVEL_SPAN = 0.05f
        const val MIN_GAMMA = 0.25f
        const val MAX_GAMMA = 4.0f
        private const val EPS = 0.0005f

        private fun sanitizeUnit(value: Float, fallback: Float): Float =
            if (value.isFinite()) value.coerceIn(0f, 1f) else fallback
    }
}

/**
 * Fritsch-Carlson monotone piecewise cubic Hermite spline.
 * Preserves local monotonicity so tone curves never overshoot, fold, or emit NaN/Inf.
 */
class MonotoneCubicSpline(
    val points: List<CurvePoint>,
    private val tangents: FloatArray
) {
    fun evaluate(xRaw: Float): Float {
        if (!xRaw.isFinite()) return 0f
        val x = xRaw.coerceIn(0f, 1f)
        if (points.isEmpty()) return x
        if (points.size == 1) return points[0].y.coerceIn(0f, 1f)
        if (x <= points.first().x) return points.first().y.coerceIn(0f, 1f)
        if (x >= points.last().x) return points.last().y.coerceIn(0f, 1f)

        // Binary search segment [i, i + 1]
        var low = 0
        var high = points.lastIndex - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val px = points[mid].x
            val nx = points[mid + 1].x
            if (x < px) {
                high = mid - 1
            } else if (x > nx) {
                low = mid + 1
            } else {
                low = mid
                break
            }
        }
        val i = low.coerceIn(0, points.lastIndex - 1)
        val p0 = points[i]
        val p1 = points[i + 1]
        val h = (p1.x - p0.x).coerceAtLeast(1e-6f)
        val t = ((x - p0.x) / h).coerceIn(0f, 1f)
        val t2 = t * t
        val t3 = t2 * t

        val h00 = 2f * t3 - 3f * t2 + 1f
        val h10 = t3 - 2f * t2 + t
        val h01 = -2f * t3 + 3f * t2
        val h11 = t3 - t2

        val y = h00 * p0.y + h10 * h * tangents[i] + h01 * p1.y + h11 * h * tangents[i + 1]
        return if (y.isFinite()) y.coerceIn(0f, 1f) else x
    }
}

/**
 * Pure-Kotlin spline curve & levels math engine + 256-entry RGBA GPU LUT baker.
 */
object ToneCurveEngine {

    const val LUT_SIZE = 256
    const val MIN_POINT_GAP = 0.015f
    const val MAX_CURVE_POINTS = 16

    fun defaultFivePointCurve(): List<CurvePoint> = listOf(
        CurvePoint(0.00f, 0.00f),
        CurvePoint(0.25f, 0.25f),
        CurvePoint(0.50f, 0.50f),
        CurvePoint(0.75f, 0.75f),
        CurvePoint(1.00f, 1.00f)
    )

    fun isIdentityCurve(points: List<CurvePoint>): Boolean {
        val clean = sanitizePoints(points)
        return clean.all { abs(it.y - it.x) < 0.001f }
    }

    fun encodePoints(points: List<CurvePoint>): List<Float> {
        val clean = sanitizePoints(points)
        val flat = ArrayList<Float>(clean.size * 2)
        for (pt in clean) {
            flat.add(pt.x)
            flat.add(pt.y)
        }
        return flat
    }

    fun decodePoints(raw: List<Float>?): List<CurvePoint> {
        if (raw == null || raw.size < 4 || raw.size % 2 != 0) {
            return defaultFivePointCurve()
        }
        val parsed = ArrayList<CurvePoint>(raw.size / 2)
        var i = 0
        while (i + 1 < raw.size) {
            val x = raw[i]
            val y = raw[i + 1]
            if (x.isFinite() && y.isFinite()) {
                parsed.add(CurvePoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f)))
            }
            i += 2
        }
        return sanitizePoints(parsed)
    }

    /**
     * Sorts control points strictly ascending in X, enforces minimum horizontal separation
     * so splines never fold or divide by zero, and clamps all coordinates to `[0, 1]`.
     */
    fun sanitizePoints(rawPoints: List<CurvePoint>): List<CurvePoint> {
        val finite = rawPoints
            .filter { it.x.isFinite() && it.y.isFinite() }
            .map { CurvePoint(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) }
            .sortedBy { it.x }

        if (finite.size < 2) {
            return defaultFivePointCurve()
        }

        val deduped = ArrayList<CurvePoint>(finite.size.coerceAtMost(MAX_CURVE_POINTS))
        for (pt in finite) {
            if (deduped.isEmpty()) {
                deduped.add(pt)
            } else {
                val prev = deduped.last()
                if (pt.x - prev.x < MIN_POINT_GAP - 1e-4f) {
                    // Replace interior duplicate with latest Y, preserving outer X anchor
                    deduped[deduped.lastIndex] = CurvePoint(prev.x, pt.y)
                } else if (deduped.size < MAX_CURVE_POINTS) {
                    deduped.add(pt)
                }
            }
        }

        if (deduped.size < 2) {
            val y0 = deduped.firstOrNull()?.y ?: 0f
            return listOf(CurvePoint(0f, y0), CurvePoint(1f, 1f))
        }
        // Keep endpoints safely anchored at 0 and 1 so full tonal range is always covered
        deduped[0] = deduped[0].copy(x = 0f)
        deduped[deduped.lastIndex] = deduped.last().copy(x = 1f)
        return deduped
    }

    /**
     * Updates a specific control point safely without allowing it to cross neighboring X knots.
     */
    fun movePoint(
        points: List<CurvePoint>,
        index: Int,
        newX: Float,
        newY: Float
    ): List<CurvePoint> {
        val clean = sanitizePoints(points).toMutableList()
        if (index !in clean.indices) return clean
        val safeY = if (newY.isFinite()) newY.coerceIn(0f, 1f) else clean[index].y
        val clampedX = when (index) {
            0 -> 0f
            clean.lastIndex -> 1f
            else -> {
                val safeGap = MIN_POINT_GAP + 0.001f
                val minX = clean[index - 1].x + safeGap
                val maxX = clean[index + 1].x - safeGap
                val safeX = if (newX.isFinite()) newX else clean[index].x
                if (minX <= maxX) safeX.coerceIn(minX, maxX) else clean[index].x
            }
        }
        clean[index] = CurvePoint(clampedX, safeY)
        return clean
    }

    /**
     * Inserts a new interior knot or snaps to an existing nearby knot within [snapRadiusX].
     */
    fun upsertPoint(
        points: List<CurvePoint>,
        x: Float,
        y: Float,
        snapRadiusX: Float = 0.045f
    ): Pair<List<CurvePoint>, Int> {
        val clean = sanitizePoints(points)
        val safeX = if (x.isFinite()) x.coerceIn(0f, 1f) else 0.5f
        val safeY = if (y.isFinite()) y.coerceIn(0f, 1f) else 0.5f

        val nearestIdx = clean.indices.minByOrNull { abs(clean[it].x - safeX) } ?: 0
        if (abs(clean[nearestIdx].x - safeX) <= snapRadiusX || clean.size >= MAX_CURVE_POINTS) {
            return movePoint(clean, nearestIdx, safeX, safeY) to nearestIdx
        }

        val updated = (clean + CurvePoint(safeX, safeY)).sortedBy { it.x }
        val sanitized = sanitizePoints(updated)
        val insertedIdx = sanitized.indices.minByOrNull { abs(sanitized[it].x - safeX) } ?: 0
        return sanitized to insertedIdx
    }

    /**
     * Removes an interior knot (never removes the 0.0 or 1.0 endpoints).
     */
    fun removeInteriorPoint(points: List<CurvePoint>, index: Int): List<CurvePoint> {
        val clean = sanitizePoints(points)
        if (clean.size <= 2 || index <= 0 || index >= clean.lastIndex) return clean
        return clean.filterIndexed { idx, _ -> idx != index }
    }

    /**
     * Builds a Fritsch-Carlson monotone cubic spline from sanitized [points].
     */
    fun buildSpline(points: List<CurvePoint>): MonotoneCubicSpline {
        val pts = sanitizePoints(points)
        val n = pts.size
        val m = FloatArray(n)
        if (n == 2) {
            val slope = (pts[1].y - pts[0].y) / (pts[1].x - pts[0].x).coerceAtLeast(1e-6f)
            m[0] = slope
            m[1] = slope
            return MonotoneCubicSpline(pts, m)
        }

        val dx = FloatArray(n - 1)
        val secant = FloatArray(n - 1)
        for (i in 0 until n - 1) {
            dx[i] = (pts[i + 1].x - pts[i].x).coerceAtLeast(1e-6f)
            secant[i] = (pts[i + 1].y - pts[i].y) / dx[i]
        }

        m[0] = secant[0]
        m[n - 1] = secant[n - 2]
        for (i in 1 until n - 1) {
            if (secant[i - 1] * secant[i] <= 0f) {
                m[i] = 0f
            } else {
                m[i] = 0.5f * (secant[i - 1] + secant[i])
            }
        }

        // Fritsch-Carlson monotonicity constraint (alpha^2 + beta^2 <= 9)
        for (i in 0 until n - 1) {
            val d = secant[i]
            if (abs(d) < 1e-6f) {
                m[i] = 0f
                m[i + 1] = 0f
            } else {
                val alpha = m[i] / d
                val beta = m[i + 1] / d
                if (alpha < 0f || beta < 0f) {
                    m[i] = 0f
                    m[i + 1] = 0f
                } else {
                    val norm = hypot(alpha.toDouble(), beta.toDouble()).toFloat()
                    if (norm > 3f) {
                        val tau = 3f / norm
                        m[i] = tau * alpha * d
                        m[i + 1] = tau * beta * d
                    }
                }
            }
        }
        return MonotoneCubicSpline(pts, m)
    }

    fun evaluateLevel(value: Float, levels: LevelsParams): Float {
        if (!value.isFinite()) return 0f
        val s = levels.sanitized()
        val span = (s.inputWhite - s.inputBlack).coerceAtLeast(LevelsParams.MIN_LEVEL_SPAN)
        val normalized = ((value - s.inputBlack) / span).coerceIn(0f, 1f)
        val gammaAdjusted = if (normalized <= 0f) {
            0f
        } else {
            normalized.pow(1f / s.midtoneGamma).coerceIn(0f, 1f)
        }
        val out = s.outputBlack + gammaAdjusted * (s.outputWhite - s.outputBlack)
        return if (out.isFinite()) out.coerceIn(0f, 1f) else 0f
    }

    /**
     * Bakes a 256-entry RGBA float LUT (`256 * 4 = 1024` floats) combining Levels, Master Luma/Value
     * curve, and per-channel Red/Green/Blue curves for 16-bit GPU texture lookup.
     */
    fun bakeCombinedLut256(
        masterPoints: List<CurvePoint>,
        redPoints: List<CurvePoint>,
        greenPoints: List<CurvePoint>,
        bluePoints: List<CurvePoint>,
        levels: LevelsParams
    ): FloatArray {
        val safeLevels = levels.sanitized()
        val masterSpline = buildSpline(masterPoints)
        val redSpline = buildSpline(redPoints)
        val greenSpline = buildSpline(greenPoints)
        val blueSpline = buildSpline(bluePoints)

        val lut = FloatArray(LUT_SIZE * 4)
        for (i in 0 until LUT_SIZE) {
            val t = i.toFloat() / (LUT_SIZE - 1).toFloat()
            val leveled = evaluateLevel(t, safeLevels)
            val m = masterSpline.evaluate(leveled)
            val r = redSpline.evaluate(m)
            val g = greenSpline.evaluate(m)
            val b = blueSpline.evaluate(m)
            val base = i * 4
            lut[base] = r
            lut[base + 1] = g
            lut[base + 2] = b
            lut[base + 3] = m
        }
        return lut
    }
}
