package com.example.core.imaging

import android.content.Context
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Data-driven parameter preset for the HDR Scape multi-scale local tone mapping tool.
 * Loaded from `app/src/main/assets/styles/hdr_scape.json`.
 */
data class HdrScapeStyle(
    val id: String,
    val name: String,
    val compress: Float = 0.42f,
    val shadowLift: Float = 0.34f,
    val highlightPull: Float = 0.30f,
    val midDetail: Float = 0.28f,
    val fineDetail: Float = 0.22f,
    val edgeProtect: Float = 0.68f,
    val skinProtect: Float = 0.40f,
    val saturation: Float = 0.08f,
    val brightness: Float = 0.0f
) {
    fun allFinite(): Boolean = listOf(
        compress, shadowLift, highlightPull, midDetail, fineDetail,
        edgeProtect, skinProtect, saturation, brightness
    ).all { it.isFinite() }
}

data class HdrScapeParams(
    val styleId: String = DEFAULT_STYLE_ID,
    val strength: Float = DEFAULT_STRENGTH,
    val brightness: Float = 0f,
    val saturation: Float = 0f
) {
    fun sanitized(): HdrScapeParams = HdrScapeParams(
        styleId = styleId.trim().ifEmpty { DEFAULT_STYLE_ID },
        strength = strength.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: DEFAULT_STRENGTH,
        brightness = brightness.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        saturation = saturation.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
    )

    fun isNeutral(): Boolean {
        val s = sanitized()
        return s.strength < 0.0005f && abs(s.brightness) < 0.0005f && abs(s.saturation) < 0.0005f
    }

    fun toNodeParameters(): Map<String, NodeParamValue> {
        val s = sanitized()
        return mapOf(
            EditGraph.PARAM_STYLE_ID to NodeParamValue.StringValue(s.styleId),
            EditGraph.PARAM_STYLE_STRENGTH to NodeParamValue.FloatValue(s.strength),
            EditGraph.PARAM_STYLE_BRIGHTNESS to NodeParamValue.FloatValue(s.brightness),
            EditGraph.PARAM_STYLE_SATURATION to NodeParamValue.FloatValue(s.saturation)
        )
    }

    companion object {
        const val DEFAULT_STYLE_ID = "hdr_natural"
        const val DEFAULT_STRENGTH = 0f

        fun fromNode(node: EditNode): HdrScapeParams = HdrScapeParams(
            styleId = node.stringParam(EditGraph.PARAM_STYLE_ID, DEFAULT_STYLE_ID),
            strength = node.floatParam(EditGraph.PARAM_STYLE_STRENGTH, DEFAULT_STRENGTH),
            brightness = node.floatParam(EditGraph.PARAM_STYLE_BRIGHTNESS, 0f),
            saturation = node.floatParam(EditGraph.PARAM_STYLE_SATURATION, 0f)
        ).sanitized()
    }
}

object HdrScapeCatalog {
    private var cached: List<HdrScapeStyle>? = null

    val fallbackStyles: List<HdrScapeStyle> = listOf(
        HdrScapeStyle("hdr_natural", "Natural", 0.42f, 0.34f, 0.30f, 0.28f, 0.22f, 0.68f, 0.40f, 0.08f, 0.0f),
        HdrScapeStyle("hdr_people", "People", 0.36f, 0.32f, 0.24f, 0.16f, 0.10f, 0.80f, 0.92f, 0.04f, 0.03f),
        HdrScapeStyle("hdr_fine", "Fine", 0.50f, 0.38f, 0.36f, 0.30f, 0.52f, 0.72f, 0.35f, 0.10f, 0.0f),
        HdrScapeStyle("hdr_strong", "Strong", 0.76f, 0.58f, 0.54f, 0.64f, 0.48f, 0.65f, 0.20f, 0.22f, 0.02f)
    )

    fun styles(context: Context? = null): List<HdrScapeStyle> {
        cached?.let { return it }
        val parsed = runCatching {
            val raw = if (context != null) {
                context.assets.open("styles/hdr_scape.json").bufferedReader().use { it.readText() }
            } else {
                listOf(
                    File("app/src/main/assets/styles/hdr_scape.json"),
                    File("src/main/assets/styles/hdr_scape.json")
                ).firstOrNull { it.exists() }?.readText()
            }
            if (!raw.isNullOrBlank()) parseJson(raw) else emptyList()
        }.getOrDefault(emptyList())
        val resolved = if (parsed.isNotEmpty()) parsed else fallbackStyles
        cached = resolved
        return resolved
    }

