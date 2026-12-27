package com.example.data.repository

/**
 * Pure-Kotlin monotonic write-token and payload deduplication guard used by [ProjectDraftRepository]
 * to prevent stale or duplicate Room writes under rapid slider/mask/snapshot mutations.
 */
class DraftAndSnapshotWriteGuard {
    private val lock = Any()
    private val draftTokenCounters = HashMap<String, Long>()
    private val latestDraftGenByUri = HashMap<String, Long>()
    private val lastPersistedGraphJsonByUri = HashMap<String, String>()
    private val lastPersistedSnapshotPayloadById = HashMap<String, String>()

    /**
     * Mints a strictly increasing draft write token for [photoUri] that survives session
     * reopens and draft clears so reopening a photo never drops edits behind an old token.
     */
    fun mintDraftToken(photoUri: String, minToken: Long = 0L): Long = synchronized(lock) {
        val current = maxOf(
            draftTokenCounters[photoUri] ?: 0L,
            latestDraftGenByUri[photoUri] ?: 0L,
            minToken
        )
        val next = current + 1L
        draftTokenCounters[photoUri] = next
        next
    }

    /**
     * Checks whether a draft write should proceed without mutating persisted state.
     * Call [markDraftPersisted] only after the database upsert succeeds.
     */
    fun canWriteDraft(
        photoUri: String,
        graphJson: String,
        generation: Long,
        isCurrentGeneration: (Long) -> Boolean
    ): Boolean = synchronized(lock) {
        if (!isCurrentGeneration(generation)) return false
        val highestSeen = latestDraftGenByUri[photoUri] ?: 0L
        if (generation < highestSeen) return false
        lastPersistedGraphJsonByUri[photoUri] != graphJson
    }

    fun markDraftPersisted(photoUri: String, graphJson: String, generation: Long? = null) {
        synchronized(lock) {
            if (generation != null) {
                val highestSeen = latestDraftGenByUri[photoUri] ?: 0L
                if (generation > highestSeen) {
                    latestDraftGenByUri[photoUri] = generation
                }
            }
            lastPersistedGraphJsonByUri[photoUri] = graphJson
        }
    }

    fun shouldWriteDraftIfLatest(
        photoUri: String,
        graphJson: String,
        generation: Long,
        isCurrentGeneration: (Long) -> Boolean
    ): Boolean = synchronized(lock) {
        if (!canWriteDraft(photoUri, graphJson, generation, isCurrentGeneration)) {
            return false
        }
        markDraftPersisted(photoUri, graphJson, generation)
        true
    }

    fun clearDraft(photoUri: String) {
        synchronized(lock) {
            latestDraftGenByUri.remove(photoUri)
            lastPersistedGraphJsonByUri.remove(photoUri)
        }
    }

    /**
     * Checks whether a snapshot write should proceed without mutating persisted state.
     * Call [markSnapshotPersisted] only after the database upsert succeeds.
     */
    fun canWriteSnapshot(snapshotId: String, name: String, recipeJson: String): Boolean =
        synchronized(lock) {
            val dedupKey = "$name\u0000$recipeJson"
            lastPersistedSnapshotPayloadById[snapshotId] != dedupKey
        }

    fun markSnapshotPersisted(snapshotId: String, name: String, recipeJson: String) {
        synchronized(lock) {
            lastPersistedSnapshotPayloadById[snapshotId] = "$name\u0000$recipeJson"
        }
    }

    fun shouldWriteSnapshot(snapshotId: String, name: String, recipeJson: String): Boolean =
        synchronized(lock) {
            if (!canWriteSnapshot(snapshotId, name, recipeJson)) return false
            markSnapshotPersisted(snapshotId, name, recipeJson)
            true
        }

    fun markSnapshotRenamed(snapshotId: String, newName: String, recipeJson: String) {
        markSnapshotPersisted(snapshotId, newName, recipeJson)
    }

    fun clearSnapshot(snapshotId: String) {
        synchronized(lock) {
            lastPersistedSnapshotPayloadById.remove(snapshotId)
        }
    }
}
