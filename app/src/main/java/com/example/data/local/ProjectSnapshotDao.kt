package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class SnapshotCountRow(
    @ColumnInfo(name = "photo_uri")
    val photoUri: String,
    @ColumnInfo(name = "snapshot_count")
    val snapshotCount: Int
)

@Dao
interface ProjectSnapshotDao {

    @Query("SELECT * FROM project_snapshots ORDER BY created_at_millis DESC")
    suspend fun getAllSnapshots(): List<ProjectSnapshotEntity>

    @Query("SELECT * FROM project_snapshots WHERE photo_uri = :photoUri ORDER BY created_at_millis DESC")
    fun observeSnapshotsForPhoto(photoUri: String): Flow<List<ProjectSnapshotEntity>>

    @Query("SELECT * FROM project_snapshots WHERE photo_uri = :photoUri ORDER BY created_at_millis DESC")
    suspend fun getSnapshotsForPhoto(photoUri: String): List<ProjectSnapshotEntity>

    @Query("SELECT * FROM project_snapshots WHERE snapshot_id = :snapshotId LIMIT 1")
    suspend fun getSnapshotById(snapshotId: String): ProjectSnapshotEntity?

    @Query("SELECT photo_uri, COUNT(*) AS snapshot_count FROM project_snapshots GROUP BY photo_uri")
    fun observeSnapshotCountsByUri(): Flow<List<SnapshotCountRow>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnapshot(snapshot: ProjectSnapshotEntity)

    @Query("UPDATE project_snapshots SET name = :newName WHERE snapshot_id = :snapshotId")
    suspend fun renameSnapshot(snapshotId: String, newName: String)

    @Query("UPDATE project_snapshots SET photo_uri = :newPhotoUri WHERE photo_uri = :oldPhotoUri")
    suspend fun rebindPhotoUri(oldPhotoUri: String, newPhotoUri: String)

    @Query("DELETE FROM project_snapshots WHERE snapshot_id = :snapshotId")
    suspend fun deleteSnapshotById(snapshotId: String)

    @Query("DELETE FROM project_snapshots WHERE photo_uri = :photoUri")
    suspend fun deleteSnapshotsForPhoto(photoUri: String)
}