    fun styleById(id: String?, context: Context? = null): HdrScapeStyle {
        val list = styles(context)
        return list.firstOrNull { it.id == id } ?: list.first()
    }

    fun parseJson(raw: String): List<HdrScapeStyle> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("styles") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                val name = o.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) continue
                add(
                    HdrScapeStyle(
                        id = id,
                        name = name,
                        compress = o.optDouble("compress", 0.42).toFloat(),
                        shadowLift = o.optDouble("shadowLift", 0.34).toFloat(),
                        highlightPull = o.optDouble("highlightPull", 0.30).toFloat(),
                        midDetail = o.optDouble("midDetail", 0.28).toFloat(),
                        fineDetail = o.optDouble("fineDetail", 0.22).toFloat(),
                        edgeProtect = o.optDouble("edgeProtect", 0.68).toFloat(),
                        skinProtect = o.optDouble("skinProtect", 0.40).toFloat(),
                        saturation = o.optDouble("saturation", 0.08).toFloat(),
                        brightness = o.optDouble("brightness", 0.0).toFloat()
                    )
                )
            }
        }
    }
}

/**
 * Pure-Kotlin reference implementation matching GLSL `applyHdrScape`.
 *
 * Uses a multi-scale perceptual luminance base/detail split (`pow(luma, 0.45)`),
 * strictly monotonic dynamic-range compression on the coarse base layer (preserving
 * linear highlights above 1.0), edge-aware bilateral halo protection, and skin-tone
 * attenuation for the People style.
 */
object HdrScapeEngine {

    const val MAX_DETAIL_OVERSHOOT = 0.08f

    /** Lightweight skin-tone likelihood estimate in linear RGB (matches GLSL `hdrSkinLikelihood`). */
    fun skinLikelihood(r: Float, g: Float, b: Float): Float {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        if (maxC < 0.01f) return 0f
        val chroma = (maxC - minC) / maxC
        // Warm skin hues have R >= G >= B with moderate chroma
        val rgOrder = smoothstep(-0.02f, 0.08f, r - g)
        val gbOrder = smoothstep(-0.02f, 0.08f, g - b)
        val rbSpread = smoothstep(0.03f, 0.22f, r - b)
        val chromaLow = smoothstep(0.08f, 0.24f, chroma)
        val chromaHigh = 1f - smoothstep(0.62f, 0.85f, chroma)
        return (rgOrder * gbOrder * rbSpread * chromaLow * chromaHigh).coerceIn(0f, 1f)
    }

    /**
     * Evaluates a single linear RGB pixel (values may exceed 1.0 in 16-bit HDR pipeline).
     * Exact identity when `strength == 0 && brightness == 0 && saturation == 0`.
     */
    fun applyPixelReference(
        rgb: FloatArray,
        fineBaseLinLuma: Float,
        medBaseLinLuma: Float,
        coarseBaseLinLuma: Float,
        style: HdrScapeStyle,
        params: HdrScapeParams
    ): FloatArray {
        val p = params.sanitized()
        if (p.isNeutral()) {
            return floatArrayOf(rgb[0], rgb[1], rgb[2])
        }
        val r = max(rgb[0], 0f)
        val g = max(rgb[1], 0f)
        val b = max(rgb[2], 0f)
        val s = p.strength

        val centerLinL = max(0.2126f * r + 0.7152f * g + 0.0722f * b, 1e-6f)
        val centerP = centerLinL.pow(0.45f)
        val fineP = max(fineBaseLinLuma, 1e-6f).pow(0.45f)
        val medP = max(medBaseLinLuma, 1e-6f).pow(0.45f)
        val coarseP = max(coarseBaseLinLuma, 1e-6f).pow(0.45f)

        // Strictly monotonic dynamic-range compression on the coarse base layer
        val pivot = 0.72f
        val effectiveCompress = (style.compress * 0.30f + style.highlightPull * 0.14f) * s
        val gamma = (1f - effectiveCompress).coerceIn(0.58f, 1f)
        val compressedBase = pivot * (max(coarseP, 1e-6f) / pivot).pow(gamma) +
            style.shadowLift * s * 0.06f * (1f - exp(-coarseP * 4.5f))

        // Edge-aware multi-scale detail decomposition (halo-protected)
        val dFine = centerP - fineP
        val dMed = fineP - medP
        val edgeMag = abs(dFine) + abs(dMed) * 0.65f
        val edgeW = exp(-edgeMag * (2.5f + style.edgeProtect * 11.0f))

        val skinW = skinLikelihood(r, g, b)
        val skinAtten = 1f - skinW * style.skinProtect * 0.72f

        val rawDetail = (dFine * style.fineDetail + dMed * style.midDetail) * edgeW * s * skinAtten
        val detailDelta = rawDetail.coerceIn(-MAX_DETAIL_OVERSHOOT, MAX_DETAIL_OVERSHOOT)

        // Blend coarse base shift with edge-preserving self-compression across strong step edges
        val compressedCenter = pivot * (max(centerP, 1e-6f) / pivot).pow(gamma) +
            style.shadowLift * s * 0.06f * (1f - exp(-centerP * 4.5f))
        val baseEdgeW = exp(-abs(coarseP - centerP) * (3.0f + style.edgeProtect * 10.0f))
        val baseShift = (compressedBase - coarseP) * baseEdgeW + (compressedCenter - centerP) * (1f - baseEdgeW)
        val targetP = max(centerP + baseShift + detailDelta, 1e-5f)
        val toneGain = (targetP / max(centerP, 1e-4f)).pow(2.2222f).coerceIn(0.20f, 4.0f)

        // Exposure / brightness offset
        val expGain = 2.0f.pow(p.brightness * 0.85f + style.brightness * s)
        val outGain = toneGain * expGain
        var outR = r * outGain
        var outG = g * outGain
        var outB = b * outGain

        // Saturation preserving linear headroom (> 1.0 allowed)
        val satAmt = (1f + p.saturation + style.saturation * s * (1f - skinW * style.skinProtect * 0.5f)).coerceAtLeast(0f)
        val outL = 0.2126f * outR + 0.7152f * outG + 0.0722f * outB
        outR = max(outL + (outR - outL) * satAmt, 0f)
        outG = max(outL + (outG - outL) * satAmt, 0f)
        outB = max(outL + (outB - outL) * satAmt, 0f)

        return floatArrayOf(outR, outG, outB)
    }

