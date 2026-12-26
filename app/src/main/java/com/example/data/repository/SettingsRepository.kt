package com.example.data.repository

import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPreferences
import com.example.data.local.SettingsDataStore
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.domain.model.GallerySortOrder
import com.example.ui.editor.StudioToolId
import kotlinx.coroutines.flow.Flow

class SettingsRepository(
    private val settingsDataStore: SettingsDataStore
) {
    val settings: Flow<AppSettings> = settingsDataStore.settingsFlow
    val exportPreferences: Flow<ExportPreferences> = settingsDataStore.exportPreferencesFlow
    val lastCacheCleanedMillis: Flow<Long> = settingsDataStore.lastCacheCleanedMillisFlow
    val favoriteLookIds: Flow<Set<String>> = settingsDataStore.favoriteLookIdsFlow
    val recentLookIds: Flow<List<String>> = settingsDataStore.recentLookIdsFlow
    val customTextStyles: Flow<List<com.example.core.imaging.TextStylePreset>> = settingsDataStore.customTextStylesFlow
    val pinnedToolIds: Flow<List<StudioToolId>> = settingsDataStore.pinnedToolIdsFlow
    val editClipboardJson: Flow<String?> = settingsDataStore.editClipboardJsonFlow
    val copyEditsOptionsJson: Flow<String?> = settingsDataStore.copyEditsOptionsJsonFlow
    val watermarkPresetsJson: Flow<String?> = settingsDataStore.watermarkPresetsJsonFlow

    suspend fun updateSortOrder(sortOrder: GallerySortOrder) {
        settingsDataStore.setSortOrder(sortOrder)
    }

    suspend fun updateGridColumns(columns: Int) {
        settingsDataStore.setGridColumns(columns)
    }

    suspend fun updateThemeMode(themeMode: AppThemeMode) {
        settingsDataStore.setThemeMode(themeMode)
    }

    suspend fun incrementGestureHintUseCount() {
        settingsDataStore.incrementGestureHintUseCount()
    }

    suspend fun saveExportPreferences(presetId: String?, options: ExportOptions) {
        settingsDataStore.saveExportPreferences(presetId, options)
    }

    suspend fun updateLastCacheCleanedMillis(timestampMillis: Long) {
        settingsDataStore.setLastCacheCleanedMillis(timestampMillis)
    }

    suspend fun toggleFavoriteLookId(lookId: String) {
        settingsDataStore.toggleFavoriteLookId(lookId)
    }

    suspend fun recordRecentLookId(lookId: String) {
        settingsDataStore.recordRecentLookId(lookId)
    }

    suspend fun saveCustomTextStyle(preset: com.example.core.imaging.TextStylePreset) {
        settingsDataStore.saveCustomTextStyle(preset)
    }

    suspend fun deleteCustomTextStyle(presetId: String) {
        settingsDataStore.deleteCustomTextStyle(presetId)
    }

    suspend fun setPinnedToolIds(ids: List<StudioToolId>) {
        settingsDataStore.setPinnedToolIds(ids)
    }

    suspend fun resetPinnedToolIds() {
        settingsDataStore.resetPinnedToolIds()
    }

    suspend fun updateShowGridBadges(show: Boolean) {
        settingsDataStore.setShowGridBadges(show)
    }

    suspend fun updateHideRejectedPhotos(hide: Boolean) {
        settingsDataStore.setHideRejectedPhotos(hide)
    }

    suspend fun updateLanguageTag(tag: String) {
        settingsDataStore.setLanguageTag(tag)
    }

    suspend fun setEditClipboardJson(json: String?) {
        settingsDataStore.setEditClipboardJson(json)
    }

    suspend fun setCopyEditsOptionsJson(json: String) {
        settingsDataStore.setCopyEditsOptionsJson(json)
    }

    suspend fun setWatermarkPresetsJson(json: String) {
        settingsDataStore.setWatermarkPresetsJson(json)
    }

    suspend fun setWelcomeSeen(seen: Boolean) {
        settingsDataStore.setWelcomeSeen(seen)
    }
}
