package com.example.data.repository

import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPreferences
import com.example.data.local.SettingsDataStore
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.domain.model.GallerySortOrder
import kotlinx.coroutines.flow.Flow

class SettingsRepository(
    private val settingsDataStore: SettingsDataStore
) {
    val settings: Flow<AppSettings> = settingsDataStore.settingsFlow
    val exportPreferences: Flow<ExportPreferences> = settingsDataStore.exportPreferencesFlow
    val lastCacheCleanedMillis: Flow<Long> = settingsDataStore.lastCacheCleanedMillisFlow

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
}
