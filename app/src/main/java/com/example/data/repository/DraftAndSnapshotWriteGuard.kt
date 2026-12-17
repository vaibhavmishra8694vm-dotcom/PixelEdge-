package com.example.data.repository

/**
 * Pure-Kotlin monotonic write-token and payload deduplication guard used by [ProjectDraftRepository]
 * to prevent stale or duplicate Room writes under rapid slider/mask/snapshot mutations.
 */
class DraftAndSnapshotWriteGuard {
    private val latestDraftGenByUri = HashMap<String, Long>()
    private val lastPersistedGraphJsonByUri = HashMap<String, String>()
    private val lastPersistedSnapshotPayloadById = HashMap<String, String>()

    fun markDraftPersisted(photoUri: String, graphJson: String) {
        lastPersistedGraphJsonByUri[photoUri] = graphJson
    }

    fun shouldWriteDraftIfLatest(
        photoUri: String,
        graphJson: String,
        generation: Long,
        isCurrentGeneration: (Long) -> Boolean
    ): Boolean {
        if (!isCurrentGeneration(generation)) return false
        val highestSeen = latestDraftGenByUri[photoUri] ?: 0L
        if (generation < highestSeen) return false
        latestDraftGenByUri[photoUri] = generation
        if (lastPersistedGraphJsonByUri[photoUri] == graphJson) return false
        lastPersistedGraphJsonByUri[photoUri] = graphJson
        return true
    }

    fun clearDraft(photoUri: String) {
        latestDraftGenByUri.remove(photoUri)
        lastPersistedGraphJsonByUri.remove(photoUri)
    }

    fun shouldWriteSnapshot(snapshotId: String, name: String, recipeJson: String): Boolean {
        val dedupKey = "$name\u0000$recipeJson"
        if (lastPersistedSnapshotPayloadById[snapshotId] == dedupKey) return false
        lastPersistedSnapshotPayloadById[snapshotId] = dedupKey
        return true
    }

    fun markSnapshotRenamed(snapshotId: String, newName: String, recipeJson: String) {
        lastPersistedSnapshotPayloadById[snapshotId] = "$newName\u0000$recipeJson"
    }

    fun clearSnapshot(snapshotId: String) {
        lastPersistedSnapshotPayloadById.remove(snapshotId)
    }
}
