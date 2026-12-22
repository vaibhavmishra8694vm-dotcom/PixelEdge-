package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue

/**
 * Procedural film-stock style entry powering the reworked Grainy Film tool.
 * References built-in look pack IDs from `assets/looks/film_color.json` and
 * `assets/looks/film_bw.json`, paired with matching grain defaults and original
 * made-up film-box codes (no brand names, no bundled image assets).
 */
data class GrainyFilmStyle(
    val id: String,
    val lookPresetId: String,
    val code: String,
    val label: String,
    val isMonochrome: Boolean,
    val boxColorArgb: Long,
    val stripeColorArgb: Long,
    val textColorArgb: Long,
    val grainAmount: Float,
    val grainSize: Float,
    val grainRoughness: Float,
    val grainShadowWeight: Float,
    val grainMidtoneWeight: Float,
    val grainHighlightWeight: Float,
    val defaultSeed: Int
)

object GrainyFilmCatalog {

    val styles: List<GrainyFilmStyle> = listOf(
        // 6 Color film stocks
        GrainyFilmStyle(
            id = "gf_a01", lookPresetId = "film_portra_400", code = "A01", label = "Soft Amber",
            isMonochrome = false, boxColorArgb = 0xFFE6C27A, stripeColorArgb = 0xFF8E5B24, textColorArgb = 0xFF2B1A08,
            grainAmount = 0.22f, grainSize = 1.05f, grainRoughness = 0.34f,
            grainShadowWeight = 0.90f, grainMidtoneWeight = 0.65f, grainHighlightWeight = 0.30f, defaultSeed = 101
        ),
        GrainyFilmStyle(
            id = "gf_a02", lookPresetId = "film_cinestill_800t", code = "A02", label = "Tungsten 800",
            isMonochrome = false, boxColorArgb = 0xFF1F3A52, stripeColorArgb = 0xFFD9534F, textColorArgb = 0xFFF4F6F8,
            grainAmount = 0.36f, grainSize = 1.25f, grainRoughness = 0.48f,
            grainShadowWeight = 1.00f, grainMidtoneWeight = 0.72f, grainHighlightWeight = 0.40f, defaultSeed = 202
        ),
        GrainyFilmStyle(
            id = "gf_a03", lookPresetId = "film_gold_200", code = "A03", label = "Sunlit 200",
            isMonochrome = false, boxColorArgb = 0xFFF0BE42, stripeColorArgb = 0xFF3E6B48, textColorArgb = 0xFF201806,
            grainAmount = 0.26f, grainSize = 1.12f, grainRoughness = 0.38f,
            grainShadowWeight = 0.85f, grainMidtoneWeight = 0.62f, grainHighlightWeight = 0.28f, defaultSeed = 303
        ),
        GrainyFilmStyle(
            id = "gf_a04", lookPresetId = "film_classic_chrome", code = "A04", label = "Press Slate",
            isMonochrome = false, boxColorArgb = 0xFF455A64, stripeColorArgb = 0xFFCFD8DC, textColorArgb = 0xFFECEFF1,
            grainAmount = 0.24f, grainSize = 0.98f, grainRoughness = 0.40f,
            grainShadowWeight = 0.82f, grainMidtoneWeight = 0.58f, grainHighlightWeight = 0.24f, defaultSeed = 404
        ),
        GrainyFilmStyle(
            id = "gf_a05", lookPresetId = "film_velvia_vivid", code = "A05", label = "Chroma Slide",
            isMonochrome = false, boxColorArgb = 0xFF2D6A4F, stripeColorArgb = 0xFFF4A261, textColorArgb = 0xFFF7FAF8,
            grainAmount = 0.14f, grainSize = 0.85f, grainRoughness = 0.24f,
            grainShadowWeight = 0.68f, grainMidtoneWeight = 0.45f, grainHighlightWeight = 0.18f, defaultSeed = 505
        ),
        GrainyFilmStyle(
            id = "gf_a06", lookPresetId = "film_cedar_160", code = "A06", label = "Cedar 160",
            isMonochrome = false, boxColorArgb = 0xFF8D6E63, stripeColorArgb = 0xFFD7CCC8, textColorArgb = 0xFFFFF8F5,
            grainAmount = 0.18f, grainSize = 0.92f, grainRoughness = 0.28f,
            grainShadowWeight = 0.78f, grainMidtoneWeight = 0.52f, grainHighlightWeight = 0.22f, defaultSeed = 606
        ),
        // 6 Monochrome film stocks
        GrainyFilmStyle(
            id = "gf_b01", lookPresetId = "film_trix_bw", code = "B01", label = "Silver Grit",
            isMonochrome = true, boxColorArgb = 0xFF212121, stripeColorArgb = 0xFFE0E0E0, textColorArgb = 0xFFFAFAFA,
            grainAmount = 0.42f, grainSize = 1.32f, grainRoughness = 0.60f,
            grainShadowWeight = 1.00f, grainMidtoneWeight = 0.76f, grainHighlightWeight = 0.36f, defaultSeed = 707
        ),
        GrainyFilmStyle(
            id = "gf_b02", lookPresetId = "bw_velvet_100", code = "B02", label = "Velvet 100",
            isMonochrome = true, boxColorArgb = 0xFF37474F, stripeColorArgb = 0xFFB0BEC5, textColorArgb = 0xFFECEFF1,
            grainAmount = 0.16f, grainSize = 0.82f, grainRoughness = 0.26f,
            grainShadowWeight = 0.72f, grainMidtoneWeight = 0.48f, grainHighlightWeight = 0.20f, defaultSeed = 808
        ),
        GrainyFilmStyle(
            id = "gf_b03", lookPresetId = "bw_noir_ink", code = "B03", label = "Noir Ink",
            isMonochrome = true, boxColorArgb = 0xFF141418, stripeColorArgb = 0xFF757575, textColorArgb = 0xFFF5F5F5,
            grainAmount = 0.32f, grainSize = 1.18f, grainRoughness = 0.50f,
            grainShadowWeight = 0.96f, grainMidtoneWeight = 0.70f, grainHighlightWeight = 0.32f, defaultSeed = 909
        ),
        GrainyFilmStyle(
            id = "gf_b04", lookPresetId = "bw_matte_ash", code = "B04", label = "Matte Ash",
            isMonochrome = true, boxColorArgb = 0xFF616161, stripeColorArgb = 0xFFD6D6D6, textColorArgb = 0xFFF9F9F9,
            grainAmount = 0.28f, grainSize = 1.10f, grainRoughness = 0.40f,
            grainShadowWeight = 0.88f, grainMidtoneWeight = 0.64f, grainHighlightWeight = 0.28f, defaultSeed = 1010
        ),
        GrainyFilmStyle(
            id = "gf_b05", lookPresetId = "bw_selenium_tone", code = "B05", label = "Selenium",
            isMonochrome = true, boxColorArgb = 0xFF3B3046, stripeColorArgb = 0xFF9C89B8, textColorArgb = 0xFFF4EFFA,
            grainAmount = 0.22f, grainSize = 1.02f, grainRoughness = 0.34f,
            grainShadowWeight = 0.84f, grainMidtoneWeight = 0.58f, grainHighlightWeight = 0.24f, defaultSeed = 1111
        ),
        GrainyFilmStyle(
            id = "gf_b06", lookPresetId = "bw_warm_paper", code = "B06", label = "Warm Fiber",
            isMonochrome = true, boxColorArgb = 0xFF4E433A, stripeColorArgb = 0xFFD5C3B3, textColorArgb = 0xFFFAF5F0,
            grainAmount = 0.24f, grainSize = 0.96f, grainRoughness = 0.32f,
            grainShadowWeight = 0.82f, grainMidtoneWeight = 0.56f, grainHighlightWeight = 0.24f, defaultSeed = 1212
        )
    )

