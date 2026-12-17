package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "favorite_photos",
    indices = [Index(value = ["starred_at_millis"])]
)
data class FavoritePhotoEntity(
    @PrimaryKey
    @ColumnInfo(name = "photo_uri")
    val photoUri: String,
    @ColumnInfo(name = "starred_at_millis")
    val starredAtMillis: Long
)
