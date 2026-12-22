package com.example

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.core.imaging.StudioLookThumbnailEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class StudioLookCatalogPhase1Test {

    private val expectedCounts = mapOf(
        LookPackCategory.FILM_COLOR to 14,
        LookPackCategory.FILM_BW to 10,
        LookPackCategory.CINEMA to 12,
        LookPackCategory.PORTRAIT to 14,
        LookPackCategory.LANDSCAPE to 12,
        LookPackCategory.GOLDEN_HOUR to 8,
        LookPackCategory.STREET_URBAN to 10,
        LookPackCategory.FOOD to 8,
        LookPackCategory.NIGHT_NEON to 8,
        LookPackCategory.VINTAGE_RETRO to 12,
        LookPackCategory.MATTE_FADE to 10,
        LookPackCategory.BRIGHT_AIRY to 8,
        LookPackCategory.MOODY_DARK to 8,
        LookPackCategory.PASTEL_DREAMY to 8,
        LookPackCategory.DUOTONE_SPLIT to 8,
        LookPackCategory.INDIA to 10
    )

    private val legacyIds = setOf(
        "film_portra_400",
        "film_cinestill_800t",
        "film_gold_200",
        "film_classic_chrome",
        "film_velvia_vivid",
        "film_trix_bw",
        "cinema_teal_amber",
        "cinema_nordic_crisp",
        "cinema_midnight_neon",
        "cinema_golden_matte",
        "editorial_portrait_glow",
        "editorial_crisp",
        "editorial_archival_clean"
    )

    private val bannedBrandRegex = Regex(
        "\\b(kodak|portra|cinestill|fuji|fujifilm|velvia|provia|ektar|tri-x|trix|ilford|leica|agfa|polaroid|vsco|lightroom|snapseed|nikon|canon|sony|hasselblad)\\b",
        RegexOption.IGNORE_CASE
    )

    @Test
    fun catalogHasExactCountsPerCategoryAndPreservesLegacyIds() {
        val all = StudioLookCatalog.builtInLooks
        assertEquals(160, all.size)
        assertEquals("All IDs must be unique", all.size, all.map { it.id }.toSet().size)

        expectedCounts.forEach { (category, expected) ->
            val loaded = StudioLookCatalog.loadCategory(category)
            assertEquals("Category $category count mismatch", expected, loaded.size)
            assertTrue(loaded.all { it.category == category && it.isBuiltIn })
        }

        val ids = all.map { it.id }.toSet()
        legacyIds.forEach { legacyId ->
            assertTrue("Legacy ID missing: $legacyId", legacyId in ids)
        }
    }

    @Test
    fun noTrademarkOrBrandNamesInDisplayNamesOrSubtitles() {
        StudioLookCatalog.builtInLooks.forEach { look ->
            assertFalse(
                "Banned word in name '${look.name}' (${look.id})",
                bannedBrandRegex.containsMatchIn(look.name)
            )
            assertFalse(
                "Banned word in subtitle '${look.subtitle}' (${look.id})",
                bannedBrandRegex.containsMatchIn(look.subtitle)
            )
            assertTrue("Name exceeds 36 chars: ${look.name}", look.name.length <= 36)
            assertTrue("Subtitle exceeds 60 chars: ${look.subtitle}", look.subtitle.length <= 60)
        }
    }

    @Test
    fun allParametersAreFiniteAndStrengthZeroIsIdentity() {
        val baseGraph = EditGraph.defaultStudioGraph("content://test/1")
        val src = buildSyntheticColorImage(32, 32)
        StudioLookCatalog.builtInLooks.forEach { look ->
            look.nodeRecipes.values.forEach { recipe ->
                assertTrue("Non-finite opacity in ${look.id}", recipe.opacity.isFinite())
                recipe.parameters.forEach { (key, value) ->
                    when (value) {
                        is NodeParamValue.FloatValue ->
                            assertTrue("Non-finite float $key in ${look.id}", value.value.isFinite())
                        is NodeParamValue.FloatListValue ->
                            assertTrue(
                                "Non-finite list $key in ${look.id}",
                                value.values.all { it.isFinite() }
                            )
                        else -> Unit
                    }
                }
            }

            // Strength 0 must return exact original pixels
            val zeroPixels = StudioLookThumbnailEngine.evaluatePixels(src, 32, 32, look, strength = 0f)
            assertTrue("Strength 0 not identity for ${look.id}", src.contentEquals(zeroPixels))

            // Applying look at 1.0 produces valid finite graph
            val applied = StudioLookEngine.applyLook(baseGraph, look, 1.0f)
            assertEquals(look.id, applied.activeLook?.lookId)
        }
    }

    @Test
    fun syntheticImageLumaAndSaturationSanityAcrossAllPresets() {
        val w = 32
        val h = 32
        val src = buildSyntheticColorImage(w, h)
        val baseStats = measureStats(src)

        StudioLookCatalog.builtInLooks.forEach { look ->
            val out = StudioLookThumbnailEngine.evaluatePixels(src, w, h, look, strength = 1.0f)
            val stats = measureStats(out)
            assertTrue("Luma NaN for ${look.id}", stats.avgLuma.isFinite())
            assertTrue(
                "Avg luma ${stats.avgLuma} out of bounds for ${look.id} (base=${baseStats.avgLuma})",
                stats.avgLuma in 0.08..0.95
            )
            val lumaRatio = stats.avgLuma / baseStats.avgLuma
            assertTrue(
                "Extreme luma shift ratio=$lumaRatio for ${look.id}",
                lumaRatio in 0.38..2.2
            )
            val isColorCategory = look.category != LookPackCategory.FILM_BW &&
                look.category != LookPackCategory.DUOTONE_SPLIT &&
                !look.swatch.isMonochrome
            if (isColorCategory) {
                val satRatio = stats.avgSat / baseStats.avgSat
                assertTrue(
                    "Color saturation ratio=$satRatio out of [0.4, 1.8] for ${look.id}",
                    satRatio in 0.4..1.8
                )
            }
        }
    }

    @Test
    fun builtInPresetsHaveSufficientVisualVariety() {
        val all = StudioLookCatalog.builtInLooks
        val vectors = all.map { extractFeatureVector(it) }
        var minDist = Double.MAX_VALUE
        var closestPair = ""
        for (i in vectors.indices) {
            for (j in i + 1 until vectors.size) {
                val d = euclidean(vectors[i], vectors[j])
                if (d < minDist) {
                    minDist = d
                    closestPair = "${all[i].id} <-> ${all[j].id}"
                }
            }
        }
        assertTrue("Closest pair $closestPair distance $minDist < 0.15", minDist >= 0.15)
    }

    @Test
    fun lazyCatalogLoadsQuicklyAndFiltersFavoritesAndRecents() {
        StudioLookCatalog.clearCache()
        val startMs = System.nanoTime()
        val india = StudioLookCatalog.loadCategory(LookPackCategory.INDIA)
        val singleCatMs = (System.nanoTime() - startMs) / 1_000_000L
        assertEquals(10, india.size)
        assertTrue("Single category load too slow: ${singleCatMs}ms", singleCatMs < 1000L)

        val allStartMs = System.nanoTime()
        val all = StudioLookCatalog.filterLooks(category = LookPackCategory.ALL)
        val allMs = (System.nanoTime() - allStartMs) / 1_000_000L
        assertEquals(160, all.size)
        assertTrue("All categories load too slow: ${allMs}ms", allMs < 3000L)

        val favFiltered = StudioLookCatalog.filterLooks(
            category = LookPackCategory.FAVORITES,
            favoriteIds = setOf("film_portra_400", "cinema_teal_amber")
        )
        assertEquals(2, favFiltered.size)

        val recentFiltered = StudioLookCatalog.filterLooks(
            category = LookPackCategory.RECENT,
            recentIds = listOf("cinema_teal_amber", "film_portra_400")
        )
        assertEquals(listOf("cinema_teal_amber", "film_portra_400"), recentFiltered.map { it.id })
    }

    private fun buildSyntheticColorImage(w: Int, h: Int): IntArray {
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val u = x.toFloat() / (w - 1)
                val v = y.toFloat() / (h - 1)
                val r = ((0.18f + 0.65f * u) * 255f).toInt().coerceIn(0, 255)
                val g = ((0.18f + 0.60f * v) * 255f).toInt().coerceIn(0, 255)
                val b = ((0.22f + 0.55f * (1f - u * 0.6f - v * 0.4f)) * 255f).toInt().coerceIn(0, 255)
                pixels[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return pixels
    }

    private data class ImageStats(val avgLuma: Double, val avgSat: Double)

    private fun measureStats(pixels: IntArray): ImageStats {
        var lumaSum = 0.0
        var satSum = 0.0
        for (px in pixels) {
            val r = ((px ushr 16) and 0xFF) / 255.0
            val g = ((px ushr 8) and 0xFF) / 255.0
            val b = (px and 0xFF) / 255.0
            lumaSum += 0.2126 * r + 0.7152 * g + 0.0722 * b
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            satSum += if (mx > 1e-4) (mx - mn) / mx else 0.0
        }
        val n = pixels.size.toDouble()
        return ImageStats(lumaSum / n, satSum / n)
    }

    private fun extractFeatureVector(look: StudioLookPreset): DoubleArray {
        fun f(kind: EditNodeKind, key: String, scale: Double = 1.0): Double {
            val v = (look.nodeRecipes[kind]?.parameters?.get(key) as? NodeParamValue.FloatValue)?.value ?: 0f
            return v.toDouble() / scale
        }
        return doubleArrayOf(
            f(EditNodeKind.EXPOSURE_TONE, EditGraph.PARAM_EXPOSURE_EV, 1.0),
            f(EditNodeKind.EXPOSURE_TONE, EditGraph.PARAM_CONTRAST, 1.0),
            f(EditNodeKind.EXPOSURE_TONE, EditGraph.PARAM_HIGHLIGHTS, 1.0),
            f(EditNodeKind.EXPOSURE_TONE, EditGraph.PARAM_SHADOWS, 1.0),
            f(EditNodeKind.EXPOSURE_TONE, EditGraph.PARAM_WHITES, 1.0),
            f(EditNodeKind.EXPOSURE_TONE, EditGraph.PARAM_BLACKS, 1.0),
            f(EditNodeKind.COLOR_GRADE_LUT, EditGraph.PARAM_VIBRANCE, 1.0),
            f(EditNodeKind.COLOR_GRADE_LUT, EditGraph.PARAM_SATURATION, 1.0),
            f(EditNodeKind.WHITE_BALANCE, EditGraph.PARAM_TEMPERATURE, 1.0),
            f(EditNodeKind.WHITE_BALANCE, EditGraph.PARAM_TINT, 1.0),
            f(EditNodeKind.COLOR_GRADE_LUT, EditGraph.PARAM_GRADE_SHADOW_SAT, 1.0),
            f(EditNodeKind.COLOR_GRADE_LUT, EditGraph.PARAM_GRADE_MID_SAT, 1.0),
            f(EditNodeKind.COLOR_GRADE_LUT, EditGraph.PARAM_GRADE_HIGH_SAT, 1.0),
            f(EditNodeKind.COLOR_GRADE_LUT, EditGraph.PARAM_GRADE_SHADOW_HUE, 360.0),
            f(EditNodeKind.COLOR_GRADE_LUT, EditGraph.PARAM_GRADE_HIGH_HUE, 360.0),
            f(EditNodeKind.SHARPEN_DETAIL, EditGraph.PARAM_CLARITY, 1.0),
            f(EditNodeKind.DEHAZE, EditGraph.PARAM_DEHAZE_STRENGTH, 1.0),
            f(EditNodeKind.FILM_GRAIN, EditGraph.PARAM_GRAIN_AMOUNT, 1.0),
            f(EditNodeKind.VIGNETTE_OPTICS, EditGraph.PARAM_VIGNETTE_AMOUNT, 1.0),
            f(EditNodeKind.BLOOM_GLOW, EditGraph.PARAM_BLOOM_INTENSITY, 1.0),
            f(EditNodeKind.HALATION, EditGraph.PARAM_HALATION_INTENSITY, 1.0)
        )
    }

    private fun euclidean(a: DoubleArray, b: DoubleArray): Double {
        var s = 0.0
        for (i in a.indices) {
            val d = a[i] - b[i]
            s += d * d
        }
        return sqrt(s)
    }
}
