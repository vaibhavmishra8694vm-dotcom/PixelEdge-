package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryOrganizationDao {

    // ── Per-photo metadata ───────────────────────────────────────────────────

    @Query("SELECT * FROM photo_metadata")
    fun observeAllMetadata(): Flow<List<PhotoMetadataEntity>>

    @Query("SELECT * FROM photo_metadata")
    suspend fun getAllMetadata(): List<PhotoMetadataEntity>

    @Query("SELECT * FROM photo_metadata WHERE photo_uri = :photoUri")
    suspend fun getMetadataByUri(photoUri: String): PhotoMetadataEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMetadata(entity: PhotoMetadataEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAllMetadata(entities: List<PhotoMetadataEntity>)

    @Query("DELETE FROM photo_metadata WHERE photo_uri = :photoUri")
    suspend fun deleteMetadataByUri(photoUri: String)

    @Query("DELETE FROM photo_metadata WHERE photo_uri IN (:uris)")
    suspend fun deleteMetadataByUris(uris: List<String>)

    // ── Albums ───────────────────────────────────────────────────────────────

    @Query("SELECT * FROM user_albums ORDER BY sort_order ASC, created_at_millis ASC")
    fun observeAllAlbums(): Flow<List<UserAlbumEntity>>

    @Query("SELECT * FROM user_albums ORDER BY sort_order ASC, created_at_millis ASC")
    suspend fun getAllAlbums(): List<UserAlbumEntity>

    @Query("SELECT * FROM user_albums WHERE album_id = :albumId")
    suspend fun getAlbumById(albumId: String): UserAlbumEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlbum(album: UserAlbumEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAllAlbums(albums: List<UserAlbumEntity>)

    @Query("UPDATE user_albums SET name = :newName WHERE album_id = :albumId")
    suspend fun renameAlbum(albumId: String, newName: String)

    @Query("DELETE FROM user_albums WHERE album_id = :albumId")
    suspend fun deleteAlbumById(albumId: String)

    // ── Album cross-references ───────────────────────────────────────────────

    @Query("SELECT * FROM album_photo_cross_ref ORDER BY added_at_millis DESC")
    fun observeAllAlbumCrossRefs(): Flow<List<AlbumPhotoCrossRefEntity>>

    @Query("SELECT * FROM album_photo_cross_ref ORDER BY added_at_millis DESC")
    suspend fun getAllAlbumCrossRefs(): List<AlbumPhotoCrossRefEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlbumPhotoCrossRef(crossRef: AlbumPhotoCrossRefEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllAlbumPhotoCrossRefs(crossRefs: List<AlbumPhotoCrossRefEntity>): List<Long>

    @Query("DELETE FROM album_photo_cross_ref WHERE album_id = :albumId AND photo_uri = :photoUri")
    suspend fun removePhotoFromAlbum(albumId: String, photoUri: String)

    @Query("DELETE FROM album_photo_cross_ref WHERE album_id = :albumId AND photo_uri IN (:photoUris)")
    suspend fun removePhotosFromAlbum(albumId: String, photoUris: List<String>)

    @Query("DELETE FROM album_photo_cross_ref WHERE photo_uri IN (:uris)")
    suspend fun deleteCrossRefsByUris(uris: List<String>)

    // ── Favorites helper for backup / cleanup ────────────────────────────────

    @Query("SELECT * FROM favorite_photos")
    suspend fun getAllFavorites(): List<FavoritePhotoEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllFavoritesIgnore(entities: List<FavoritePhotoEntity>): List<Long>

    @Query("DELETE FROM favorite_photos WHERE photo_uri IN (:uris)")
    suspend fun deleteFavoritesByUris(uris: List<String>)
}
