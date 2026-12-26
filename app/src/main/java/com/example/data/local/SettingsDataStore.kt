package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.common.AppConstants
import com.example.core.imaging.ExportColorProfileOption
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportMetadataMode
import com.example.core.imaging.ExportNamingConfig
import com.example.core.imaging.ExportNamingTemplate
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPreferences
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.TextOverlayCodec
import com.example.core.imaging.TextStylePreset
import com.example.core.imaging.ExportScaleMode
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.domain.model.GallerySortOrder
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.StudioToolId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.pixelEdgeDataStore: DataStore<Preferences> by preferencesDataStore(
    name = AppConstants.SETTINGS_DATASTORE_NAME
)

class SettingsDataStore(
    private val context: Context
) {
    private object Keys {
        val DEFAULT_SORT_ORDER = stringPreferencesKey("default_sort_order")
        val GRID_COLUMNS = intPreferencesKey("grid_columns")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val GESTURE_HINT_USE_COUNT = intPreferencesKey("gesture_hint_use_count")
        val EXPORT_PRESET_ID = stringPreferencesKey("export_preset_id")
        val EXPORT_FORMAT = stringPreferencesKey("export_format")
        val EXPORT_QUALITY = intPreferencesKey("export_quality")
        val EXPORT_SCALE = stringPreferencesKey("export_scale")
        val EXPORT_COLOR_PROFILE = stringPreferencesKey("export_color_profile")
        val EXPORT_METADATA_MODE = stringPreferencesKey("export_metadata_mode")
        val EXPORT_USE_16_BIT = booleanPreferencesKey("export_use_16_bit")
        val EXPORT_TIFF_DEFLATE = booleanPreferencesKey("export_tiff_deflate")
        val EXPORT_NAMING_TEMPLATE = stringPreferencesKey("export_naming_template")
        val EXPORT_NAMING_PREFIX = stringPreferencesKey("export_naming_prefix")
        val EXPORT_NAMING_SUFFIX = stringPreferencesKey("export_naming_suffix")
        val EXPORT_NAMING_INCLUDE_SEQ = booleanPreferencesKey("export_naming_include_seq")
        val EXPORT_OUTPUT_SUBFOLDER = stringPreferencesKey("export_output_subfolder")
        val LAST_CACHE_CLEANED_MILLIS = longPreferencesKey("last_cache_cleaned_millis")
        val FAVORITE_LOOK_IDS = stringPreferencesKey("favorite_look_ids")
        val RECENT_LOOK_IDS = stringPreferencesKey("recent_look_ids")
        val CUSTOM_TEXT_STYLES_JSON = stringPreferencesKey("custom_text_styles_json")
        val PINNED_TOOL_IDS = stringPreferencesKey("pinned_tool_ids")
        val SHOW_GRID_BADGES = booleanPreferencesKey("show_grid_badges")
        val HIDE_REJECTED_PHOTOS = booleanPreferencesKey("hide_rejected_photos")
        val LANGUAGE_TAG = stringPreferencesKey("language_tag")
        val EDIT_CLIPBOARD_JSON = stringPreferencesKey("edit_clipboard_json")
        val COPY_EDITS_OPTIONS_JSON = stringPreferencesKey("copy_edits_options_json")
        val WATERMARK_PRESETS_JSON = stringPreferencesKey("watermark_presets_json")
        val WELCOME_SEEN = booleanPreferencesKey("welcome_seen")
    }

    val settingsFlow: Flow<AppSettings> = context.pixelEdgeDataStore.data
        .catch { ex ->
            if (ex is IOException) {
                emit(emptyPreferences())
            } else {
                throw ex
            }
        }
        .map { prefs ->
            val sortOrder = GallerySortOrder.fromKey(prefs[Keys.DEFAULT_SORT_ORDER])
            val cols = (prefs[Keys.GRID_COLUMNS] ?: AppConstants.DEFAULT_GRID_COLUMNS)
                .coerceIn(AppConstants.MIN_GRID_COLUMNS, AppConstants.MAX_GRID_COLUMNS)
            val themeMode = AppThemeMode.fromKey(prefs[Keys.THEME_MODE])
            val hintUseCount = (prefs[Keys.GESTURE_HINT_USE_COUNT] ?: 0).coerceAtLeast(0)
            AppSettings(
                defaultSortOrder = sortOrder,
                gridColumns = cols,
                themeMode = themeMode,
                gestureHintUseCount = hintUseCount,
                showGridBadges = prefs[Keys.SHOW_GRID_BADGES] ?: true,
                hideRejectedPhotos = prefs[Keys.HIDE_REJECTED_PHOTOS] ?: false,
                languageTag = prefs[Keys.LANGUAGE_TAG] ?: "",
                welcomeSeen = prefs[Keys.WELCOME_SEEN] ?: false
            )
        }

    val lastCacheCleanedMillisFlow: Flow<Long> = context.pixelEdgeDataStore.data
        .catch { ex ->
            if (ex is IOException) {
                emit(emptyPreferences())
            } else {
                throw ex
            }
        }
        .map { prefs -> prefs[Keys.LAST_CACHE_CLEANED_MILLIS] ?: 0L }

    val exportPreferencesFlow: Flow<ExportPreferences> = context.pixelEdgeDataStore.data
        .catch { ex ->
            if (ex is IOException) {
                emit(emptyPreferences())
            } else {
                throw ex
            }
        }
        .map { prefs ->
            val namingConfig = ExportNamingConfig(
                template = ExportNamingTemplate.fromStoredId(prefs[Keys.EXPORT_NAMING_TEMPLATE]),
                prefix = prefs[Keys.EXPORT_NAMING_PREFIX] ?: "",
                suffix = prefs[Keys.EXPORT_NAMING_SUFFIX] ?: ExportNamingConfig.DEFAULT_SUFFIX,
                includeSequence = prefs[Keys.EXPORT_NAMING_INCLUDE_SEQ] ?: false,
                outputSubfolder = prefs[Keys.EXPORT_OUTPUT_SUBFOLDER] ?: ExportNamingConfig.DEFAULT_SUBFOLDER
            ).sanitized()
            val storedPreset = ExportPresetProfile.fromStoredId(prefs[Keys.EXPORT_PRESET_ID])
            val hasExplicitOptions = prefs[Keys.EXPORT_FORMAT] != null
            if (!hasExplicitOptions) {
                val basePreset = storedPreset ?: ExportPresetProfile.ARCHIVAL_HIGH_QUALITY
                ExportPreferences(
                    presetId = basePreset.id,
                    options = basePreset.toExportOptions().copy(namingConfig = namingConfig)
                )
            } else {
                val metaMode = ExportMetadataMode.fromStoredName(prefs[Keys.EXPORT_METADATA_MODE])
                    ?: ExportMetadataMode.PRESERVE_ESSENTIAL
                val options = ExportOptions(
                    format = ExportFormat.fromStoredName(prefs[Keys.EXPORT_FORMAT]),
                    quality = prefs[Keys.EXPORT_QUALITY] ?: ExportOptions.DEFAULT_QUALITY,
                    scaleMode = ExportScaleMode.fromStoredName(prefs[Keys.EXPORT_SCALE]),
                    colorProfile = ExportColorProfileOption.fromStoredName(prefs[Keys.EXPORT_COLOR_PROFILE]),
                    preserveExif = metaMode != ExportMetadataMode.STRIP_ALL,
                    metadataMode = metaMode,
                    use16BitPipeline = prefs[Keys.EXPORT_USE_16_BIT] ?: true,
                    activePresetId = storedPreset?.id,
                    namingConfig = namingConfig,
                    tiffDeflateCompression = prefs[Keys.EXPORT_TIFF_DEFLATE] ?: true
                ).withAutoMatchedPreset()
                ExportPreferences(
                    presetId = options.activePresetId,
                    options = options
                )
            }
        }

    suspend fun setSortOrder(sortOrder: GallerySortOrder) {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_SORT_ORDER] = sortOrder.key
        }
    }

    suspend fun setGridColumns(columns: Int) {
        val clamped = columns.coerceIn(AppConstants.MIN_GRID_COLUMNS, AppConstants.MAX_GRID_COLUMNS)
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.GRID_COLUMNS] = clamped
        }
    }

    suspend fun setThemeMode(themeMode: AppThemeMode) {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = themeMode.key
        }
    }

    suspend fun incrementGestureHintUseCount() {
        context.pixelEdgeDataStore.edit { prefs ->
            val current = (prefs[Keys.GESTURE_HINT_USE_COUNT] ?: 0).coerceAtLeast(0)
            if (current < 10) {
                prefs[Keys.GESTURE_HINT_USE_COUNT] = current + 1
            }
        }
    }

    suspend fun saveExportPreferences(presetId: String?, options: ExportOptions) {
        val clean = options.sanitized().withAutoMatchedPreset()
        val naming = clean.namingConfig.sanitized()
        val resolvedPresetId = presetId ?: clean.activePresetId ?: "custom"
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.EXPORT_PRESET_ID] = resolvedPresetId
            prefs[Keys.EXPORT_FORMAT] = clean.format.name
            prefs[Keys.EXPORT_QUALITY] = clean.quality
            prefs[Keys.EXPORT_SCALE] = clean.scaleMode.name
            prefs[Keys.EXPORT_COLOR_PROFILE] = clean.colorProfile.name
            prefs[Keys.EXPORT_METADATA_MODE] = clean.effectiveMetadataMode.name
            prefs[Keys.EXPORT_USE_16_BIT] = clean.use16BitPipeline
            prefs[Keys.EXPORT_TIFF_DEFLATE] = clean.tiffDeflateCompression
            prefs[Keys.EXPORT_NAMING_TEMPLATE] = naming.template.id
            prefs[Keys.EXPORT_NAMING_PREFIX] = naming.prefix
            prefs[Keys.EXPORT_NAMING_SUFFIX] = naming.suffix
            prefs[Keys.EXPORT_NAMING_INCLUDE_SEQ] = naming.includeSequence
            prefs[Keys.EXPORT_OUTPUT_SUBFOLDER] = naming.outputSubfolder
        }
    }

    val favoriteLookIdsFlow: Flow<Set<String>> = context.pixelEdgeDataStore.data
        .catch { ex -> if (ex is IOException) emit(emptyPreferences()) else throw ex }
        .map { prefs ->
            prefs[Keys.FAVORITE_LOOK_IDS]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                ?: emptySet()
        }

    val recentLookIdsFlow: Flow<List<String>> = context.pixelEdgeDataStore.data
        .catch { ex -> if (ex is IOException) emit(emptyPreferences()) else throw ex }
        .map { prefs ->
            prefs[Keys.RECENT_LOOK_IDS]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList()
        }

    suspend fun toggleFavoriteLookId(lookId: String) {
        val cleanId = lookId.trim()
        if (cleanId.isEmpty()) return
        context.pixelEdgeDataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_LOOK_IDS]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toMutableSet()
                ?: LinkedHashSet()
            if (!current.add(cleanId)) current.remove(cleanId)
            prefs[Keys.FAVORITE_LOOK_IDS] = current.joinToString(",")
        }
    }

    suspend fun recordRecentLookId(lookId: String, maxItems: Int = 20) {
        val cleanId = lookId.trim()
        if (cleanId.isEmpty()) return
        context.pixelEdgeDataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_LOOK_IDS]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() && it != cleanId }
                ?.toMutableList()
                ?: mutableListOf()
            current.add(0, cleanId)
            prefs[Keys.RECENT_LOOK_IDS] = current.take(maxItems).joinToString(",")
        }
    }

    val customTextStylesFlow: Flow<List<TextStylePreset>> = context.pixelEdgeDataStore.data
        .catch { ex -> if (ex is IOException) emit(emptyPreferences()) else throw ex }
        .map { prefs -> TextOverlayCodec.decodeStylePresets(prefs[Keys.CUSTOM_TEXT_STYLES_JSON]) }

    suspend fun saveCustomTextStyle(preset: TextStylePreset) {
        context.pixelEdgeDataStore.edit { prefs ->
            val current = TextOverlayCodec.decodeStylePresets(prefs[Keys.CUSTOM_TEXT_STYLES_JSON]).toMutableList()
            val clean = preset.copy(isCustom = true)
            val idx = current.indexOfFirst { it.id == clean.id }
            if (idx >= 0) current[idx] = clean else current.add(0, clean)
            prefs[Keys.CUSTOM_TEXT_STYLES_JSON] = TextOverlayCodec.encodeStylePresets(current.take(24))
        }
    }

    suspend fun deleteCustomTextStyle(presetId: String) {
        context.pixelEdgeDataStore.edit { prefs ->
            val current = TextOverlayCodec.decodeStylePresets(prefs[Keys.CUSTOM_TEXT_STYLES_JSON])
                .filterNot { it.id == presetId }
            prefs[Keys.CUSTOM_TEXT_STYLES_JSON] = TextOverlayCodec.encodeStylePresets(current)
        }
    }

    val pinnedToolIdsFlow: Flow<List<StudioToolId>> = context.pixelEdgeDataStore.data
        .catch { ex -> if (ex is IOException) emit(emptyPreferences()) else throw ex }
        .map { prefs -> StudioToolCatalog.decodePinnedToolIds(prefs[Keys.PINNED_TOOL_IDS]) }

    suspend fun setPinnedToolIds(ids: List<StudioToolId>) {
        context.pixelEdgeDataStore.edit { prefs ->
            val encoded = StudioToolCatalog.encodePinnedToolIds(ids)
            if (encoded.isEmpty()) {
                prefs.remove(Keys.PINNED_TOOL_IDS)
            } else {
                prefs[Keys.PINNED_TOOL_IDS] = encoded
            }
        }
    }

    suspend fun resetPinnedToolIds() {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs.remove(Keys.PINNED_TOOL_IDS)
        }
    }

    suspend fun setLastCacheCleanedMillis(timestampMillis: Long) {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.LAST_CACHE_CLEANED_MILLIS] = timestampMillis.coerceAtLeast(0L)
        }
    }

    suspend fun setShowGridBadges(show: Boolean) {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.SHOW_GRID_BADGES] = show
        }
    }

    suspend fun setHideRejectedPhotos(hide: Boolean) {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.HIDE_REJECTED_PHOTOS] = hide
        }
    }

    suspend fun setLanguageTag(tag: String) {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.LANGUAGE_TAG] = tag.trim()
        }
    }

    val editClipboardJsonFlow: Flow<String?> = context.pixelEdgeDataStore.data
        .catch { ex -> if (ex is IOException) emit(emptyPreferences()) else throw ex }
        .map { prefs -> prefs[Keys.EDIT_CLIPBOARD_JSON] }

    suspend fun setEditClipboardJson(json: String?) {
        context.pixelEdgeDataStore.edit { prefs ->
            if (json.isNullOrBlank()) prefs.remove(Keys.EDIT_CLIPBOARD_JSON)
            else prefs[Keys.EDIT_CLIPBOARD_JSON] = json
        }
    }

    val copyEditsOptionsJsonFlow: Flow<String?> = context.pixelEdgeDataStore.data
        .catch { ex -> if (ex is IOException) emit(emptyPreferences()) else throw ex }
        .map { prefs -> prefs[Keys.COPY_EDITS_OPTIONS_JSON] }

    suspend fun setCopyEditsOptionsJson(json: String) {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.COPY_EDITS_OPTIONS_JSON] = json
        }
    }

    val watermarkPresetsJsonFlow: Flow<String?> = context.pixelEdgeDataStore.data
        .catch { ex -> if (ex is IOException) emit(emptyPreferences()) else throw ex }
        .map { prefs -> prefs[Keys.WATERMARK_PRESETS_JSON] }

    suspend fun setWatermarkPresetsJson(json: String) {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.WATERMARK_PRESETS_JSON] = json
        }
    }

    suspend fun setWelcomeSeen(seen: Boolean) {
        context.pixelEdgeDataStore.edit { prefs ->
            prefs[Keys.WELCOME_SEEN] = seen
        }
    }
}
