package com.example.core.imaging

import android.content.Context
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Shared style preset descriptor parsed from `assets/styles/` JSON files.
 * All numeric coefficients are strictly finite and brand-free.
 */
data class StyleToolPreset(
    val id: String,
    val name: String,
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val fade: Float = 0f,
    val localContrast: Float = 0f,
    val shadowLift: Float = 0f,
    val highlightPull: Float = 0f,
    val tintR: Float = 1f,
    val tintG: Float = 1f,
    val tintB: Float = 1f,
    val shadowTintR: Float = 0f,
    val shadowTintG: Float = 0f,
    val shadowTintB: Float = 0f,
    val leakR: Float = 1f,
    val leakG: Float = 0.5f,
    val leakB: Float = 0.2f,
    val textureScale: Float = 1f,
    val mixR: Float = 0.2126f,
    val mixG: Float = 0.7152f,
    val mixB: Float = 0.0722f,
    val grain: Float = 0f,
    val glow: Float = 0f,
    val warmth: Float = 0f
) {
    fun allFinite(): Boolean = listOf(
        exposure, contrast, saturation, fade, localContrast, shadowLift, highlightPull,
        tintR, tintG, tintB, shadowTintR, shadowTintG, shadowTintB,
        leakR, leakG, leakB, textureScale, mixR, mixG, mixB, grain, glow, warmth
    ).all { it.isFinite() }
}

/**
 * Loads and caches built-in style preset tables for Drama, Vintage, Retro Lux, Grunge,
 * Black and White, Noir, and Glamour Glow from `assets/styles/`.
 */
object StyleToolCatalog {
    private val cache = ConcurrentHashMap<EditNodeKind, List<StyleToolPreset>>()

    fun assetFileForKind(kind: EditNodeKind): String? = when (kind) {
        EditNodeKind.DRAMA -> "styles/drama.json"
        EditNodeKind.VINTAGE -> "styles/vintage.json"
        EditNodeKind.RETRO_LUX -> "styles/retrolux.json"
        EditNodeKind.GRUNGE -> "styles/grunge.json"
        EditNodeKind.BLACK_WHITE -> "styles/black_white.json"
        EditNodeKind.NOIR -> "styles/noir.json"
        EditNodeKind.GLAMOUR_GLOW -> "styles/glamour_glow.json"
        else -> null
    }

    fun stylesForKind(kind: EditNodeKind, context: Context? = null): List<StyleToolPreset> {
        cache[kind]?.let { return it }
        val assetPath = assetFileForKind(kind) ?: return emptyList()
        val parsed = runCatching {
            val raw = if (context != null) {
                context.assets.open(assetPath).bufferedReader().use { it.readText() }
            } else {
                val candidates = listOf(
                    java.io.File("app/src/main/assets/$assetPath"),
                    java.io.File("src/main/assets/$assetPath")
                )
                candidates.firstOrNull { it.exists() }?.readText()
            }
            if (!raw.isNullOrBlank()) parseJson(raw) else emptyList()
        }.getOrDefault(emptyList())
        val resolved = if (parsed.isNotEmpty()) parsed else fallbackStyles(kind)
        if (resolved.isNotEmpty()) {
            return cache.putIfAbsent(kind, resolved) ?: resolved
        }
        return resolved
    }

    fun presetById(kind: EditNodeKind, id: String?, context: Context? = null): StyleToolPreset {
        val list = stylesForKind(kind, context)
        if (list.isEmpty()) return StyleToolPreset(id = "default", name = "Default")
        return list.firstOrNull { it.id == id } ?: list.first()
    }

