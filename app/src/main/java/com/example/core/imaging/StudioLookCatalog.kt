package com.example.core.imaging

import android.content.Context
import android.content.res.AssetManager
import com.example.core.common.AppResult
import com.example.core.graph.StudioLookPackCodec
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Lazy, offline, data-driven loader for built-in PixelEdge look packs under
 * `assets/looks/<category>.json` using the standard `pixeledge.lookpack` format.
 *
 * Each category file is parsed once on demand and cached in memory.
 */
object StudioLookCatalog {

    const val LOOKS_ASSET_DIR = "looks"

    @Volatile
    private var assetManager: AssetManager? = null

    private val loadedPacks = ConcurrentHashMap<LookPackCategory, List<StudioLookPreset>>()

    @Volatile
    private var allLoadedCache: List<StudioLookPreset>? = null

    @Volatile
    private var indexByIdCache: Map<String, StudioLookPreset>? = null

    fun initialize(context: Context) {
        assetManager = context.applicationContext.assets
    }

    /**
     * Clears cached packs (used in unit tests or after explicit asset re-initialization).
     */
    fun clearCache() {
        loadedPacks.clear()
        allLoadedCache = null
        indexByIdCache = null
    }

    /**
     * Loads and caches a single built-in look pack category lazily.
     */
    fun loadCategory(category: LookPackCategory): List<StudioLookPreset> {
        val fileName = category.assetFileName ?: return emptyList()
        loadedPacks[category]?.let { return it }
        synchronized(this) {
            loadedPacks[category]?.let { return it }
            val json = readPackJson(fileName) ?: return emptyList()
            val decoded = when (val res = StudioLookPackCodec.decodeBuiltInPack(json)) {
                is AppResult.Success -> res.data.presets.map { preset ->
                    preset.copy(isBuiltIn = true, category = category)
                }
                is AppResult.Error, AppResult.Loading -> emptyList()
            }
            if (decoded.isNotEmpty()) {
                loadedPacks[category] = decoded
                allLoadedCache = null
                indexByIdCache = null
            }
            return decoded
        }
    }

    /**
     * Returns all built-in looks across all 16 packs, loading any missing packs lazily.
     */
    val builtInLooks: List<StudioLookPreset>
        get() {
            allLoadedCache?.let { return it }
            synchronized(this) {
                allLoadedCache?.let { return it }
                val all = ArrayList<StudioLookPreset>(160)
                for (category in LookPackCategory.builtInPacks) {
                    all.addAll(loadCategory(category))
                }
                if (all.isNotEmpty()) {
                    allLoadedCache = all
                    indexByIdCache = all.associateBy { it.id }
                }
                return all
            }
        }

    fun findBuiltIn(id: String?): StudioLookPreset? {
        if (id.isNullOrBlank()) return null
        indexByIdCache?.get(id)?.let { return it }
        for (pack in loadedPacks.values) {
            pack.firstOrNull { it.id == id }?.let { return it }
        }
        return builtInLooks.firstOrNull { it.id == id }
    }

    /**
     * Filters built-in and custom presets for the Styles UI without eagerly parsing
     * unrelated category packs when a single category is selected.
     */
    fun filterLooks(
        builtIn: List<StudioLookPreset>? = null,
        customPresets: List<StudioLookPreset> = emptyList(),
        category: LookPackCategory = LookPackCategory.ALL,
        favoriteIds: Set<String> = emptySet(),
        recentIds: List<String> = emptyList()
    ): List<StudioLookPreset> {
        return when (category) {
            LookPackCategory.ALL -> customPresets + (builtIn ?: builtInLooks)
            LookPackCategory.CUSTOM -> customPresets
            LookPackCategory.FAVORITES -> {
                if (favoriteIds.isEmpty()) emptyList()
                else (customPresets + (builtIn ?: builtInLooks)).filter { it.id in favoriteIds }
            }
            LookPackCategory.RECENT -> {
                if (recentIds.isEmpty()) emptyList()
                else {
                    val pool = (customPresets + (builtIn ?: builtInLooks)).associateBy { it.id }
                    recentIds.mapNotNull { pool[it] }
                }
            }
            else -> {
                val categoryBuiltIns = if (builtIn != null) {
                    builtIn.filter { it.category == category }
                } else {
                    loadCategory(category)
                }
                customPresets.filter { it.category == category } + categoryBuiltIns
            }
        }
    }

    private fun readPackJson(fileName: String): String? {
        val assetPath = "$LOOKS_ASSET_DIR/$fileName"
        assetManager?.let { am ->
            return runCatching {
                am.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull()
        }
        // Fallback for pure JVM unit tests running without Robolectric/AssetManager.
        val candidates = listOf(
            File("app/src/main/assets/$assetPath"),
            File("src/main/assets/$assetPath")
        )
        val file = candidates.firstOrNull { it.isFile } ?: return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }
}
