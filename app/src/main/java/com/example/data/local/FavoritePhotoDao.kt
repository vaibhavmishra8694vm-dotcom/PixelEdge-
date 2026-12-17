package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FavoritePhotoDao {

    @Query("SELECT photo_uri FROM favorite_photos ORDER BY starred_at_millis DESC")
    fun observeFavoriteUris(): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM favorite_photos WHERE photo_uri = :photoUri)")
    fun observeIsFavorite(photoUri: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM favorite_photos WHERE photo_uri = :photoUri)")
    suspend fun isFavorite(photoUri: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFavorite(entity: FavoritePhotoEntity)

    @Query("DELETE FROM favorite_photos WHERE photo_uri = :photoUri")
    suspend fun deleteFavorite(photoUri: String)
}
