package com.example.data.repository

import android.content.Context
import android.net.Uri
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.graph.EditGraph
import com.example.core.graph.EditSnapshot
import com.example.core.graph.PxeRecipeCodec
import com.example.core.graph.PxeRecipeDocument
import com.example.data.local.ProjectDraftDao
import com.example.data.local.ProjectDraftEntity
import com.example.data.local.ProjectSnapshotDao
import com.example.data.local.ProjectSnapshotEntity
import com.example.domain.model.ProjectDraft
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Off-main-thread repository managing Room drafts, named snapshots, and SAF `.pxe` recipe I/O.
 * Uses serialized mutexes, monotonic write tokens, and payload deduplication to prevent stale or
 * duplicate Room writes under rapid slider/mask edits.
 */
class ProjectDraftRepository(
    private val appContext: Context,
    private val draftDao: ProjectDraftDao,
    private val snapshotDao: ProjectSnapshotDao,
    private val dispatchers: DispatcherProvider
) {
    private val draftWriteMutex = Mutex()
    private val snapshotWriteMutex = Mutex()
    private val latestDraftGenByUri = HashMap<String, Long>()
    private val lastPersistedGraphJsonByUri = HashMap<String, String>()
    fun observeAllDrafts(): Flow<List<ProjectDraft>> =
        draftDao.observeAllDrafts().map { list -> list.map { it.toDomain() } }

    fun observeDraftByUri(photoUri: String): Flow<ProjectDraft?> =
        draftDao.observeDraftByUri(photoUri).map { it?.toDomain() }

    fun observeDraftCount(): Flow<Int> = draftDao.observeDraftCount()

    suspend fun getDraftByUri(photoUri: String): ProjectDraft? = withContext(dispatchers.io) {
        draftDao.getDraftByUri(photoUri)?.toDomain()
    }

    suspend fun saveDraft(draft: ProjectDraft): Long = withContext(dispatchers.io) {
        draftWriteMutex.withLock {
            lastPersistedGraphJsonByUri[draft.photoUri] = draft.graphJson
            draftDao.upsertDraft(draft.toEntity())
        }
    }

    suspend fun saveDraftIfLatest(
        draft: ProjectDraft,
        generation: Long,
        isCurrentGeneration: (Long) -> Boolean = { true }
    ): Boolean = withContext(dispatchers.io) {
        draftWriteMutex.withLock {
            if (!isCurrentGeneration(generation)) return@withLock false
            val highestSeen = latestDraftGenByUri[draft.photoUri] ?: 0L
            if (generation < highestSeen) return@withLock false
            latestDraftGenByUri[draft.photoUri] = generation
            if (lastPersistedGraphJsonByUri[draft.photoUri] == draft.graphJson) {
                return@withLock false
            }
            draftDao.upsertDraft(draft.toEntity())
            lastPersistedGraphJsonByUri[draft.photoUri] = draft.graphJson
            true
        }
    }

    suspend fun deleteDraftByUri(photoUri: String) = withContext(dispatchers.io) {
        draftWriteMutex.withLock {
            latestDraftGenByUri.remove(photoUri)
            lastPersistedGraphJsonByUri.remove(photoUri)
            draftDao.deleteDraftByUri(photoUri)
        }
    }

    suspend fun getSnapshotsForPhoto(photoUri: String): List<EditSnapshot> = withContext(dispatchers.io) {
        snapshotDao.getSnapshotsForPhoto(photoUri).mapNotNull { entity ->
            when (val decoded = PxeRecipeCodec.decode(entity.recipeJson)) {
                is AppResult.Success -> EditSnapshot(
                    id = entity.snapshotId,
                    name = entity.name,
                    createdAtMillis = entity.createdAtMillis,
                    graph = decoded.data.graph
                )
                else -> null
            }
        }
    }

    suspend fun saveSnapshot(photoUri: String, snapshot: EditSnapshot) = withContext(dispatchers.io) {
        snapshotWriteMutex.withLock {
            val recipeJson = PxeRecipeCodec.encode(
                graph = snapshot.graph,
                snapshots = emptyList(),
                pretty = false
            )
            snapshotDao.upsertSnapshot(
                ProjectSnapshotEntity(
                    snapshotId = snapshot.id,
                    photoUri = photoUri,
                    name = snapshot.name,
                    recipeJson = recipeJson,
                    createdAtMillis = snapshot.createdAtMillis
                )
            )
        }
    }

    suspend fun deleteSnapshot(snapshotId: String) = withContext(dispatchers.io) {
        snapshotWriteMutex.withLock {
            snapshotDao.deleteSnapshotById(snapshotId)
        }
    }

    suspend fun exportPxeRecipeToUri(
        destinationUri: Uri,
        graph: EditGraph,
        snapshots: List<EditSnapshot>
    ): AppResult<Int> = withContext(dispatchers.io) {
        try {
            val payload = PxeRecipeCodec.encode(graph = graph, snapshots = snapshots, pretty = true)
            val bytes = payload.toByteArray(Charsets.UTF_8)
            appContext.contentResolver.openOutputStream(destinationUri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: return@withContext AppResult.Error(
                message = "Unable to open destination file for .pxe export.",
                reason = ErrorReason.IO_FAILURE
            )
            AppResult.Success(bytes.size)
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Failed to export .pxe recipe: ${t.localizedMessage ?: "unknown"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        }
    }

    suspend fun importPxeRecipeFromUri(sourceUri: Uri): AppResult<PxeRecipeDocument> =
        withContext(dispatchers.io) {
            try {
                val rawText = appContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                    val maxBytes = 2 * 1024 * 1024 // 2MB safety cap for JSON recipes
                    val data = input.readNBytes(maxBytes)
                    data.toString(Charsets.UTF_8)
                } ?: return@withContext AppResult.Error(
                    message = "Unable to open selected .pxe recipe file.",
                    reason = ErrorReason.FILE_NOT_FOUND
                )
                PxeRecipeCodec.decode(rawText)
            } catch (t: Throwable) {
                AppResult.Error(
                    message = "Failed to import .pxe recipe: ${t.localizedMessage ?: "unknown"}",
                    cause = t,
                    reason = ErrorReason.IO_FAILURE
                )
            }
        }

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
