package com.example.ui.home

import com.example.domain.model.PhotoAsset
import com.example.domain.model.PxeProjectSummary

/**
 * Pure Kotlin selector helpers for the Home tab sections.
 * Kept free of Android framework dependencies for fast unit testing.
 */
object HomeDataSelector {
    const val DEFAULT_HOME_LIMIT = 12

    fun selectRecentDrafts(
        summaries: List<PxeProjectSummary>,
        limit: Int = DEFAULT_HOME_LIMIT
    ): List<PxeProjectSummary> {
        if (limit <= 0 || summaries.isEmpty()) return emptyList()
        return summaries
            .sortedByDescending { it.draft.updatedAtMillis }
            .take(limit)
    }

    fun selectRecentPhotos(
        photos: List<PhotoAsset>,
        limit: Int = DEFAULT_HOME_LIMIT
    ): List<PhotoAsset> {
        if (limit <= 0 || photos.isEmpty()) return emptyList()
        return photos
            .sortedWith(
                compareByDescending<PhotoAsset> { it.dateAddedSeconds }
                    .thenByDescending { it.dateModifiedSeconds }
                    .thenByDescending { it.id }
            )
            .take(limit)
    }
}