    fun styleById(id: String?): GrainyFilmStyle? =
        if (id.isNullOrBlank()) null else styles.firstOrNull { it.id == id }

    fun applyStyleToNode(node: EditNode, style: GrainyFilmStyle, strength: Float = 0.8f): EditNode =
        node.copy(
            parameters = node.parameters + mapOf(
                EditGraph.PARAM_GRAIN_FILM_STYLE_ID to NodeParamValue.StringValue(style.id),
                EditGraph.PARAM_GRAIN_STYLE_STRENGTH to NodeParamValue.FloatValue(strength.coerceIn(0f, 1f)),
                EditGraph.PARAM_GRAIN_AMOUNT to NodeParamValue.FloatValue(style.grainAmount),
                EditGraph.PARAM_GRAIN_SIZE to NodeParamValue.FloatValue(style.grainSize),
                EditGraph.PARAM_GRAIN_ROUGHNESS to NodeParamValue.FloatValue(style.grainRoughness),
                EditGraph.PARAM_GRAIN_SHADOW_WEIGHT to NodeParamValue.FloatValue(style.grainShadowWeight),
                EditGraph.PARAM_GRAIN_MIDTONE_WEIGHT to NodeParamValue.FloatValue(style.grainMidtoneWeight),
                EditGraph.PARAM_GRAIN_HIGHLIGHT_WEIGHT to NodeParamValue.FloatValue(style.grainHighlightWeight),
                EditGraph.PARAM_GRAIN_SEED to NodeParamValue.IntValue(style.defaultSeed)
            )
        )
}
