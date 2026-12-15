package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "project_snapshots",
    indices = [
        Index(value = ["photo_uri"]),
        Index(value = ["created_at_millis"])
    ]
)
data class ProjectSnapshotEntity(
    @PrimaryKey
    @ColumnInfo(name = "snapshot_id")
    val snapshotId: String,
    @ColumnInfo(name = "photo_uri")
    val photoUri: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "recipe_json")
    val recipeJson: String,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long
)
