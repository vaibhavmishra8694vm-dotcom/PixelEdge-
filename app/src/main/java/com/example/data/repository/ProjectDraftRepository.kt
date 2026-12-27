package com.example.data.repository

import android.content.Context
import android.net.Uri
import com.example.core.common.AppResult
import com.example.core.common.BoundedStreamReader
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.common.StreamSizeLimitExceededException
import com.example.core.graph.EditGraph
import com.example.core.graph.EditSnapshot
import com.example.core.graph.PxeIntegrityAuditReport
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.graph.PxeIntegrityIssue
import com.example.core.graph.PxeIntegrityIssueType
import com.example.core.graph.PxeProjectHealth
import com.example.core.graph.PxeRecipeCodec
import com.example.core.graph.PxeRecipeDocument
import androidx.room.withTransaction
import com.example.data.local.FavoritePhotoDao
import com.example.data.local.FavoritePhotoEntity
import com.example.data.local.PixelEdgeDatabase
import com.example.data.local.ProjectDraftDao
import com.example.data.local.ProjectDraftEntity
import com.example.data.local.ProjectSnapshotDao
import com.example.data.local.ProjectSnapshotEntity
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Off-main-thread repository managing Room drafts, named snapshots, photo favorites,
 * and SAF `.pxe` recipe I/O. Uses serialized mutexes, monotonic write tokens, and payload
 * deduplication to prevent stale or duplicate Room writes.
 */
