package com.example.core.imaging

import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.graph.EditSnapshot
import com.example.core.graph.NodeParamValue
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

enum class DoubleExposureFitMode(val key: String, val label: String) {
    FIT("fit", "Fit"),
    FILL("fill", "Fill");

    companion object {
        fun fromKey(key: String?): DoubleExposureFitMode =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: FILL
    }
}

data class DoubleExposureParams(
    val assetId: String = "",
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val scale: Float = 1.0f,
    val rotationDeg: Float = 0f,
    val flipHorizontal: Boolean = false,
    val fitMode: DoubleExposureFitMode = DoubleExposureFitMode.FILL,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val overlayAspect: Float = 1f
) {
    fun sanitized(): DoubleExposureParams = DoubleExposureParams(
        assetId = assetId.trim().take(128),
        centerX = centerX.takeIf { it.isFinite() }?.coerceIn(-1.5f, 2.5f) ?: 0.5f,
        centerY = centerY.takeIf { it.isFinite() }?.coerceIn(-1.5f, 2.5f) ?: 0.5f,
        scale = scale.takeIf { it.isFinite() }?.coerceIn(0.1f, 8.0f) ?: 1.0f,
        rotationDeg = rotationDeg.takeIf { it.isFinite() }?.let { ((it % 360f) + 540f) % 360f - 180f } ?: 0f,
        flipHorizontal = flipHorizontal,
        fitMode = fitMode,
        brightness = brightness.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        contrast = contrast.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        saturation = saturation.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        overlayAspect = overlayAspect.takeIf { it.isFinite() && it > 0.05f }?.coerceIn(0.05f, 20f) ?: 1f
    )

    val hasAsset: Boolean get() = assetId.isNotBlank()

    fun toNodeParameters(): Map<String, NodeParamValue> {
        val s = sanitized()
        return mapOf(
            EditGraph.PARAM_DBL_ASSET_ID to NodeParamValue.StringValue(s.assetId),
            EditGraph.PARAM_DBL_CENTER_X to NodeParamValue.FloatValue(s.centerX),
            EditGraph.PARAM_DBL_CENTER_Y to NodeParamValue.FloatValue(s.centerY),
            EditGraph.PARAM_DBL_SCALE to NodeParamValue.FloatValue(s.scale),
            EditGraph.PARAM_DBL_ROTATION_DEG to NodeParamValue.FloatValue(s.rotationDeg),
            EditGraph.PARAM_DBL_FLIP_H to NodeParamValue.BoolValue(s.flipHorizontal),
            EditGraph.PARAM_DBL_FIT_MODE to NodeParamValue.StringValue(s.fitMode.key),
            EditGraph.PARAM_DBL_BRIGHTNESS to NodeParamValue.FloatValue(s.brightness),
            EditGraph.PARAM_DBL_CONTRAST to NodeParamValue.FloatValue(s.contrast),
            EditGraph.PARAM_DBL_SATURATION to NodeParamValue.FloatValue(s.saturation),
            EditGraph.PARAM_DBL_ASPECT to NodeParamValue.FloatValue(s.overlayAspect)
        )
    }

    companion object {
        fun fromNode(node: EditNode): DoubleExposureParams = DoubleExposureParams(
            assetId = node.stringParam(EditGraph.PARAM_DBL_ASSET_ID, ""),
            centerX = node.floatParam(EditGraph.PARAM_DBL_CENTER_X, 0.5f),
            centerY = node.floatParam(EditGraph.PARAM_DBL_CENTER_Y, 0.5f),
            scale = node.floatParam(EditGraph.PARAM_DBL_SCALE, 1.0f),
            rotationDeg = node.floatParam(EditGraph.PARAM_DBL_ROTATION_DEG, 0f),
            flipHorizontal = node.boolParam(EditGraph.PARAM_DBL_FLIP_H, false),
            fitMode = DoubleExposureFitMode.fromKey(node.stringParam(EditGraph.PARAM_DBL_FIT_MODE, "fill")),
            brightness = node.floatParam(EditGraph.PARAM_DBL_BRIGHTNESS, 0f),
            contrast = node.floatParam(EditGraph.PARAM_DBL_CONTRAST, 0f),
            saturation = node.floatParam(EditGraph.PARAM_DBL_SATURATION, 0f),
            overlayAspect = node.floatParam(EditGraph.PARAM_DBL_ASPECT, 1f)
        ).sanitized()
    }
}

/**
 * Pure-Kotlin reference engine for Double Exposure blending, transform mapping,
 * overlay tone adjustment, and orphan asset reference collection.
 */
object DoubleExposureEngine {

    val DOUBLE_EXPOSURE_BLEND_MODES: List<BlendMode> = listOf(
        BlendMode.LIGHTEN,
        BlendMode.DARKEN,
        BlendMode.SCREEN,
        BlendMode.MULTIPLY,
        BlendMode.OVERLAY,
        BlendMode.SOFT_LIGHT,
        BlendMode.ADD,
        BlendMode.SUBTRACT,
        BlendMode.DIFFERENCE
    )

