package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectSnapshotDao {

    @Query("SELECT * FROM project_snapshots WHERE photo_uri = :photoUri ORDER BY created_at_millis DESC")
    fun observeSnapshotsForPhoto(photoUri: String): Flow<List<ProjectSnapshotEntity>>

    @Query("SELECT * FROM project_snapshots WHERE photo_uri = :photoUri ORDER BY created_at_millis DESC")
    suspend fun getSnapshotsForPhoto(photoUri: String): List<ProjectSnapshotEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnapshot(snapshot: ProjectSnapshotEntity)

    @Query("DELETE FROM project_snapshots WHERE snapshot_id = :snapshotId")
    suspend fun deleteSnapshotById(snapshotId: String)

    @Query("DELETE FROM project_snapshots WHERE photo_uri = :photoUri")
    suspend fun deleteSnapshotsForPhoto(photoUri: String)
}
