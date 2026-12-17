package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CustomPresetDao {

    @Query("SELECT * FROM custom_presets ORDER BY updated_at_millis DESC, created_at_millis DESC")
    fun observeAll(): Flow<List<CustomPresetEntity>>

    @Query("SELECT COUNT(*) FROM custom_presets")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM custom_presets ORDER BY updated_at_millis DESC, created_at_millis DESC")
    suspend fun getAllOnce(): List<CustomPresetEntity>

    @Query("SELECT * FROM custom_presets WHERE preset_id = :presetId LIMIT 1")
    suspend fun getById(presetId: String): CustomPresetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CustomPresetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CustomPresetEntity>)

    @Query("DELETE FROM custom_presets WHERE preset_id = :presetId")
    suspend fun deleteById(presetId: String)
}