    /** Maps a normalized canvas UV `(fullU, fullV)` into the overlay image UV, or null if outside. */
    fun sampleUvForTransform(
        fullU: Float,
        fullV: Float,
        baseAspect: Float,
        params: DoubleExposureParams
    ): Pair<Float, Float>? {
        val p = params.sanitized()
        val bAsp = baseAspect.coerceIn(0.05f, 20f)
        val oAsp = p.overlayAspect.coerceIn(0.05f, 20f)

        // Offset from overlay center in aspect-corrected isotropic metric space
        var dx = (fullU - p.centerX) * bAsp
        var dy = (fullV - p.centerY)

        // Inverse rotation
        val rad = (-p.rotationDeg * Math.PI / 180.0).toFloat()
        val c = cos(rad)
        val s = sin(rad)
        val rx = dx * c - dy * s
        val ry = dx * s + dy * c

        // Fit/Fill base half-extents in isotropic space (where base height = 1.0, base width = bAsp)
        val fitScale = if (p.fitMode == DoubleExposureFitMode.FIT) {
            min(bAsp / oAsp, 1f)
        } else {
            max(bAsp / oAsp, 1f)
        }
        val halfH = 0.5f * fitScale * p.scale
        val halfW = halfH * oAsp

        if (halfW < 1e-5f || halfH < 1e-5f) return null
        var ou = rx / (2f * halfW) + 0.5f
        val ov = ry / (2f * halfH) + 0.5f
        if (p.flipHorizontal) {
            ou = 1f - ou
        }
        return if (ou < 0f || ou > 1f || ov < 0f || ov > 1f) null else (ou to ov)
    }

    /** Adjusts second-photo linear RGB with Brightness, Contrast, and Saturation. */
    fun adjustOverlayPixel(rgb: FloatArray, params: DoubleExposureParams): FloatArray {
        val p = params.sanitized()
        var r = max(rgb[0], 0f)
        var g = max(rgb[1], 0f)
        var b = max(rgb[2], 0f)

        val expGain = 2f.pow(p.brightness * 1.25f)
        r *= expGain
        g *= expGain
        b *= expGain

        if (abs(p.contrast) > 1e-4f) {
            val conPow = 2f.pow(p.contrast * 0.75f)
            r = 0.18f * (max(r, 1e-5f) / 0.18f).pow(conPow)
            g = 0.18f * (max(g, 1e-5f) / 0.18f).pow(conPow)
            b = 0.18f * (max(b, 1e-5f) / 0.18f).pow(conPow)
        }

        val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val satAmt = max(0f, 1f + p.saturation)
        return floatArrayOf(
            max(l + (r - l) * satAmt, 0f),
            max(l + (g - l) * satAmt, 0f),
            max(l + (b - l) * satAmt, 0f)
        )
    }

    /** CPU reference blend matching GLSL `applyBlend(base, top, mode)` for all 12 modes. */
    fun blendPixelReference(base: FloatArray, top: FloatArray, mode: BlendMode): FloatArray {
        val br = base[0]; val bg = base[1]; val bb = base[2]
        val tr = top[0]; val tg = top[1]; val tb = top[2]
        val bcR = br.coerceIn(0f, 1f); val bcG = bg.coerceIn(0f, 1f); val bcB = bb.coerceIn(0f, 1f)
        val tcR = tr.coerceIn(0f, 1f); val tcG = tg.coerceIn(0f, 1f); val tcB = tb.coerceIn(0f, 1f)

        return when (mode) {
            BlendMode.NORMAL -> floatArrayOf(tr, tg, tb)
            BlendMode.MULTIPLY -> floatArrayOf(br * tr, bg * tg, bb * tb)
            BlendMode.SCREEN -> floatArrayOf(
                1f - (1f - bcR) * (1f - tcR),
                1f - (1f - bcG) * (1f - tcG),
                1f - (1f - bcB) * (1f - tcB)
            )
            BlendMode.OVERLAY -> floatArrayOf(
                overlayCh(bcR, tcR),
                overlayCh(bcG, tcG),
                overlayCh(bcB, tcB)
            )
            BlendMode.SOFT_LIGHT -> floatArrayOf(
                (1f - 2f * tcR) * bcR * bcR + 2f * tcR * bcR,
                (1f - 2f * tcG) * bcG * bcG + 2f * tcG * bcG,
                (1f - 2f * tcB) * bcB * bcB + 2f * tcB * bcB
            )
            BlendMode.LUMINOSITY -> {
                val baseL = max(0.2126f * br + 0.7152f * bg + 0.0722f * bb, 0.0005f)
                val topL = max(0.2126f * tr + 0.7152f * tg + 0.0722f * tb, 0f)
                val ratio = (topL / baseL).coerceIn(0f, 8f)
                floatArrayOf(br * ratio, bg * ratio, bb * ratio)
            }
            BlendMode.COLOR -> {
                val baseL = max(0.2126f * br + 0.7152f * bg + 0.0722f * bb, 0f)
                val topL = max(0.2126f * tr + 0.7152f * tg + 0.0722f * tb, 0.0005f)
                val ratio = (baseL / topL).coerceIn(0f, 8f)
                floatArrayOf(tr * ratio, tg * ratio, tb * ratio)
            }
            BlendMode.LIGHTEN -> floatArrayOf(max(br, tr), max(bg, tg), max(bb, tb))
            BlendMode.DARKEN -> floatArrayOf(min(br, tr), min(bg, tg), min(bb, tb))
            BlendMode.ADD -> floatArrayOf(max(br + tr, 0f), max(bg + tg, 0f), max(bb + tb, 0f))
            BlendMode.SUBTRACT -> floatArrayOf(max(br - tr, 0f), max(bg - tg, 0f), max(bb - tb, 0f))
            BlendMode.DIFFERENCE -> floatArrayOf(abs(br - tr), abs(bg - tg), abs(bb - tb))
        }
    }