    fun parseJson(raw: String): List<StyleToolPreset> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("styles") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                val name = o.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) continue
                add(
                    StyleToolPreset(
                        id = id,
                        name = name,
                        exposure = o.optDouble("exposure", 0.0).toFloat(),
                        contrast = o.optDouble("contrast", o.optDouble("toneContrast", 0.0)).toFloat(),
                        saturation = o.optDouble("saturation", 0.0).toFloat(),
                        fade = o.optDouble("fade", 0.0).toFloat(),
                        localContrast = o.optDouble("localContrast", 0.0).toFloat(),
                        shadowLift = o.optDouble("shadowLift", 0.0).toFloat(),
                        highlightPull = o.optDouble("highlightPull", 0.0).toFloat(),
                        tintR = o.optDouble("tintR", 1.0).toFloat(),
                        tintG = o.optDouble("tintG", 1.0).toFloat(),
                        tintB = o.optDouble("tintB", 1.0).toFloat(),
                        shadowTintR = o.optDouble("shadowTintR", 0.0).toFloat(),
                        shadowTintG = o.optDouble("shadowTintG", 0.0).toFloat(),
                        shadowTintB = o.optDouble("shadowTintB", 0.0).toFloat(),
                        leakR = o.optDouble("leakR", 1.0).toFloat(),
                        leakG = o.optDouble("leakG", 0.5).toFloat(),
                        leakB = o.optDouble("leakB", 0.2).toFloat(),
                        textureScale = o.optDouble("textureScale", 1.0).toFloat(),
                        mixR = o.optDouble("mixR", 0.2126).toFloat(),
                        mixG = o.optDouble("mixG", 0.7152).toFloat(),
                        mixB = o.optDouble("mixB", 0.0722).toFloat(),
                        grain = o.optDouble("grain", 0.0).toFloat(),
                        glow = o.optDouble("glow", 0.0).toFloat(),
                        warmth = o.optDouble("warmth", 0.0).toFloat()
                    )
                )
            }
        }
    }

    internal fun clearCacheForTest() {
        cache.clear()
    }

    private fun fallbackStyles(kind: EditNodeKind): List<StyleToolPreset> = when (kind) {
        EditNodeKind.DRAMA -> listOf(
            StyleToolPreset("drama_1", "Drama 1", localContrast = 0.65f, contrast = 0.22f, exposure = -0.05f, saturation = -0.18f, shadowLift = 0.08f, highlightPull = -0.22f, tintR = 0.98f, tintG = 1f, tintB = 1.03f),
            StyleToolPreset("drama_2", "Drama 2", localContrast = 0.88f, contrast = 0.34f, exposure = -0.10f, saturation = -0.28f, shadowLift = 0.06f, highlightPull = -0.34f, tintR = 0.96f, tintG = 0.99f, tintB = 1.06f),
            StyleToolPreset("bright_1", "Bright 1", localContrast = 0.48f, contrast = 0.14f, exposure = 0.24f, saturation = 0.08f, shadowLift = 0.16f, highlightPull = -0.18f, tintR = 1.02f, tintG = 1.01f, tintB = 0.98f),
            StyleToolPreset("bright_2", "Bright 2", localContrast = 0.72f, contrast = 0.20f, exposure = 0.36f, saturation = 0.12f, shadowLift = 0.22f, highlightPull = -0.24f, tintR = 1.04f, tintG = 1.02f, tintB = 0.97f),
            StyleToolPreset("dark_1", "Dark 1", localContrast = 0.74f, contrast = 0.30f, exposure = -0.32f, saturation = -0.22f, shadowLift = -0.05f, highlightPull = -0.28f, tintR = 0.95f, tintG = 0.99f, tintB = 1.05f),
            StyleToolPreset("dark_2", "Dark 2", localContrast = 0.96f, contrast = 0.42f, exposure = -0.48f, saturation = -0.38f, shadowLift = -0.08f, highlightPull = -0.38f, tintR = 0.93f, tintG = 0.97f, tintB = 1.08f)
        )
        EditNodeKind.VINTAGE -> (1..10).map {
            StyleToolPreset("vintage_${"%02d".format(it)}", "Vintage $it", exposure = 0.02f, contrast = 0.05f, saturation = -0.2f, fade = 0.14f, tintR = 1.06f, tintG = 1.0f, tintB = 0.9f)
        }
        EditNodeKind.RETRO_LUX -> (1..8).map {
            StyleToolPreset("retro_${"%02d".format(it)}", "Retro $it", exposure = 0.02f, contrast = 0.20f, saturation = -0.18f, fade = 0.14f, tintR = 1.06f, tintG = 1.0f, tintB = 0.92f)
        }
        EditNodeKind.GRUNGE -> (1..8).map {
            StyleToolPreset("grunge_${"%02d".format(it)}", "Grunge $it", exposure = -0.06f, contrast = 0.24f, saturation = -0.32f, fade = 0.12f, textureScale = 1f + it * 0.05f)
        }
        EditNodeKind.BLACK_WHITE -> listOf(
            StyleToolPreset("bw_neutral", "Neutral", mixR = 0.2126f, mixG = 0.7152f, mixB = 0.0722f),
            StyleToolPreset("bw_contrast", "Contrast", mixR = 0.26f, mixG = 0.64f, mixB = 0.10f, contrast = 0.34f),
            StyleToolPreset("bw_bright", "Bright", mixR = 0.28f, mixG = 0.62f, mixB = 0.10f, exposure = 0.32f, contrast = 0.08f),
            StyleToolPreset("bw_dark", "Dark", mixR = 0.22f, mixG = 0.68f, mixB = 0.10f, exposure = -0.36f, contrast = 0.22f),
            StyleToolPreset("bw_red", "Red filter", mixR = 0.78f, mixG = 0.18f, mixB = 0.04f, exposure = 0.04f, contrast = 0.18f),
            StyleToolPreset("bw_yellow", "Yellow filter", mixR = 0.50f, mixG = 0.45f, mixB = 0.05f, exposure = 0.02f, contrast = 0.12f),
            StyleToolPreset("bw_green", "Green filter", mixR = 0.12f, mixG = 0.78f, mixB = 0.10f, contrast = 0.10f),
            StyleToolPreset("bw_blue", "Blue filter", mixR = 0.06f, mixG = 0.24f, mixB = 0.70f, exposure = -0.02f, contrast = 0.16f)
        )
        EditNodeKind.NOIR -> (1..8).map {
            StyleToolPreset("noir_${"%02d".format(it)}", "Noir $it", exposure = -0.08f, contrast = 0.42f, fade = 0.14f, grain = 0.18f)
        }
        EditNodeKind.GLAMOUR_GLOW -> (1..6).map {
            StyleToolPreset("glow_${"%02d".format(it)}", "Glow $it", glow = 0.42f + it * 0.07f, warmth = 0.08f)
        }
        else -> emptyList()
    }
}

