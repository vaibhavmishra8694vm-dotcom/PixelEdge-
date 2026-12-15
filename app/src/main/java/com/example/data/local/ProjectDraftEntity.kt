package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "project_drafts",
    indices = [
        Index(value = ["photo_uri"], unique = true),
        Index(value = ["updated_at_millis"])
    ]
)
data class ProjectDraftEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "photo_uri")
    val photoUri: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "format_name")
    val formatName: String,
    @ColumnInfo(name = "width")
    val width: Int,
    @ColumnInfo(name = "height")
    val height: Int,
    @ColumnInfo(name = "graph_json")
    val graphJson: String,
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long
)
