package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.common.AppConstants
import com.example.domain.model.AppSettings
import com.example.domain.model.GallerySortOrder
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
            AppSettings(
                defaultSortOrder = sortOrder,
                gridColumns = cols
            )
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
}