class ProjectDraftRepository(
    private val appContext: Context,
    private val draftDao: ProjectDraftDao,
    private val snapshotDao: ProjectSnapshotDao,
    private val favoriteDao: FavoritePhotoDao,
    private val dispatchers: DispatcherProvider,
    private val database: PixelEdgeDatabase? = null
) {
    private val draftWriteMutex = Mutex()
    private val snapshotWriteMutex = Mutex()
    private val favoriteWriteMutex = Mutex()
    private val writeGuard = DraftAndSnapshotWriteGuard()
    private val backgroundFlushScope = CoroutineScope(SupervisorJob() + dispatchers.io)

    private suspend fun <T> inTransaction(block: suspend () -> T): T =
        if (database != null) database.withTransaction(block) else block()

    fun observeAllDrafts(): Flow<List<ProjectDraft>> =
        draftDao.observeAllDrafts().map { list -> list.map { it.toDomain() } }

    fun observeDraftByUri(photoUri: String): Flow<ProjectDraft?> =
        draftDao.observeDraftByUri(photoUri).map { it?.toDomain() }

    fun observeDraftCount(): Flow<Int> = draftDao.observeDraftCount()

    fun observeFavoriteUris(): Flow<Set<String>> =
        favoriteDao.observeFavoriteUris().map { it.toSet() }

    fun observeIsFavorite(photoUri: String): Flow<Boolean> =
        favoriteDao.observeIsFavorite(photoUri)

    fun observeSnapshotCountsByUri(): Flow<Map<String, Int>> =
        snapshotDao.observeSnapshotCountsByUri().map { rows ->
            rows.associate { it.photoUri to it.snapshotCount }
        }

    fun observeSnapshotsForPhoto(photoUri: String): Flow<List<EditSnapshot>> =
        snapshotDao.observeSnapshotsForPhoto(photoUri).map { entities ->
            val decoded = entities.mapNotNull { it.toDomainOrNull(photoUri) }
            PxeIntegrityEngine.deduplicateSnapshotIds(decoded).first
        }

    suspend fun toggleFavorite(photoUri: String): Boolean = withContext(dispatchers.io) {
        favoriteWriteMutex.withLock {
            val currentlyFav = favoriteDao.isFavorite(photoUri)
            if (currentlyFav) {
                favoriteDao.deleteFavorite(photoUri)
                false
            } else {
                favoriteDao.upsertFavorite(
                    FavoritePhotoEntity(
                        photoUri = photoUri,
                        starredAtMillis = System.currentTimeMillis()
                    )
                )
                true
            }
        }
    }

    suspend fun setFavorite(photoUri: String, favorite: Boolean) = withContext(dispatchers.io) {
        favoriteWriteMutex.withLock {
            if (favorite) {
                favoriteDao.upsertFavorite(
                    FavoritePhotoEntity(
                        photoUri = photoUri,
                        starredAtMillis = System.currentTimeMillis()
                    )
                )
            } else {
                favoriteDao.deleteFavorite(photoUri)
            }
        }
    }

    suspend fun getAllDraftsSnapshot(): List<ProjectDraft> = withContext(dispatchers.io) {
        draftDao.getAllDrafts().map { it.toDomain() }
    }

    suspend fun getDraftByUri(photoUri: String): ProjectDraft? = withContext(dispatchers.io) {
        draftDao.getDraftByUri(photoUri)?.toDomain()
    }

    fun mintDraftToken(photoUri: String, minToken: Long = 0L): Long =
        writeGuard.mintDraftToken(photoUri, minToken)

    suspend fun saveDraft(draft: ProjectDraft): Long = withContext(dispatchers.io) {
        draftWriteMutex.withLock {
            val rowId = draftDao.upsertDraft(draft.toEntity())
            writeGuard.markDraftPersisted(draft.photoUri, draft.graphJson)
            rowId
        }
    }

    suspend fun saveDraftIfLatest(
        draft: ProjectDraft,
        generation: Long,
        isCurrentGeneration: (Long) -> Boolean = { true }
    ): Boolean = withContext(dispatchers.io) {
        draftWriteMutex.withLock {
            if (!writeGuard.canWriteDraft(draft.photoUri, draft.graphJson, generation, isCurrentGeneration)) {
                return@withLock false
            }
            withContext(NonCancellable) {
                draftDao.upsertDraft(draft.toEntity())
                writeGuard.markDraftPersisted(draft.photoUri, draft.graphJson, generation)
            }
            true
        }
    }

    /**
     * Flushes a draft asynchronously on an application-independent IO scope (for lifecycle exit /
     * back-navigation flush), still guarded by monotonic token & payload deduplication.
     */
    fun flushDraftAsync(
        draft: ProjectDraft,
        generation: Long,
        isCurrentGeneration: (Long) -> Boolean = { true }
    ) {
        backgroundFlushScope.launch {
            saveDraftIfLatest(draft, generation, isCurrentGeneration)
        }
    }

    suspend fun deleteDraftByUri(photoUri: String) = withContext(dispatchers.io) {
        draftWriteMutex.withLock {
            writeGuard.clearDraft(photoUri)
            draftDao.deleteDraftByUri(photoUri)
        }
    }

    suspend fun deleteProjectAndSnapshots(photoUri: String) = withContext(dispatchers.io) {
        draftWriteMutex.withLock {
            snapshotWriteMutex.withLock {
                val deletedSnapIds = inTransaction {
                    val existingSnaps = snapshotDao.getSnapshotsForPhoto(photoUri)
                    snapshotDao.deleteSnapshotsForPhoto(photoUri)
                    draftDao.deleteDraftByUri(photoUri)
                    existingSnaps.map { it.snapshotId }
                }
                writeGuard.clearDraft(photoUri)
                deletedSnapIds.forEach { writeGuard.clearSnapshot(it) }
            }
        }
    }

    suspend fun getSnapshotsForPhoto(photoUri: String): List<EditSnapshot> = withContext(dispatchers.io) {
        val decoded = snapshotDao.getSnapshotsForPhoto(photoUri).mapNotNull { it.toDomainOrNull(photoUri) }
        PxeIntegrityEngine.deduplicateSnapshotIds(decoded).first
    }

    /**
     * Verifies offline integrity across all Room `.pxe` drafts, named snapshots, and source URIs.
     * Repairs partial/corrupt drafts when recoverable, synthesizes missing parent drafts for
     * orphaned snapshot groups, and ensures unique snapshot IDs without wiping user work.
     */
    suspend fun auditAndRepairIntegrity(
        knownLibraryUris: Set<String>,
        uriReadableCheck: (String) -> Boolean
    ): Pair<PxeIntegrityAuditReport, Map<String, PxeProjectHealth>> = withContext(dispatchers.io) {
        draftWriteMutex.withLock {
            snapshotWriteMutex.withLock {
                val now = System.currentTimeMillis()
                val allDrafts = draftDao.getAllDrafts().toMutableList()
                val allSnapshots = snapshotDao.getAllSnapshots()
                val issues = mutableListOf<PxeIntegrityIssue>()
                val healthByUri = LinkedHashMap<String, PxeProjectHealth>()

                var repairedCount = 0
                var corruptDraftCount = 0
                var missingSourceCount = 0
                var dupSnapshotIdCount = 0
                var orphanGroupCount = 0

                // 1. Check and repair snapshots per photo URI (and recover orphaned snapshot groups)
                val snapshotsByUri = allSnapshots.groupBy { it.photoUri }
                val draftUriSet = allDrafts.map { it.photoUri }.toHashSet()

                for ((uri, entities) in snapshotsByUri) {
                    val decoded = mutableListOf<EditSnapshot>()
                    var droppedCorruptSnap = 0
                    for (entity in entities) {
                        val snap = entity.toDomainOrNull(uri)
                        if (snap != null) {
                            decoded.add(snap)
                        } else {
                            droppedCorruptSnap++
                        }
                    }
                    if (droppedCorruptSnap > 0) {
                        issues.add(
                            PxeIntegrityIssue(
                                photoUri = uri,
                                type = PxeIntegrityIssueType.CORRUPT_SNAPSHOT_ENTRY,
                                detail = "$droppedCorruptSnap snapshot entry unreadable",
                                autoRepaired = false
                            )
                        )
                    }
                    val (deduped, dupFixed) = PxeIntegrityEngine.deduplicateSnapshotIds(decoded)
                    if (dupFixed > 0) {
                        dupSnapshotIdCount += dupFixed
                        withContext(NonCancellable) {
                            val persistedSnapshots = inTransaction {
                                snapshotDao.deleteSnapshotsForPhoto(uri)
                                deduped.map { snap ->
                                    val json = PxeRecipeCodec.encode(snap.graph, emptyList(), pretty = false)
                                    snapshotDao.upsertSnapshot(
                                        ProjectSnapshotEntity(
                                            snapshotId = snap.id,
                                            photoUri = uri,
                                            name = snap.name,
                                            recipeJson = json,
                                            createdAtMillis = snap.createdAtMillis
                                        )
                                    )
                                    Triple(snap.id, snap.name, json)
                                }
                            }
                            entities.forEach { writeGuard.clearSnapshot(it.snapshotId) }
                            persistedSnapshots.forEach { (id, name, json) ->
                                writeGuard.markSnapshotPersisted(id, name, json)
                            }
                        }
                        repairedCount += dupFixed
                        issues.add(
                            PxeIntegrityIssue(
                                photoUri = uri,
                                type = PxeIntegrityIssueType.DUPLICATE_SNAPSHOT_ID,
                                detail = "Repaired $dupFixed colliding snapshot ID(s)",
                                autoRepaired = true
                            )
                        )
                    }

                    if (uri !in draftUriSet && deduped.isNotEmpty()) {
                        orphanGroupCount++
                        val synthesized = PxeIntegrityEngine.synthesizeDraftFromOrphanSnapshots(
                            photoUri = uri,
                            snapshots = deduped
                        )
                        if (synthesized != null) {
                            withContext(NonCancellable) {
                                draftDao.upsertDraft(synthesized.toEntity())
                                writeGuard.markDraftPersisted(synthesized.photoUri, synthesized.graphJson)
                            }
                            allDrafts.add(synthesized.toEntity())
                            draftUriSet.add(uri)
                            healthByUri[uri] = PxeProjectHealth.REPAIRED_DRAFT
                            repairedCount++
                            issues.add(
                                PxeIntegrityIssue(
                                    photoUri = uri,
                                    type = PxeIntegrityIssueType.ORPHAN_SNAPSHOT_GROUP,
                                    detail = "Restored parent .pxe draft from ${deduped.size} orphan snapshot(s)",
                                    autoRepaired = true
                                )
                            )
                        }
                    }
                }

                // 2. Validate every draft's .pxe recipe JSON and source URI reachability
                var healthyCount = 0
                for (draftEntity in allDrafts) {
                    val uri = draftEntity.photoUri
                    val safeDecode = PxeIntegrityEngine.decodeWithIntegrityRecovery(
                        rawJson = draftEntity.graphJson,
                        fallbackSourceUri = uri
                    )
                    var draftHealth = healthByUri[uri] ?: PxeProjectHealth.HEALTHY

                    if (safeDecode.document == null) {
                        // Try rescuing from snapshots if the draft JSON is unrecoverable
                        val snapFallback = snapshotsByUri[uri]
                            ?.mapNotNull { it.toDomainOrNull(uri) }
                            ?.let { PxeIntegrityEngine.synthesizeDraftFromOrphanSnapshots(uri, it, draftEntity.displayName) }
                        if (snapFallback != null) {
                            withContext(NonCancellable) {
                                draftDao.upsertDraft(
                                    draftEntity.copy(
                                        graphJson = snapFallback.graphJson,
                                        updatedAtMillis = maxOf(draftEntity.updatedAtMillis, snapFallback.updatedAtMillis)
                                    )
                                )
                                writeGuard.markDraftPersisted(uri, snapFallback.graphJson)
                            }
                            draftHealth = PxeProjectHealth.REPAIRED_DRAFT
                            repairedCount++
                            issues.add(
                                PxeIntegrityIssue(
                                    photoUri = uri,
                                    type = PxeIntegrityIssueType.CORRUPT_DRAFT_JSON,
                                    detail = "Rebuilt corrupted draft from saved snapshot",
                                    autoRepaired = true
                                )
                            )
                        } else {
                            corruptDraftCount++
                            draftHealth = PxeProjectHealth.CORRUPT_DRAFT
                            issues.add(
                                PxeIntegrityIssue(
                                    photoUri = uri,
                                    type = PxeIntegrityIssueType.CORRUPT_DRAFT_JSON,
                                    detail = safeDecode.errorMessage ?: "Corrupt .pxe draft",
                                    autoRepaired = false
                                )
                            )
                        }
                    } else if (safeDecode.recoveredPartialDraft) {
                        val repairedJson = safeDecode.document.graph.copy(sourceUri = uri).toCompactJson()
                        withContext(NonCancellable) {
                            draftDao.upsertDraft(draftEntity.copy(graphJson = repairedJson))
                            writeGuard.markDraftPersisted(uri, repairedJson)
                        }
                        draftHealth = PxeProjectHealth.REPAIRED_DRAFT
                        repairedCount++
                        issues.add(
                            PxeIntegrityIssue(
                                photoUri = uri,
                                type = PxeIntegrityIssueType.CORRUPT_DRAFT_JSON,
                                detail = "Salvaged valid edit layers from partial draft",
                                autoRepaired = true
                            )
                        )
                    }

                    val sourceAvailable = uri in knownLibraryUris || uriReadableCheck(uri)
                    if (!sourceAvailable) {
                        missingSourceCount++
                        if (draftHealth != PxeProjectHealth.CORRUPT_DRAFT) {
                            draftHealth = PxeProjectHealth.MISSING_SOURCE
                        }
                        issues.add(
                            PxeIntegrityIssue(
                                photoUri = uri,
                                type = PxeIntegrityIssueType.MISSING_SOURCE_URI,
                                detail = "${draftEntity.displayName} is missing or moved",
                                autoRepaired = false
                            )
                        )
                    } else if (draftHealth == PxeProjectHealth.HEALTHY) {
                        healthyCount++
                    }
                    healthByUri[uri] = draftHealth
                }

                val report = PxeIntegrityAuditReport(
                    totalProjects = allDrafts.size,
                    healthyCount = healthyCount,
                    missingSourceCount = missingSourceCount,
                    corruptDraftCount = corruptDraftCount,
                    duplicateSnapshotIdCount = dupSnapshotIdCount,
                    orphanSnapshotGroupCount = orphanGroupCount,
                    repairedCount = repairedCount,
                    issues = issues,
                    lastAuditedAtMillis = now
                )
                report to healthByUri
            }
        }
    }

    /**
     * Migrates a `.pxe` project draft, all named snapshots, and favorite flag atomically
     * from an unreachable/moved source URI to [targetPhoto].
     */
    suspend fun relinkProject(
        oldUri: String,
        targetPhoto: PhotoAsset
    ): AppResult<Int> = withContext(dispatchers.io) {
        val newUri = targetPhoto.uriString
        if (oldUri.isBlank() || newUri.isBlank()) {
            return@withContext AppResult.Error("Invalid URI for project relink.")
        }
        draftWriteMutex.withLock {
            snapshotWriteMutex.withLock {
                favoriteWriteMutex.withLock {
                    withContext(NonCancellable) {
                        var persistedDraftJson: String? = null
                        val persistedSnaps = mutableListOf<Triple<String, String, String>>()
                        val result = inTransaction {
                            val existingDraft = draftDao.getDraftByUri(oldUri)
                            val existingSnaps = snapshotDao.getSnapshotsForPhoto(oldUri)
                            if (oldUri != newUri) {
                                if (existingDraft != null && draftDao.getDraftByUri(newUri) != null) {
                                    return@inTransaction AppResult.Error(
                                        "A project draft already exists for the selected photo.",
                                        reason = ErrorReason.IO_FAILURE
                                    )
                                }
                                if (existingSnaps.isNotEmpty() && snapshotDao.getSnapshotsForPhoto(newUri).isNotEmpty()) {
                                    return@inTransaction AppResult.Error(
                                        "Saved snapshots already exist for the selected photo.",
                                        reason = ErrorReason.IO_FAILURE
                                    )
                                }
                            }

                            val now = System.currentTimeMillis()
                            var migratedCount = 0

                            if (existingDraft != null) {
                                val rewrittenJson = PxeIntegrityEngine.rewriteGraphSourceUri(
                                    graphJson = existingDraft.graphJson,
                                    newSourceUri = newUri
                                ) ?: EditGraph.defaultStudioGraph(newUri).toCompactJson()

                                draftDao.upsertDraft(
                                    ProjectDraftEntity(
                                        photoUri = newUri,
                                        displayName = targetPhoto.displayName,
                                        formatName = targetPhoto.format.name,
                                        width = targetPhoto.width.takeIf { it > 0 } ?: existingDraft.width,
                                        height = targetPhoto.height.takeIf { it > 0 } ?: existingDraft.height,
                                        graphJson = rewrittenJson,
                                        updatedAtMillis = now
                                    )
                                )
                                if (oldUri != newUri) {
                                    draftDao.deleteDraftByUri(oldUri)
                                }
                                persistedDraftJson = rewrittenJson
                                migratedCount++
                            }

                            if (existingSnaps.isNotEmpty() && oldUri != newUri) {
                                snapshotDao.rebindPhotoUri(oldUri, newUri)
                                existingSnaps.forEach { snapEntity ->
                                    val rewrittenSnap = PxeIntegrityEngine.rewriteGraphSourceUri(
                                        graphJson = snapEntity.recipeJson,
                                        newSourceUri = newUri
                                    )
                                    if (rewrittenSnap != null) {
                                        snapshotDao.upsertSnapshot(
                                            snapEntity.copy(
                                                photoUri = newUri,
                                                recipeJson = rewrittenSnap
                                            )
                                        )
                                        persistedSnaps.add(
                                            Triple(snapEntity.snapshotId, snapEntity.name, rewrittenSnap)
                                        )
                                    }
                                }
                                migratedCount += existingSnaps.size
                            }

                            if (oldUri != newUri && favoriteDao.isFavorite(oldUri)) {
                                if (!favoriteDao.isFavorite(newUri)) {
                                    favoriteDao.upsertFavorite(
                                        FavoritePhotoEntity(
                                            photoUri = newUri,
                                            starredAtMillis = now
                                        )
                                    )
                                }
                                favoriteDao.deleteFavorite(oldUri)
                            }

                            AppResult.Success(migratedCount)
                        }

                        if (result is AppResult.Success) {
                            persistedDraftJson?.let { json ->
                                writeGuard.clearDraft(oldUri)
                                writeGuard.markDraftPersisted(newUri, json)
                            }
                            persistedSnaps.forEach { (id, name, json) ->
                                writeGuard.markSnapshotPersisted(id, name, json)
                            }
                        }
                        result
                    }
                }
            }
        }
    }

    suspend fun saveSnapshot(photoUri: String, snapshot: EditSnapshot): Boolean = withContext(dispatchers.io) {
        snapshotWriteMutex.withLock {
            val recipeJson = PxeRecipeCodec.encode(
                graph = snapshot.graph,
                snapshots = emptyList(),
                pretty = false
            )
            if (!writeGuard.canWriteSnapshot(snapshot.id, snapshot.name, recipeJson)) {
                return@withLock false
            }
            withContext(NonCancellable) {
                snapshotDao.upsertSnapshot(
                    ProjectSnapshotEntity(
                        snapshotId = snapshot.id,
                        photoUri = photoUri,
                        name = snapshot.name,
                        recipeJson = recipeJson,
                        createdAtMillis = snapshot.createdAtMillis
                    )
                )
                writeGuard.markSnapshotPersisted(snapshot.id, snapshot.name, recipeJson)
            }
            true
        }
    }

    suspend fun renameSnapshot(snapshotId: String, newName: String): Boolean = withContext(dispatchers.io) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@withContext false
        snapshotWriteMutex.withLock {
            val existing = snapshotDao.getSnapshotById(snapshotId) ?: return@withLock false
            if (existing.name == trimmed) return@withLock false
            snapshotDao.renameSnapshot(snapshotId, trimmed)
            writeGuard.markSnapshotRenamed(snapshotId, trimmed, existing.recipeJson)
            true
        }
    }

    suspend fun deleteSnapshot(snapshotId: String) = withContext(dispatchers.io) {
        snapshotWriteMutex.withLock {
            writeGuard.clearSnapshot(snapshotId)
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
                    BoundedStreamReader.readAllBounded(input, maxBytes).toString(Charsets.UTF_8)
                } ?: return@withContext AppResult.Error(
                    message = "Unable to open selected .pxe recipe file.",
                    reason = ErrorReason.FILE_NOT_FOUND
                )
                PxeRecipeCodec.decode(rawText)
            } catch (e: StreamSizeLimitExceededException) {
                AppResult.Error(
                    message = "Selected .pxe recipe file exceeds the 2 MB size limit.",
                    cause = e,
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            } catch (t: Throwable) {
                AppResult.Error(
                    message = "Failed to import .pxe recipe: ${t.localizedMessage ?: "unknown"}",
                    cause = t,
                    reason = ErrorReason.IO_FAILURE
                )
            }
        }

    private fun ProjectSnapshotEntity.toDomainOrNull(fallbackUri: String = photoUri): EditSnapshot? {
        val safe = PxeIntegrityEngine.decodeWithIntegrityRecovery(recipeJson, fallbackSourceUri = fallbackUri)
        val graph = safe.document?.graph ?: return null
        return EditSnapshot(
            id = snapshotId,
            name = name,
            createdAtMillis = createdAtMillis,
            graph = graph.copy(sourceUri = fallbackUri)
        )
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
