package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow

enum class BrushAdjustMode(val id: String, val label: String) {
    DODGE_BURN("dodge_burn", "Dodge & Burn"),
    EXPOSURE("exposure", "Exposure"),
    TEMPERATURE("temperature", "Temperature"),
    SATURATION("saturation", "Saturation"),
    ERASER("eraser", "Eraser");

    companion object {
        fun fromId(id: String?): BrushAdjustMode =
            entries.firstOrNull { it.id == id } ?: DODGE_BURN
    }
}

data class BrushAdjustPoint(
    val u: Float,
    val v: Float
)

data class BrushAdjustStroke(
    val id: String,
    val mode: BrushAdjustMode,
    val strength: Float, // -1.0 .. +1.0 (e.g., -10/-5/+5/+10 mapped to -1.0/-0.5/+0.5/+1.0)
    val radius: Float,   // normalized to image min dimension (0.01..0.25)
    val softness: Float, // 0..1
    val flow: Float,     // 0.05..1
    val points: List<BrushAdjustPoint>
) {
    fun sanitized(): BrushAdjustStroke = copy(
        strength = strength.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0.5f,
        radius = radius.takeIf { it.isFinite() }?.coerceIn(0.01f, 0.25f) ?: 0.06f,
        softness = softness.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f,
        flow = flow.takeIf { it.isFinite() }?.coerceIn(0.05f, 1f) ?: 0.85f,
        points = points.map {
            BrushAdjustPoint(
                u = it.u.takeIf { v -> v.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
                v = it.v.takeIf { v -> v.isFinite() }?.coerceIn(0f, 1f) ?: 0f
            )
        }
    )
}

data class BrushAdjustParams(
    val activeMode: BrushAdjustMode = BrushAdjustMode.DODGE_BURN,
    val strengthStep: Int = 5, // -10, -5, +5, +10
    val radius: Float = 0.06f,
    val softness: Float = 0.5f,
    val flow: Float = 0.85f,
    val showOverlay: Boolean = false,
    val inverted: Boolean = false,
    val strokes: List<BrushAdjustStroke> = emptyList()
) {
    fun isNeutral(): Boolean = strokes.isEmpty() && !inverted

    fun toNodeParameters(): Map<String, NodeParamValue> = mapOf(
        EditGraph.PARAM_BRUSH_MODE to NodeParamValue.StringValue(activeMode.id),
        EditGraph.PARAM_BRUSH_STRENGTH_STEP to NodeParamValue.IntValue(strengthStep.coerceIn(-10, 10)),
        EditGraph.PARAM_BRUSH_RADIUS to NodeParamValue.FloatValue(radius.coerceIn(0.01f, 0.25f)),
        EditGraph.PARAM_BRUSH_SOFTNESS to NodeParamValue.FloatValue(softness.coerceIn(0f, 1f)),
        EditGraph.PARAM_BRUSH_FLOW to NodeParamValue.FloatValue(flow.coerceIn(0.05f, 1f)),
        EditGraph.PARAM_BRUSH_SHOW_OVERLAY to NodeParamValue.BoolValue(showOverlay),
        EditGraph.PARAM_BRUSH_INVERTED to NodeParamValue.BoolValue(inverted),
        EditGraph.PARAM_BRUSH_STROKES_JSON to NodeParamValue.StringValue(BrushAdjustEngine.encodeStrokes(strokes))
    )

    companion object {
        fun fromNode(node: EditNode): BrushAdjustParams {
            val modeId = (node.parameters[EditGraph.PARAM_BRUSH_MODE] as? NodeParamValue.StringValue)?.value
            val strokesJson = (node.parameters[EditGraph.PARAM_BRUSH_STROKES_JSON] as? NodeParamValue.StringValue)?.value
            return BrushAdjustParams(
                activeMode = BrushAdjustMode.fromId(modeId),
                strengthStep = node.intParam(EditGraph.PARAM_BRUSH_STRENGTH_STEP, 5).coerceIn(-10, 10),
                radius = node.floatParam(EditGraph.PARAM_BRUSH_RADIUS, 0.06f).coerceIn(0.01f, 0.25f),
                softness = node.floatParam(EditGraph.PARAM_BRUSH_SOFTNESS, 0.5f).coerceIn(0f, 1f),
                flow = node.floatParam(EditGraph.PARAM_BRUSH_FLOW, 0.85f).coerceIn(0.05f, 1f),
                showOverlay = node.boolParam(EditGraph.PARAM_BRUSH_SHOW_OVERLAY, false),
                inverted = node.boolParam(EditGraph.PARAM_BRUSH_INVERTED, false),
                strokes = BrushAdjustEngine.decodeStrokes(strokesJson)
            )
        }
    }
}

/**
 * Resolution-independent vector brush adjustment engine for Dodge & Burn, Exposure,
 * Temperature, Saturation, and Eraser. Evaluating directly in normalized full-image `(u, v)`
 * guarantees preview and tiled full-res export match identically across tile boundaries.
 */
object BrushAdjustEngine {

    val STRENGTH_STEPS = listOf(-10, -5, 5, 10)

    /** Encodes strokes into a compact zero-dependency representation safe inside `.pxe` JSON strings. */
    fun encodeStrokes(strokes: List<BrushAdjustStroke>): String {
        if (strokes.isEmpty()) return ""
        return strokes.joinToString("\n") { raw ->
            val s = raw.sanitized()
            val safeId = s.id.replace("|", "_").replace("\n", "_")
            val pts = s.points.joinToString(";") { "${it.u},${it.v}" }
            "$safeId|${s.mode.id}|${s.strength}|${s.radius}|${s.softness}|${s.flow}|$pts"
        }
    }

    fun decodeStrokes(encoded: String?): List<BrushAdjustStroke> {
        if (encoded.isNullOrBlank() || encoded == "[]") return emptyList()
        return encoded.lineSequence()
            .filter { it.isNotBlank() }
            .mapIndexedNotNull { idx, line ->
                val parts = line.split('|')
                if (parts.size < 7) return@mapIndexedNotNull null
                val pts = parts[6].split(';').mapNotNull { token ->
                    val xy = token.split(',')
                    if (xy.size < 2) return@mapNotNull null
                    val u = xy[0].toFloatOrNull() ?: return@mapNotNull null
                    val v = xy[1].toFloatOrNull() ?: return@mapNotNull null
                    BrushAdjustPoint(u, v)
                }
                if (pts.isEmpty()) return@mapIndexedNotNull null
                BrushAdjustStroke(
                    id = parts[0].ifBlank { "stroke_$idx" },
                    mode = BrushAdjustMode.fromId(parts[1]),
                    strength = parts[2].toFloatOrNull() ?: 0.5f,
                    radius = parts[3].toFloatOrNull() ?: 0.06f,
                    softness = parts[4].toFloatOrNull() ?: 0.5f,
                    flow = parts[5].toFloatOrNull() ?: 0.85f,
                    points = pts
                ).sanitized()
            }
            .toList()
    }

    /** Evaluates accumulated stroke adjustments at normalized `(u, v)` independent of resolution/tiles. */
    fun evaluateAtUv(
        u: Float,
        v: Float,
        imageAspect: Float,
        params: BrushAdjustParams
    ): FloatArray {
        val aspect = imageAspect.coerceAtLeast(0.1f)
        var dodgeBurn = 0f
        var exposure = 0f
        var temperature = 0f
        var saturation = 0f

        params.strokes.forEach { raw ->
            val s = raw.sanitized()
            val cov = strokeCoverage(u, v, aspect, s)
            if (cov <= 1e-5f) return@forEach
            val w = cov * s.flow
            when (s.mode) {
                BrushAdjustMode.DODGE_BURN -> dodgeBurn = (dodgeBurn + s.strength * w).coerceIn(-1f, 1f)
                BrushAdjustMode.EXPOSURE -> exposure = (exposure + s.strength * w).coerceIn(-1f, 1f)
                BrushAdjustMode.TEMPERATURE -> temperature = (temperature + s.strength * w).coerceIn(-1f, 1f)
                BrushAdjustMode.SATURATION -> saturation = (saturation + s.strength * w).coerceIn(-1f, 1f)
                BrushAdjustMode.ERASER -> {
                    val keep = (1f - w).coerceIn(0f, 1f)
                    dodgeBurn *= keep
                    exposure *= keep
                    temperature *= keep
                    saturation *= keep
                }
            }
        }
        return floatArrayOf(dodgeBurn, exposure, temperature, saturation)
    }

    fun applyPixelAtUv(
        rgb: FloatArray,
        u: Float,
        v: Float,
        imageAspect: Float,
        params: BrushAdjustParams
    ): FloatArray {
        val adj = evaluateAtUv(u, v, imageAspect, params)
        val db = if (params.inverted) -adj[0] else adj[0]
        val exp = if (params.inverted) -adj[1] else adj[1]
        val temp = if (params.inverted) -adj[2] else adj[2]
        val sat = if (params.inverted) -adj[3] else adj[3]
        if (abs(db) < 1e-5f && abs(exp) < 1e-5f && abs(temp) < 1e-5f && abs(sat) < 1e-5f) {
            return floatArrayOf(max(rgb[0], 0f), max(rgb[1], 0f), max(rgb[2], 0f))
        }
        var r = max(rgb[0], 0f) * 2f.pow(exp * 1.1f + db * 0.65f + temp * 0.25f)
        var g = max(rgb[1], 0f) * 2f.pow(exp * 1.1f + db * 0.65f)
        var b = max(rgb[2], 0f) * 2f.pow(exp * 1.1f + db * 0.65f - temp * 0.25f)
        if (abs(sat) > 1e-5f) {
            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val f = max(0f, 1f + sat)
            r = max(l + (r - l) * f, 0f)
            g = max(l + (g - l) * f, 0f)
            b = max(l + (b - l) * f, 0f)
        }
        return floatArrayOf(r, g, b)
    }

    fun strokeCoverage(u: Float, v: Float, aspect: Float, stroke: BrushAdjustStroke): Float {
        if (stroke.points.isEmpty()) return 0f
        var minDist = Float.MAX_VALUE
        val px = if (aspect >= 1f) u * aspect else u
        val py = if (aspect >= 1f) v else v / aspect

        if (stroke.points.size == 1) {
            val p0 = stroke.points[0]
            val p0x = if (aspect >= 1f) p0.u * aspect else p0.u
            val p0y = if (aspect >= 1f) p0.v else p0.v / aspect
            minDist = hypot(px - p0x, py - p0y)
        } else {
            for (i in 0 until stroke.points.lastIndex) {
                val a = stroke.points[i]
                val b = stroke.points[i + 1]
                val ax = if (aspect >= 1f) a.u * aspect else a.u
                val ay = if (aspect >= 1f) a.v else a.v / aspect
                val bx = if (aspect >= 1f) b.u * aspect else b.u
                val by = if (aspect >= 1f) b.v else b.v / aspect
                val d = distanceToSegment(px, py, ax, ay, bx, by)
                if (d < minDist) minDist = d
            }
        }
        val r = stroke.radius.coerceAtLeast(0.005f)
        if (minDist >= r) return 0f
        val inner = r * (1f - stroke.softness.coerceIn(0f, 1f))
        if (minDist <= inner) return 1f
        val t = ((minDist - inner) / max(r - inner, 1e-5f)).coerceIn(0f, 1f)
        return 1f - t * t * (3f - 2f * t)
    }

    private fun distanceToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        if (lenSq <= 1e-8f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
        val cx = ax + abx * t
        val cy = ay + aby * t
        return hypot(px - cx, py - cy)
    }

    fun undoLastStroke(params: BrushAdjustParams): BrushAdjustParams =
        if (params.strokes.isEmpty()) params else params.copy(strokes = params.strokes.dropLast(1))
}