    /** Collects all Double Exposure asset IDs still referenced by a graph and its snapshots. */
    fun collectReferencedAssetIds(
        graphs: Collection<EditGraph>,
        snapshots: Collection<EditSnapshot> = emptyList()
    ): Set<String> {
        val ids = LinkedHashSet<String>()
        fun scan(g: EditGraph) {
            g.nodes.forEach { node ->
                if (node.kind == EditNodeKind.DOUBLE_EXPOSURE) {
                    val id = node.stringParam(EditGraph.PARAM_DBL_ASSET_ID, "").trim()
                    if (id.isNotEmpty()) ids.add(id)
                }
            }
        }
        graphs.forEach(::scan)
        snapshots.forEach { scan(it.graph) }
        return ids
    }

    /** Collects Double Exposure asset IDs from a single graph and its snapshots. */
    fun hasDoubleExposureAsset(graph: EditGraph): Boolean =
        graph.nodes.any {
            it.kind == EditNodeKind.DOUBLE_EXPOSURE &&
                it.stringParam(EditGraph.PARAM_DBL_ASSET_ID, "").isNotBlank()
        }

    /** Deterministic per-tile evaluator for JVM tile-boundary tests. */
    fun evalTileReference(
        baseRgb: FloatArray,
        overlayRgb: FloatArray,
        baseW: Int,
        baseH: Int,
        overlayW: Int,
        overlayH: Int,
        tileLeft: Int,
        tileTop: Int,
        tileW: Int,
        tileH: Int,
        params: DoubleExposureParams,
        blendMode: BlendMode,
        opacity: Float,
        assetPresent: Boolean = true
    ): FloatArray {
        val out = FloatArray(tileW * tileH * 3)
        val op = opacity.coerceIn(0f, 1f)
        val baseAspect = baseW.toFloat() / max(baseH, 1)
        for (ty in 0 until tileH) {
            val fy = tileTop + ty
            val fv = (fy + 0.5f) / baseH
            for (tx in 0 until tileW) {
                val fx = tileLeft + tx
                val fu = (fx + 0.5f) / baseW
                val bIdx = (fy * baseW + fx) * 3
                val oIdx = (ty * tileW + tx) * 3
                val bPx = floatArrayOf(baseRgb[bIdx], baseRgb[bIdx + 1], baseRgb[bIdx + 2])
                if (!assetPresent || op < 1e-4f) {
                    out[oIdx] = bPx[0]; out[oIdx + 1] = bPx[1]; out[oIdx + 2] = bPx[2]
                    continue
                }
                val uv = sampleUvForTransform(fu, fv, baseAspect, params)
                if (uv == null) {
                    out[oIdx] = bPx[0]; out[oIdx + 1] = bPx[1]; out[oIdx + 2] = bPx[2]
                    continue
                }
                val ox = (uv.first * (overlayW - 1)).toInt().coerceIn(0, overlayW - 1)
                val oy = (uv.second * (overlayH - 1)).toInt().coerceIn(0, overlayH - 1)
                val sIdx = (oy * overlayW + ox) * 3
                val rawTop = floatArrayOf(overlayRgb[sIdx], overlayRgb[sIdx + 1], overlayRgb[sIdx + 2])
                val adjTop = adjustOverlayPixel(rawTop, params)
                val blended = blendPixelReference(bPx, adjTop, blendMode)
                out[oIdx] = bPx[0] + (blended[0] - bPx[0]) * op
                out[oIdx + 1] = bPx[1] + (blended[1] - bPx[1]) * op
                out[oIdx + 2] = bPx[2] + (blended[2] - bPx[2]) * op
            }
        }
        return out
    }

    private fun overlayCh(b: Float, t: Float): Float =
        if (b < 0.5f) 2f * b * t else 1f - 2f * (1f - b) * (1f - t)
}
