package com.example.data.repository

import com.example.data.local.ProjectDraftDao
import com.example.data.local.ProjectDraftEntity
import com.example.domain.model.ProjectDraft
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class ProjectDraftRepository(
    private val draftDao: ProjectDraftDao
) {
    fun observeAllDrafts(): Flow<List<ProjectDraft>> =
        draftDao.observeAllDrafts().map { list -> list.map { it.toDomain() } }

    fun observeDraftByUri(photoUri: String): Flow<ProjectDraft?> =
        draftDao.observeDraftByUri(photoUri).map { it?.toDomain() }

    fun observeDraftCount(): Flow<Int> = draftDao.observeDraftCount()

    suspend fun saveDraft(draft: ProjectDraft): Long =
        draftDao.upsertDraft(draft.toEntity())

    suspend fun deleteDraftByUri(photoUri: String) =
        draftDao.deleteDraftByUri(photoUri)

    private fun ProjectDraftEntity.toDomain() = ProjectDraft(
        id = id,
        photoUri = photoUri,
        displayName = displayName,
        formatName = formatName,
        width = width,
        height = height,
        graphJson = graphJson,
        updatedAtMillis = updatedAtMillis
    )

    private fun ProjectDraft.toEntity() = ProjectDraftEntity(
        id = id,
        photoUri = photoUri,
        displayName = displayName,
        formatName = formatName,
        width = width,
        height = height,
        graphJson = graphJson,
        updatedAtMillis = updatedAtMillis
    )
}