    /** Computes halo-safe bilateral multi-scale local averages for JVM tile-boundary equality tests. */
    fun evalTileReference(
        fullImageLuma: FloatArray,
        fullWidth: Int,
        fullHeight: Int,
        tileLeft: Int,
        tileTop: Int,
        tileWidth: Int,
        tileHeight: Int,
        style: HdrScapeStyle,
        params: HdrScapeParams
    ): FloatArray {
        val out = FloatArray(tileWidth * tileHeight)
        val sigma = (0.28f - style.edgeProtect * 0.16f).coerceIn(0.06f, 0.28f)
        for (ty in 0 until tileHeight) {
            val fy = (tileTop + ty).coerceIn(0, fullHeight - 1)
            for (tx in 0 until tileWidth) {
                val fx = (tileLeft + tx).coerceIn(0, fullWidth - 1)
                val c = fullImageLuma[fy * fullWidth + fx]
                val fine = sampleBilateralMean(fullImageLuma, fullWidth, fullHeight, fx, fy, 1, c, sigma)
                val med = sampleBilateralMean(fullImageLuma, fullWidth, fullHeight, fx, fy, 3, c, sigma)
                val coarse = sampleBilateralMean(fullImageLuma, fullWidth, fullHeight, fx, fy, 6, c, sigma)
                out[ty * tileWidth + tx] = applyPixelReference(
                    rgb = floatArrayOf(c, c, c),
                    fineBaseLinLuma = fine,
                    medBaseLinLuma = med,
                    coarseBaseLinLuma = coarse,
                    style = style,
                    params = params
                )[0]
            }
        }
        return out
    }

    private fun sampleBilateralMean(
        img: FloatArray,
        w: Int,
        h: Int,
        cx: Int,
        cy: Int,
        r: Int,
        centerLinLuma: Float,
        sigmaP: Float
    ): Float {
        val centerP = max(centerLinLuma, 1e-6f).pow(0.45f)
        val invTwoSigma2 = 1f / (2f * sigmaP * sigmaP).coerceAtLeast(1e-4f)
        var sum = 0f
        var wSum = 0f
        for (dy in -r..r) {
            val y = (cy + dy).coerceIn(0, h - 1)
            for (dx in -r..r) {
                val x = (cx + dx).coerceIn(0, w - 1)
                val v = img[y * w + x]
                val vp = max(v, 1e-6f).pow(0.45f)
                val diff = vp - centerP
                val weight = exp(-(diff * diff) * invTwoSigma2)
                sum += v * weight
                wSum += weight
            }
        }
        return if (wSum > 1e-6f) sum / wSum else centerLinLuma
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(edge1 - edge0, 1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
