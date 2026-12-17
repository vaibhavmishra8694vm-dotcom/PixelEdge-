package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDraftDao {

    @Query("SELECT * FROM project_drafts ORDER BY updated_at_millis DESC")
    fun observeAllDrafts(): Flow<List<ProjectDraftEntity>>

    @Query("SELECT * FROM project_drafts ORDER BY updated_at_millis DESC")
    suspend fun getAllDrafts(): List<ProjectDraftEntity>

    @Query("SELECT * FROM project_drafts WHERE photo_uri = :photoUri LIMIT 1")
    fun observeDraftByUri(photoUri: String): Flow<ProjectDraftEntity?>

    @Query("SELECT * FROM project_drafts WHERE photo_uri = :photoUri LIMIT 1")
    suspend fun getDraftByUri(photoUri: String): ProjectDraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDraft(draft: ProjectDraftEntity): Long

    @Query("DELETE FROM project_drafts WHERE photo_uri = :photoUri")
    suspend fun deleteDraftByUri(photoUri: String)

    @Query("SELECT COUNT(*) FROM project_drafts")
    fun observeDraftCount(): Flow<Int>
}
