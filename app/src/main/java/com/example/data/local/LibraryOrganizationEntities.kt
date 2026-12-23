package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "photo_metadata",
    indices = [
        Index(value = ["star_rating"]),
        Index(value = ["flag"]),
        Index(value = ["color_label"])
    ]
)
data class PhotoMetadataEntity(
    @PrimaryKey
    @ColumnInfo(name = "photo_uri")
    val photoUri: String,
    @ColumnInfo(name = "star_rating")
    val starRating: Int = 0,
    @ColumnInfo(name = "flag")
    val flag: String = "NONE",
    @ColumnInfo(name = "color_label")
    val colorLabel: String = "NONE",
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long = 0L
)

@Entity(
    tableName = "user_albums",
    indices = [Index(value = ["sort_order"])]
)
data class UserAlbumEntity(
    @PrimaryKey
    @ColumnInfo(name = "album_id")
    val albumId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int = 0
)

@Entity(
    tableName = "album_photo_cross_ref",
    primaryKeys = ["album_id", "photo_uri"],
    foreignKeys = [
        ForeignKey(
            entity = UserAlbumEntity::class,
            parentColumns = ["album_id"],
            childColumns = ["album_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["album_id"]),
        Index(value = ["photo_uri"])
    ]
)
data class AlbumPhotoCrossRefEntity(
    @ColumnInfo(name = "album_id")
    val albumId: String,
    @ColumnInfo(name = "photo_uri")
    val photoUri: String,
    @ColumnInfo(name = "added_at_millis")
    val addedAtMillis: Long
)
