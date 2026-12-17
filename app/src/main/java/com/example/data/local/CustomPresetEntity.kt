package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "custom_presets",
    indices = [
        Index(value = ["updated_at_millis"])
    ]
)
data class CustomPresetEntity(
    @PrimaryKey
    @ColumnInfo(name = "preset_id")
    val presetId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "subtitle")
    val subtitle: String,
    @ColumnInfo(name = "recipe_json")
    val recipeJson: String,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long
)