/**
 * Pure-Kotlin parameter codec and reference evaluator for the 7 Snapseed-style look tools.
 * Procedural overlays (scratches, light leaks, grunge texture, grain) strictly use normalized
 * full-image coordinates `(u, v)` plus stored seed so preview and tiled export match identically.
 */
object StyleToolEngine {

    const val DEFAULT_SEED = 1337

    val ALL_STYLE_KINDS: Set<EditNodeKind> = setOf(
        EditNodeKind.DRAMA,
        EditNodeKind.VINTAGE,
        EditNodeKind.RETRO_LUX,
        EditNodeKind.GRUNGE,
        EditNodeKind.NOIR,
        EditNodeKind.GLAMOUR_GLOW,
        EditNodeKind.BLACK_WHITE
    )

    fun isStyleToolKind(kind: EditNodeKind): Boolean = kind in ALL_STYLE_KINDS

    fun styleIdFromNode(node: EditNode): String {
        val raw = (node.parameters[EditGraph.PARAM_STYLE_ID] as? NodeParamValue.StringValue)?.value
        return raw?.takeIf { it.isNotBlank() } ?: StyleToolCatalog.stylesForKind(node.kind).firstOrNull()?.id.orEmpty()
    }

    fun isNeutral(node: EditNode): Boolean {
        val strength = node.floatParam(EditGraph.PARAM_STYLE_STRENGTH, 0f)
        val sat = node.floatParam(EditGraph.PARAM_STYLE_SATURATION, 0f)
        val bri = node.floatParam(EditGraph.PARAM_STYLE_BRIGHTNESS, 0f)
        val con = node.floatParam(EditGraph.PARAM_STYLE_CONTRAST, 0f)
        val blur = node.floatParam(EditGraph.PARAM_STYLE_BLUR, 0f)
        val vig = node.floatParam(EditGraph.PARAM_STYLE_VIGNETTE, 0f)
        val scr = node.floatParam(EditGraph.PARAM_STYLE_SCRATCHES, 0f)
        val leak = node.floatParam(EditGraph.PARAM_STYLE_LIGHT_LEAKS, 0f)
        val tex = node.floatParam(EditGraph.PARAM_STYLE_TEXTURE, 0f)
        val fade = node.floatParam(EditGraph.PARAM_STYLE_FADE, 0f)
        val grain = node.floatParam(EditGraph.PARAM_STYLE_GRAIN, 0f)
        val glow = node.floatParam(EditGraph.PARAM_STYLE_GLOW, 0f)
        val warm = node.floatParam(EditGraph.PARAM_STYLE_WARMTH, 0f)

        return when (node.kind) {
            EditNodeKind.DRAMA -> abs(strength) < 1e-4f && abs(sat) < 1e-4f
            EditNodeKind.VINTAGE -> abs(strength) < 1e-4f && abs(bri) < 1e-4f && abs(sat) < 1e-4f && abs(blur) < 1e-4f && abs(vig) < 1e-4f
            EditNodeKind.RETRO_LUX -> abs(strength) < 1e-4f && abs(bri) < 1e-4f && abs(con) < 1e-4f && abs(sat) < 1e-4f && abs(scr) < 1e-4f && abs(leak) < 1e-4f
            EditNodeKind.GRUNGE -> abs(strength) < 1e-4f && abs(bri) < 1e-4f && abs(con) < 1e-4f && abs(sat) < 1e-4f && abs(tex) < 1e-4f
            EditNodeKind.NOIR -> abs(strength) < 1e-4f && abs(bri) < 1e-4f && abs(fade) < 1e-4f && abs(grain) < 1e-4f
            EditNodeKind.GLAMOUR_GLOW -> abs(glow) < 1e-4f && abs(sat) < 1e-4f && abs(warm) < 1e-4f
            EditNodeKind.BLACK_WHITE -> false // Even Neutral B&W desaturates into monochrome
            else -> true
        }
    }

