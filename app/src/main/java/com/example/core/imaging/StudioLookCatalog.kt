package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue

/**
 * Curated 100% offline Film Simulations & Pro Style Packs authored strictly with
 * 16-bit linear scene-referred [com.example.core.graph.EditGraph] parameters.
 */
object StudioLookCatalog {

    val builtInLooks: List<StudioLookPreset> = listOf(
        // ==================== FILM STOCK ====================
        look(
            id = "film_portra_400",
            name = "Portra 400",
            subtitle = "Warm natural skin & soft highlights",
            category = LookPackCategory.FILM,
            swatch = LookPreviewSwatch(0xFF3E332B, 0xFFC79F7D, 0xFFF7E9D6),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_EXPOSURE_EV to 0.12f,
                    EditGraph.PARAM_CONTRAST to -0.06f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.24f,
                    EditGraph.PARAM_SHADOWS to 0.18f,
                    EditGraph.PARAM_BLACKS to 0.14f
                ),
                recipe(
                    EditNodeKind.WHITE_BALANCE,
                    EditGraph.PARAM_TEMPERATURE to 0.14f,
                    EditGraph.PARAM_TINT to 0.05f
                ),
                curveRecipe(
                    master = listOf(0f, 0.03f, 0.25f, 0.27f, 0.50f, 0.53f, 0.75f, 0.77f, 1f, 0.98f),
                    red = listOf(0f, 0f, 0.5f, 0.515f, 1f, 1f),
                    blue = listOf(0f, 0.02f, 0.5f, 0.49f, 1f, 0.96f)
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_VIBRANCE to 0.16f,
                    EditGraph.PARAM_SATURATION to -0.04f,
                    EditGraph.PARAM_GRADE_SHADOW_HUE to 28f,
                    EditGraph.PARAM_GRADE_SHADOW_SAT to 0.10f,
                    EditGraph.PARAM_GRADE_HIGH_HUE to 42f,
                    EditGraph.PARAM_GRADE_HIGH_SAT to 0.14f,
                    EditGraph.PARAM_GRADE_BALANCE to 0.15f
                ),
                hslRecipe(
                    HslBand.ORANGE to HslBandAdjustment(hue = 0.06f, saturation = -0.06f, luminance = 0.12f),
                    HslBand.GREEN to HslBandAdjustment(hue = -0.14f, saturation = -0.18f, luminance = -0.05f),
                    HslBand.BLUE to HslBandAdjustment(hue = -0.08f, saturation = -0.16f, luminance = 0.05f)
                ),
                recipe(
                    EditNodeKind.FILM_GRAIN,
                    EditGraph.PARAM_GRAIN_AMOUNT to 0.24f,
                    EditGraph.PARAM_GRAIN_SIZE to 1.05f,
                    EditGraph.PARAM_GRAIN_ROUGHNESS to 0.35f,
                    EditGraph.PARAM_GRAIN_SEED to 400
                )
            )
        ),
        look(
            id = "film_cinestill_800t",
            name = "Cinestill 800T",
            subtitle = "Tungsten night tones & red halation",
            category = LookPackCategory.FILM,
            swatch = LookPreviewSwatch(0xFF15293A, 0xFF568396, 0xFFF29C6B),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_CONTRAST to 0.18f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.22f,
                    EditGraph.PARAM_SHADOWS to 0.12f,
                    EditGraph.PARAM_BLACKS to -0.08f
                ),
                recipe(
                    EditNodeKind.WHITE_BALANCE,
                    EditGraph.PARAM_TEMPERATURE to -0.24f,
                    EditGraph.PARAM_TINT to -0.06f
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_VIBRANCE to 0.12f,
                    EditGraph.PARAM_GRADE_SHADOW_HUE to 202f,
                    EditGraph.PARAM_GRADE_SHADOW_SAT to 0.32f,
                    EditGraph.PARAM_GRADE_MID_HUE to 190f,
                    EditGraph.PARAM_GRADE_MID_SAT to 0.12f,
                    EditGraph.PARAM_GRADE_HIGH_HUE to 32f,
                    EditGraph.PARAM_GRADE_HIGH_SAT to 0.22f
                ),
                hslRecipe(
                    HslBand.RED to HslBandAdjustment(hue = 0.08f, saturation = 0.22f, luminance = 0.05f),
                    HslBand.AQUA to HslBandAdjustment(hue = 0.10f, saturation = 0.18f, luminance = 0f),
                    HslBand.BLUE to HslBandAdjustment(hue = -0.10f, saturation = 0.12f, luminance = -0.08f)
                ),
                recipe(
                    EditNodeKind.HALATION,
                    EditGraph.PARAM_HALATION_INTENSITY to 0.56f,
                    EditGraph.PARAM_HALATION_THRESHOLD to 0.66f,
                    EditGraph.PARAM_HALATION_SPREAD to 0.58f,
                    EditGraph.PARAM_HALATION_WARMTH to 0.78f
                ),
                recipe(
                    EditNodeKind.BLOOM_GLOW,
                    EditGraph.PARAM_BLOOM_INTENSITY to 0.22f,
                    EditGraph.PARAM_BLOOM_THRESHOLD to 0.68f,
                    EditGraph.PARAM_BLOOM_RADIUS to 0.45f
                ),
                recipe(
                    EditNodeKind.FILM_GRAIN,
                    EditGraph.PARAM_GRAIN_AMOUNT to 0.36f,
                    EditGraph.PARAM_GRAIN_SIZE to 1.35f,
                    EditGraph.PARAM_GRAIN_ROUGHNESS to 0.52f,
                    EditGraph.PARAM_GRAIN_SEED to 800
                )
            )
        ),
        look(
            id = "film_gold_200",
            name = "Gold 200",
            subtitle = "Golden sunshine & warm nostalgic dye",
            category = LookPackCategory.FILM,
            swatch = LookPreviewSwatch(0xFF43321F, 0xFFD9A64C, 0xFFFFEAB5),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_EXPOSURE_EV to 0.08f,
                    EditGraph.PARAM_CONTRAST to 0.14f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.14f,
                    EditGraph.PARAM_BLACKS to 0.18f
                ),
                recipe(
                    EditNodeKind.WHITE_BALANCE,
                    EditGraph.PARAM_TEMPERATURE to 0.26f,
                    EditGraph.PARAM_TINT to -0.04f
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_VIBRANCE to 0.22f,
                    EditGraph.PARAM_SATURATION to 0.08f,
                    EditGraph.PARAM_GRADE_SHADOW_HUE to 38f,
                    EditGraph.PARAM_GRADE_SHADOW_SAT to 0.16f,
                    EditGraph.PARAM_GRADE_HIGH_HUE to 48f,
                    EditGraph.PARAM_GRADE_HIGH_SAT to 0.24f
                ),
                hslRecipe(
                    HslBand.YELLOW to HslBandAdjustment(hue = -0.08f, saturation = 0.20f, luminance = 0.08f),
                    HslBand.GREEN to HslBandAdjustment(hue = -0.20f, saturation = -0.10f, luminance = 0.04f)
                ),
                recipe(
                    EditNodeKind.FILM_GRAIN,
                    EditGraph.PARAM_GRAIN_AMOUNT to 0.28f,
                    EditGraph.PARAM_GRAIN_SIZE to 1.15f,
                    EditGraph.PARAM_GRAIN_ROUGHNESS to 0.42f,
                    EditGraph.PARAM_GRAIN_SEED to 200
                ),
                recipe(
                    EditNodeKind.VIGNETTE_OPTICS,
                    EditGraph.PARAM_VIGNETTE_AMOUNT to -0.14f,
                    EditGraph.PARAM_VIGNETTE_FEATHER to 0.75f
                )
            )
        ),
        look(
            id = "film_classic_chrome",
            name = "Classic Chrome",
            subtitle = "Subdued greens & deep documentary tones",
            category = LookPackCategory.FILM,
            swatch = LookPreviewSwatch(0xFF1F2429, 0xFF7B858B, 0xFFDCD8CE),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_CONTRAST to 0.26f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.28f,
                    EditGraph.PARAM_SHADOWS to -0.16f,
                    EditGraph.PARAM_WHITES to 0.10f
                ),
                curveRecipe(
                    master = listOf(0f, 0.01f, 0.24f, 0.19f, 0.52f, 0.52f, 0.78f, 0.81f, 1f, 0.96f)
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_VIBRANCE to -0.12f,
                    EditGraph.PARAM_SATURATION to -0.16f,
                    EditGraph.PARAM_GRADE_SHADOW_HUE to 208f,
                    EditGraph.PARAM_GRADE_SHADOW_SAT to 0.14f,
                    EditGraph.PARAM_GRADE_HIGH_HUE to 44f,
                    EditGraph.PARAM_GRADE_HIGH_SAT to 0.10f
                ),
                hslRecipe(
                    HslBand.RED to HslBandAdjustment(hue = 0.08f, saturation = -0.10f, luminance = -0.06f),
                    HslBand.GREEN to HslBandAdjustment(hue = 0.12f, saturation = -0.34f, luminance = -0.10f),
                    HslBand.BLUE to HslBandAdjustment(hue = -0.16f, saturation = -0.28f, luminance = -0.08f)
                ),
                recipe(
                    EditNodeKind.SHARPEN_DETAIL,
                    EditGraph.PARAM_CLARITY to 0.18f,
                    EditGraph.PARAM_STRUCTURE to 0.16f,
                    EditGraph.PARAM_SHARPEN_AMOUNT to 0.22f
                ),
                recipe(
                    EditNodeKind.FILM_GRAIN,
                    EditGraph.PARAM_GRAIN_AMOUNT to 0.20f,
                    EditGraph.PARAM_GRAIN_SIZE to 1.0f,
                    EditGraph.PARAM_GRAIN_SEED to 305
                )
            )
        ),
        look(
            id = "film_velvia_vivid",
            name = "Velvia Vivid",
            subtitle = "Rich slide transparency color & punch",
            category = LookPackCategory.FILM,
            swatch = LookPreviewSwatch(0xFF1D1B30, 0xFF3E8E63, 0xFFF26D5B),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_CONTRAST to 0.28f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.12f,
                    EditGraph.PARAM_SHADOWS to -0.12f,
                    EditGraph.PARAM_BLACKS to -0.16f
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_VIBRANCE to 0.42f,
                    EditGraph.PARAM_SATURATION to 0.24f
                ),
                hslRecipe(
                    HslBand.RED to HslBandAdjustment(hue = -0.05f, saturation = 0.24f, luminance = -0.04f),
                    HslBand.GREEN to HslBandAdjustment(hue = 0.08f, saturation = 0.30f, luminance = 0.04f),
                    HslBand.BLUE to HslBandAdjustment(hue = 0.04f, saturation = 0.26f, luminance = -0.12f)
                ),
                recipe(
                    EditNodeKind.DEHAZE,
                    EditGraph.PARAM_DEHAZE_STRENGTH to 0.18f
                ),
                recipe(
                    EditNodeKind.VIGNETTE_OPTICS,
                    EditGraph.PARAM_VIGNETTE_AMOUNT to -0.18f,
                    EditGraph.PARAM_VIGNETTE_FEATHER to 0.70f
                )
            )
        ),
        look(
            id = "film_trix_bw",
            name = "Tri-X 400 B&W",
            subtitle = "Gritty silver-halide monochrome",
            category = LookPackCategory.FILM,
            swatch = LookPreviewSwatch(0xFF141414, 0xFF7D7D7D, 0xFFEDEDED, isMonochrome = true),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_CONTRAST to 0.44f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.18f,
                    EditGraph.PARAM_SHADOWS to 0.12f,
                    EditGraph.PARAM_WHITES to 0.22f,
                    EditGraph.PARAM_BLACKS to -0.12f
                ),
                curveRecipe(
                    master = listOf(0f, 0.04f, 0.22f, 0.16f, 0.50f, 0.52f, 0.78f, 0.85f, 1f, 0.99f)
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_SATURATION to -1.0f,
                    EditGraph.PARAM_VIBRANCE to -0.40f
                ),
                hslRecipe(
                    HslBand.RED to HslBandAdjustment(luminance = 0.22f, saturation = -1.0f),
                    HslBand.ORANGE to HslBandAdjustment(luminance = 0.18f, saturation = -1.0f),
                    HslBand.YELLOW to HslBandAdjustment(luminance = 0.12f, saturation = -1.0f),
                    HslBand.GREEN to HslBandAdjustment(luminance = -0.06f, saturation = -1.0f),
                    HslBand.AQUA to HslBandAdjustment(luminance = -0.22f, saturation = -1.0f),
                    HslBand.BLUE to HslBandAdjustment(luminance = -0.36f, saturation = -1.0f),
                    HslBand.PURPLE to HslBandAdjustment(luminance = -0.18f, saturation = -1.0f),
                    HslBand.MAGENTA to HslBandAdjustment(luminance = 0.05f, saturation = -1.0f)
                ),
                recipe(
                    EditNodeKind.SHARPEN_DETAIL,
                    EditGraph.PARAM_CLARITY to 0.30f,
                    EditGraph.PARAM_STRUCTURE to 0.28f,
                    EditGraph.PARAM_SHARPEN_AMOUNT to 0.26f
                ),
                recipe(
                    EditNodeKind.FILM_GRAIN,
                    EditGraph.PARAM_GRAIN_AMOUNT to 0.48f,
                    EditGraph.PARAM_GRAIN_SIZE to 1.45f,
                    EditGraph.PARAM_GRAIN_ROUGHNESS to 0.62f,
                    EditGraph.PARAM_GRAIN_SEED to 401
                ),
                recipe(
                    EditNodeKind.VIGNETTE_OPTICS,
                    EditGraph.PARAM_VIGNETTE_AMOUNT to -0.26f,
                    EditGraph.PARAM_VIGNETTE_FEATHER to 0.72f
                )
            )
        ),

        // ==================== CINEMA & MOOD ====================
        look(
            id = "cinema_teal_amber",
            name = "Teal & Amber",
            subtitle = "Anamorphic split-tone separation",
            category = LookPackCategory.CINEMA,
            swatch = LookPreviewSwatch(0xFF10343E, 0xFF3E6E74, 0xFFE9A15A),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_CONTRAST to 0.24f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.28f,
                    EditGraph.PARAM_SHADOWS to 0.16f
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_VIBRANCE to 0.18f,
                    EditGraph.PARAM_SATURATION to -0.06f,
                    EditGraph.PARAM_GRADE_SHADOW_HUE to 192f,
                    EditGraph.PARAM_GRADE_SHADOW_SAT to 0.44f,
                    EditGraph.PARAM_GRADE_HIGH_HUE to 36f,
                    EditGraph.PARAM_GRADE_HIGH_SAT to 0.38f,
                    EditGraph.PARAM_GRADE_BALANCE to -0.08f
                ),
                hslRecipe(
                    HslBand.ORANGE to HslBandAdjustment(hue = -0.04f, saturation = 0.20f, luminance = 0.08f),
                    HslBand.GREEN to HslBandAdjustment(hue = 0.38f, saturation = -0.30f, luminance = -0.10f),
                    HslBand.BLUE to HslBandAdjustment(hue = -0.24f, saturation = 0.14f, luminance = -0.06f)
                ),
                recipe(
                    EditNodeKind.BLOOM_GLOW,
                    EditGraph.PARAM_BLOOM_INTENSITY to 0.20f,
                    EditGraph.PARAM_BLOOM_WARMTH to 0.35f
                ),
                recipe(
                    EditNodeKind.VIGNETTE_OPTICS,
                    EditGraph.PARAM_VIGNETTE_AMOUNT to -0.22f
                )
            )
        ),
        look(
            id = "cinema_nordic_crisp",
            name = "Nordic Crisp",
            subtitle = "Cool mist blues & crisp micro-contrast",
            category = LookPackCategory.CINEMA,
            swatch = LookPreviewSwatch(0xFF1A2530, 0xFF6B8092, 0xFFDDE7EE),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_CONTRAST to 0.18f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.24f,
                    EditGraph.PARAM_SHADOWS to 0.14f,
                    EditGraph.PARAM_BLACKS to 0.06f
                ),
                recipe(
                    EditNodeKind.WHITE_BALANCE,
                    EditGraph.PARAM_TEMPERATURE to -0.20f,
                    EditGraph.PARAM_TINT to -0.03f
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_SATURATION to -0.24f,
                    EditGraph.PARAM_VIBRANCE to -0.08f,
                    EditGraph.PARAM_GRADE_SHADOW_HUE to 214f,
                    EditGraph.PARAM_GRADE_SHADOW_SAT to 0.22f
                ),
                recipe(
                    EditNodeKind.SHARPEN_DETAIL,
                    EditGraph.PARAM_CLARITY to 0.24f,
                    EditGraph.PARAM_STRUCTURE to 0.20f
                ),
                recipe(
                    EditNodeKind.DEHAZE,
                    EditGraph.PARAM_DEHAZE_STRENGTH to 0.14f
                )
            )
        ),
        look(
            id = "cinema_midnight_neon",
            name = "Midnight Neon",
            subtitle = "Deep shadows with magenta/cyan glow",
            category = LookPackCategory.CINEMA,
            swatch = LookPreviewSwatch(0xFF14132C, 0xFF5D3A8C, 0xFF56C9E8),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_CONTRAST to 0.30f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.20f,
                    EditGraph.PARAM_SHADOWS to 0.24f,
                    EditGraph.PARAM_BLACKS to -0.18f
                ),
                recipe(
                    EditNodeKind.WHITE_BALANCE,
                    EditGraph.PARAM_TEMPERATURE to -0.16f,
                    EditGraph.PARAM_TINT to 0.18f
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_VIBRANCE to 0.32f,
                    EditGraph.PARAM_GRADE_SHADOW_HUE to 232f,
                    EditGraph.PARAM_GRADE_SHADOW_SAT to 0.36f,
                    EditGraph.PARAM_GRADE_HIGH_HUE to 315f,
                    EditGraph.PARAM_GRADE_HIGH_SAT to 0.24f
                ),
                recipe(
                    EditNodeKind.BLOOM_GLOW,
                    EditGraph.PARAM_BLOOM_INTENSITY to 0.34f,
                    EditGraph.PARAM_BLOOM_THRESHOLD to 0.62f,
                    EditGraph.PARAM_BLOOM_RADIUS to 0.55f
                ),
                recipe(
                    EditNodeKind.HALATION,
                    EditGraph.PARAM_HALATION_INTENSITY to 0.32f,
                    EditGraph.PARAM_HALATION_WARMTH to 0.40f
                )
            )
        ),
        look(
            id = "cinema_golden_matte",
            name = "Golden Matte",
            subtitle = "Sun-faded blacks & warm atmospheric bloom",
            category = LookPackCategory.CINEMA,
            swatch = LookPreviewSwatch(0xFF47372E, 0xFFB8885C, 0xFFFCE2AE),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_EXPOSURE_EV to 0.10f,
                    EditGraph.PARAM_CONTRAST to -0.10f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.30f,
                    EditGraph.PARAM_SHADOWS to 0.24f,
                    EditGraph.PARAM_BLACKS to 0.30f
                ),
                recipe(
                    EditNodeKind.WHITE_BALANCE,
                    EditGraph.PARAM_TEMPERATURE to 0.22f,
                    EditGraph.PARAM_TINT to 0.04f
                ),
                curveRecipe(
                    master = listOf(0f, 0.08f, 0.25f, 0.27f, 0.52f, 0.53f, 0.78f, 0.77f, 1f, 0.94f)
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_GRADE_HIGH_HUE to 44f,
                    EditGraph.PARAM_GRADE_HIGH_SAT to 0.28f,
                    EditGraph.PARAM_GRADE_SHADOW_HUE to 24f,
                    EditGraph.PARAM_GRADE_SHADOW_SAT to 0.14f,
                    EditGraph.PARAM_SATURATION to -0.06f
                ),
                recipe(
                    EditNodeKind.BLOOM_GLOW,
                    EditGraph.PARAM_BLOOM_INTENSITY to 0.30f,
                    EditGraph.PARAM_BLOOM_WARMTH to 0.55f
                ),
                recipe(
                    EditNodeKind.VIGNETTE_OPTICS,
                    EditGraph.PARAM_VIGNETTE_AMOUNT to -0.20f,
                    EditGraph.PARAM_VIGNETTE_FEATHER to 0.80f
                )
            )
        ),

        // ==================== STUDIO / EDITORIAL ====================
        look(
            id = "editorial_crisp",
            name = "Editorial Crisp",
            subtitle = "Balanced magazine contrast & crisp detail",
            category = LookPackCategory.EDITORIAL,
            swatch = LookPreviewSwatch(0xFF1A1E24, 0xFF7B8591, 0xFFF2F4F7),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_CONTRAST to 0.16f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.18f,
                    EditGraph.PARAM_SHADOWS to 0.14f,
                    EditGraph.PARAM_WHITES to 0.12f
                ),
                curveRecipe(
                    master = listOf(0f, 0f, 0.25f, 0.22f, 0.50f, 0.51f, 0.75f, 0.78f, 1f, 1f)
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_VIBRANCE to 0.14f
                ),
                recipe(
                    EditNodeKind.SHARPEN_DETAIL,
                    EditGraph.PARAM_CLARITY to 0.20f,
                    EditGraph.PARAM_STRUCTURE to 0.16f,
                    EditGraph.PARAM_SHARPEN_AMOUNT to 0.30f,
                    EditGraph.PARAM_HALO_CONTROL to 0.65f
                ),
                recipe(
                    EditNodeKind.DEHAZE,
                    EditGraph.PARAM_DEHAZE_STRENGTH to 0.10f
                )
            )
        ),
        look(
            id = "editorial_portrait_glow",
            name = "Portrait Soft Glow",
            subtitle = "Smooth skin transitions & gentle highlight roll-off",
            category = LookPackCategory.EDITORIAL,
            swatch = LookPreviewSwatch(0xFF392B27, 0xFFD0A38D, 0xFFFAEDE6),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_EXPOSURE_EV to 0.14f,
                    EditGraph.PARAM_CONTRAST to -0.08f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.26f,
                    EditGraph.PARAM_SHADOWS to 0.26f
                ),
                recipe(
                    EditNodeKind.WHITE_BALANCE,
                    EditGraph.PARAM_TEMPERATURE to 0.10f,
                    EditGraph.PARAM_TINT to 0.06f
                ),
                hslRecipe(
                    HslBand.RED to HslBandAdjustment(hue = 0.05f, saturation = -0.08f, luminance = 0.10f),
                    HslBand.ORANGE to HslBandAdjustment(hue = 0.04f, saturation = -0.06f, luminance = 0.14f)
                ),
                recipe(
                    EditNodeKind.SHARPEN_DETAIL,
                    EditGraph.PARAM_CLARITY to -0.14f,
                    EditGraph.PARAM_SHARPEN_AMOUNT to 0.16f
                ),
                recipe(
                    EditNodeKind.BLOOM_GLOW,
                    EditGraph.PARAM_BLOOM_INTENSITY to 0.24f,
                    EditGraph.PARAM_BLOOM_THRESHOLD to 0.65f,
                    EditGraph.PARAM_BLOOM_WARMTH to 0.22f
                ),
                recipe(
                    EditNodeKind.VIGNETTE_OPTICS,
                    EditGraph.PARAM_VIGNETTE_AMOUNT to -0.14f,
                    EditGraph.PARAM_VIGNETTE_HIGHLIGHT_PROTECT to 0.75f
                )
            )
        ),
        look(
            id = "editorial_archival_clean",
            name = "Archival Clean",
            subtitle = "True-to-life tonal neutrality & lens polish",
            category = LookPackCategory.EDITORIAL,
            swatch = LookPreviewSwatch(0xFF20242A, 0xFF8B929E, 0xFFFFFFFF),
            nodes = listOf(
                recipe(
                    EditNodeKind.EXPOSURE_TONE,
                    EditGraph.PARAM_CONTRAST to 0.08f,
                    EditGraph.PARAM_HIGHLIGHTS to -0.12f,
                    EditGraph.PARAM_SHADOWS to 0.10f
                ),
                recipe(
                    EditNodeKind.COLOR_GRADE_LUT,
                    EditGraph.PARAM_VIBRANCE to 0.08f
                ),
                recipe(
                    EditNodeKind.SHARPEN_DETAIL,
                    EditGraph.PARAM_CLARITY to 0.10f,
                    EditGraph.PARAM_SHARPEN_AMOUNT to 0.22f,
                    EditGraph.PARAM_HALO_CONTROL to 0.75f
                ),
                recipe(
                    EditNodeKind.CHROMATIC_ABERRATION,
                    EditGraph.PARAM_CA_DEFRINGE to 0.45f
                )
            )
        )
    )

    fun findBuiltIn(id: String?): StudioLookPreset? {
        if (id.isNullOrBlank()) return null
        return builtInLooks.firstOrNull { it.id == id }
    }

    fun filterLooks(
        builtIn: List<StudioLookPreset> = builtInLooks,
        customPresets: List<StudioLookPreset> = emptyList(),
        category: LookPackCategory = LookPackCategory.ALL
    ): List<StudioLookPreset> {
        val combined = customPresets + builtIn
        return when (category) {
            LookPackCategory.ALL -> combined
            LookPackCategory.CUSTOM -> customPresets
            else -> combined.filter { it.category == category }
        }
    }

    private fun look(
        id: String,
        name: String,
        subtitle: String,
        category: LookPackCategory,
        swatch: LookPreviewSwatch,
        nodes: List<LookNodeRecipe>
    ): StudioLookPreset = StudioLookPreset(
        id = id,
        name = name,
        subtitle = subtitle,
        category = category,
        isBuiltIn = true,
        swatch = swatch,
        nodeRecipes = nodes.associateBy { it.kind }
    )

    private fun recipe(
        kind: EditNodeKind,
        vararg pairs: Pair<String, Any>
    ): LookNodeRecipe {
        val map = LinkedHashMap<String, NodeParamValue>(pairs.size)
        for ((k, v) in pairs) {
            map[k] = when (v) {
                is Float -> NodeParamValue.FloatValue(v)
                is Int -> NodeParamValue.IntValue(v)
                is Boolean -> NodeParamValue.BoolValue(v)
                is String -> NodeParamValue.StringValue(v)
                else -> error("Unsupported recipe param type for $k")
            }
        }
        return LookNodeRecipe(kind = kind, parameters = map)
    }

    private fun curveRecipe(
        master: List<Float>? = null,
        red: List<Float>? = null,
        green: List<Float>? = null,
        blue: List<Float>? = null
    ): LookNodeRecipe {
        val map = LinkedHashMap<String, NodeParamValue>()
        if (master != null) map[EditGraph.PARAM_CURVE_MASTER] = NodeParamValue.FloatListValue(master)
        if (red != null) map[EditGraph.PARAM_CURVE_RED] = NodeParamValue.FloatListValue(red)
        if (green != null) map[EditGraph.PARAM_CURVE_GREEN] = NodeParamValue.FloatListValue(green)
        if (blue != null) map[EditGraph.PARAM_CURVE_BLUE] = NodeParamValue.FloatListValue(blue)
        return LookNodeRecipe(kind = EditNodeKind.CURVE, parameters = map)
    }

    private fun hslRecipe(vararg bandPairs: Pair<HslBand, HslBandAdjustment>): LookNodeRecipe {
        val adjustments = HslBand.entries.map { band ->
            bandPairs.firstOrNull { it.first == band }?.second ?: HslBandAdjustment()
        }
        val flat = ArrayList<Float>(HslBand.entries.size * 3)
        for (adj in adjustments) {
            val clean = adj.sanitized()
            flat.add(clean.hue)
            flat.add(clean.saturation)
            flat.add(clean.luminance)
        }
        return LookNodeRecipe(
            kind = EditNodeKind.HSL_MIXER,
            parameters = mapOf(EditGraph.PARAM_HSL_BANDS to NodeParamValue.FloatListValue(flat))
        )
    }
}
