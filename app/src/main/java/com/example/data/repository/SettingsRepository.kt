package com.example.data.repository

import com.example.data.local.SettingsDataStore
import com.example.domain.model.AppSettings
import com.example.domain.model.GallerySortOrder
import kotlinx.coroutines.flow.Flow

class SettingsRepository(
    private val settingsDataStore: SettingsDataStore
) {
    val settings: Flow<AppSettings> = settingsDataStore.settingsFlow

    suspend fun updateSortOrder(sortOrder: GallerySortOrder) {
        settingsDataStore.setSortOrder(sortOrder)
    }

    suspend fun updateGridColumns(columns: Int) {
        settingsDataStore.setGridColumns(columns)
    }
}