    /** Deterministic hash matching GLSL `styleHash21` for tile-boundary verification. */
    fun styleHash21(px: Float, py: Float, seed: Float): Float {
        var x = fract(px * 0.1031f + seed * 0.0173f)
        var y = fract(py * 0.1031f + seed * 0.0317f)
        var z = fract(px * 0.1031f + seed * 0.0471f)
        val d = x * (y + 33.33f) + y * (z + 33.33f) + z * (x + 33.33f)
        x += d; y += d; z += d
        return fract((x + y) * z)
    }

    fun valueNoise2D(cx: Float, cy: Float, seed: Float): Float {
        val ix = floor(cx)
        val iy = floor(cy)
        val fx = cx - ix
        val fy = cy - iy
        val ux = fx * fx * (3f - 2f * fx)
        val uy = fy * fy * (3f - 2f * fy)
        val a = styleHash21(ix, iy, seed)
        val b = styleHash21(ix + 1f, iy, seed)
        val c = styleHash21(ix, iy + 1f, seed)
        val d = styleHash21(ix + 1f, iy + 1f, seed)
        val top = a + (b - a) * ux
        val bot = c + (d - c) * ux
        return top + (bot - top) * uy
    }

    /**
     * Pure-Kotlin reference evaluation for a single linear RGB pixel using full-image normalized UV.
     * Used by unit tests to prove strength=0 identity and tile-boundary consistency.
     */
    fun evalPixelReference(
        kind: EditNodeKind,
        rgb: FloatArray,
        fullU: Float,
        fullV: Float,
        preset: StyleToolPreset,
        strength: Float,
        brightness: Float = 0f,
        contrast: Float = 0f,
        saturation: Float = 0f,
        extraA: Float = 0f, // scratches / fade / blur / texture / warmth
        extraB: Float = 0f, // lightLeaks / grain / vignette
        seed: Int = DEFAULT_SEED
    ): FloatArray {
        val r0 = max(rgb[0], 0f)
        val g0 = max(rgb[1], 0f)
        val b0 = max(rgb[2], 0f)

        val luma0 = 0.2126f * r0 + 0.7152f * g0 + 0.0722f * b0
        val seedF = seed.toFloat()

        return when (kind) {
            EditNodeKind.DRAMA -> {
                if (abs(strength) < 1e-5f && abs(saturation) < 1e-5f) return floatArrayOf(r0, g0, b0)
                val s = strength.coerceIn(0f, 1f)
                val expGain = 2f.pow(preset.exposure * s)
                val conPow = 2f.pow(preset.contrast * 0.65f * s)
                var r = 0.18f * (max(r0 * expGain, 1e-5f) / 0.18f).pow(conPow) * (1f + (preset.tintR - 1f) * s)
                var g = 0.18f * (max(g0 * expGain, 1e-5f) / 0.18f).pow(conPow) * (1f + (preset.tintG - 1f) * s)
                var b = 0.18f * (max(b0 * expGain, 1e-5f) / 0.18f).pow(conPow) * (1f + (preset.tintB - 1f) * s)
                val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val satMul = max(0f, 1f + preset.saturation * s + saturation)
                r = max(l + (r - l) * satMul, 0f)
                g = max(l + (g - l) * satMul, 0f)
                b = max(l + (b - l) * satMul, 0f)
                floatArrayOf(r, g, b)
            }
            EditNodeKind.VINTAGE -> {
                if (abs(strength) < 1e-5f && abs(brightness) < 1e-5f && abs(saturation) < 1e-5f && abs(extraA) < 1e-5f && abs(extraB) < 1e-5f) {
                    return floatArrayOf(r0, g0, b0)
                }
                val s = strength.coerceIn(0f, 1f)
                val expGain = 2f.pow(brightness * 0.9f + preset.exposure * s)
                var r = r0 * expGain * (1f + (preset.tintR - 1f) * s)
                var g = g0 * expGain * (1f + (preset.tintG - 1f) * s)
                var b = b0 * expGain * (1f + (preset.tintB - 1f) * s)
                val fadeAmt = preset.fade * 0.28f * s
                r += fadeAmt * (1f + preset.shadowTintR)
                g += fadeAmt * (1f + preset.shadowTintG)
                b += fadeAmt * (1f + preset.shadowTintB)
                val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val satMul = max(0f, 1f + preset.saturation * s + saturation)
                r = l + (r - l) * satMul
                g = l + (g - l) * satMul
                b = l + (b - l) * satMul
                val vig = extraB.coerceIn(0f, 1f)
                if (vig > 1e-5f) {
                    val dx = (fullU - 0.5f) * 2f
                    val dy = (fullV - 0.5f) * 2f
                    val d = sqrt(dx * dx + dy * dy)
                    val falloff = smoothstep(0.45f, 1.35f, d)
                    val vg = 1f - falloff * vig * 0.72f
                    r *= vg; g *= vg; b *= vg
                }
                floatArrayOf(max(r, 0f), max(g, 0f), max(b, 0f))
            }
            EditNodeKind.RETRO_LUX -> {
                if (abs(strength) < 1e-5f && abs(brightness) < 1e-5f && abs(contrast) < 1e-5f && abs(saturation) < 1e-5f && abs(extraA) < 1e-5f && abs(extraB) < 1e-5f) {
                    return floatArrayOf(r0, g0, b0)
                }
                val s = strength.coerceIn(0f, 1f)
                val expGain = 2f.pow(brightness * 0.9f + preset.exposure * s)
                val conPow = 2f.pow((contrast + preset.contrast * s) * 0.7f)
                var r = 0.18f * (max(r0 * expGain, 1e-5f) / 0.18f).pow(conPow) * (1f + (preset.tintR - 1f) * s)
                var g = 0.18f * (max(g0 * expGain, 1e-5f) / 0.18f).pow(conPow) * (1f + (preset.tintG - 1f) * s)
                var b = 0.18f * (max(b0 * expGain, 1e-5f) / 0.18f).pow(conPow) * (1f + (preset.tintB - 1f) * s)
                val fadeAmt = preset.fade * 0.22f * s
                r += fadeAmt; g += fadeAmt; b += fadeAmt
                val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val satMul = max(0f, 1f + preset.saturation * s + saturation)
                r = l + (r - l) * satMul; g = l + (g - l) * satMul; b = l + (b - l) * satMul
                if (extraA > 1e-5f) {
                    val colNoise = valueNoise2D(fullU * 140f, seedF * 0.1f, seedF)
                    val speck = valueNoise2D(fullU * 260f, fullV * 32f, seedF + 19f)
                    val scratch = smoothstep(0.90f, 0.99f, colNoise) * smoothstep(0.45f, 0.9f, speck) * extraA.coerceIn(0f, 1f)
                    r += scratch * 0.65f; g += scratch * 0.62f; b += scratch * 0.56f
                }
                if (extraB > 1e-5f) {
                    val lx = styleHash21(1.3f, 2.7f, seedF)
                    val ly = styleHash21(4.1f, 7.9f, seedF)
                    val dist = sqrt((fullU - lx) * (fullU - lx) + (fullV - ly) * (fullV - ly))
                    val leak = (1f - smoothstep(0.05f, 0.85f, dist)) * extraB.coerceIn(0f, 1f) * 0.55f
                    r += leak * preset.leakR; g += leak * preset.leakG; b += leak * preset.leakB
                }
                floatArrayOf(max(r, 0f), max(g, 0f), max(b, 0f))
            }
            EditNodeKind.GRUNGE -> {
                if (abs(strength) < 1e-5f && abs(brightness) < 1e-5f && abs(contrast) < 1e-5f && abs(saturation) < 1e-5f && abs(extraA) < 1e-5f) {
                    return floatArrayOf(r0, g0, b0)
                }
                val s = strength.coerceIn(0f, 1f)
                val expGain = 2f.pow(brightness * 0.9f + preset.exposure * s)
                val conPow = 2f.pow((contrast + preset.contrast * s) * 0.72f)
                var r = 0.18f * (max(r0 * expGain, 1e-5f) / 0.18f).pow(conPow) * (1f + (preset.tintR - 1f) * s)
                var g = 0.18f * (max(g0 * expGain, 1e-5f) / 0.18f).pow(conPow) * (1f + (preset.tintG - 1f) * s)
                var b = 0.18f * (max(b0 * expGain, 1e-5f) / 0.18f).pow(conPow) * (1f + (preset.tintB - 1f) * s)
                val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val satMul = max(0f, 1f + preset.saturation * s + saturation)
                r = l + (r - l) * satMul; g = l + (g - l) * satMul; b = l + (b - l) * satMul
                if (extraA > 1e-5f) {
                    val sc = preset.textureScale.coerceIn(0.5f, 2.5f)
                    val n1 = valueNoise2D(fullU * 14f * sc, fullV * 14f * sc, seedF)
                    val n2 = valueNoise2D(fullU * 38f * sc, fullV * 38f * sc, seedF + 13f)
                    val texVal = (n1 * 0.6f + n2 * 0.4f - 0.5f) * 2f
                    val mult = (1f + texVal * extraA.coerceIn(0f, 1f) * 0.48f).coerceAtLeast(0.15f)
                    r *= mult; g *= mult; b *= mult
                }
                floatArrayOf(max(r, 0f), max(g, 0f), max(b, 0f))
            }
            EditNodeKind.BLACK_WHITE -> {
                val mixSum = (preset.mixR + preset.mixG + preset.mixB).takeIf { it > 1e-4f } ?: 1f
                val mono = max((r0 * preset.mixR + g0 * preset.mixG + b0 * preset.mixB) / mixSum, 0f)
                val expGain = 2f.pow(brightness * 0.9f + preset.exposure)
                val conPow = 2f.pow((contrast + preset.contrast) * 0.75f)
                var v = 0.18f * (max(mono * expGain, 1e-5f) / 0.18f).pow(conPow)
                if (extraB > 1e-5f) {
                    val gn = (valueNoise2D(fullU * 512f, fullV * 512f, seedF) * 2f - 1f) * extraB.coerceIn(0f, 1f) * 0.18f
                    v = max(v + gn, 0f)
                }
                floatArrayOf(v, v, v)
            }
            EditNodeKind.NOIR -> {
                if (abs(strength) < 1e-5f && abs(brightness) < 1e-5f && abs(extraA) < 1e-5f && abs(extraB) < 1e-5f) {
                    return floatArrayOf(r0, g0, b0)
                }
                val s = strength.coerceIn(0f, 1f)
                val mono = luma0
                val expGain = 2f.pow(brightness * 0.9f + preset.exposure * s)
                val conPow = 2f.pow(preset.contrast * 0.75f * s)
                val baseMono = max(mono * expGain, 1e-5f)
                val shaped = 0.18f * (baseMono / 0.18f).pow(conPow)
                val fadeAmt = (preset.fade * s + extraA * 0.6f).coerceIn(0f, 1f) * 0.25f
                var r = r0 + (shaped * preset.tintR + fadeAmt - r0) * s
                var g = g0 + (shaped * preset.tintG + fadeAmt - g0) * s
                var b = b0 + (shaped * preset.tintB + fadeAmt - b0) * s
                val grainAmt = (preset.grain * s + extraB).coerceIn(0f, 1f)
                if (grainAmt > 1e-5f) {
                    val gn = (valueNoise2D(fullU * 512f, fullV * 512f, seedF) * 2f - 1f) * grainAmt * 0.16f
                    r += gn; g += gn; b += gn
                }
                floatArrayOf(max(r, 0f), max(g, 0f), max(b, 0f))
            }
            EditNodeKind.GLAMOUR_GLOW -> {
                if (abs(strength) < 1e-5f && abs(saturation) < 1e-5f && abs(extraA) < 1e-5f) {
                    return floatArrayOf(r0, g0, b0)
                }
                val warm = (extraA + preset.warmth * strength) * 0.20f
                var r = r0 * 2f.pow(warm)
                var g = g0
                var b = b0 * 2f.pow(-warm)
                val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val satMul = max(0f, 1f + saturation + preset.saturation * strength)
                r = l + (r - l) * satMul; g = l + (g - l) * satMul; b = l + (b - l) * satMul
                floatArrayOf(max(r, 0f), max(g, 0f), max(b, 0f))
            }
            else -> floatArrayOf(r0, g0, b0)
        }
    }

    private fun fract(x: Float): Float = x - floor(x)

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(edge1 - edge0, 1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
