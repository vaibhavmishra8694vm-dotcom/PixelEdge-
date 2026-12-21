package com.example

import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import com.example.domain.model.PxeProjectSummary
import com.example.ui.home.HomeDataSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeDataSelectorTest {

    private fun draftSummary(id: Long, updatedAtMillis: Long) = PxeProjectSummary(
        draft = ProjectDraft(
            id = id,
            photoUri = "content://media/external/images/media/$id",
            displayName = "EDIT_$id.jpg",
            formatName = "JPEG",
            width = 4000,
            height = 3000,
            graphJson = "{}",
            updatedAtMillis = updatedAtMillis
        ),
        snapshotCount = 0,
        isFavorite = false,
        activeNodeCount = 1,
        editedNodeCount = 1,
        activeLookName = null,
        isInDeviceLibrary = true
    )

    private fun photo(id: Long, added: Long, modified: Long = added) = PhotoAsset(
        id = id,
        uriString = "content://media/external/images/media/$id",
        displayName = "IMG_$id.jpg",
        mimeType = "image/jpeg",
        format = ImageFormat.JPEG,
        sizeBytes = 1000L,
        width = 1000,
        height = 1000,
        dateModifiedSeconds = modified,
        dateTakenMillis = modified * 1000L,
        bucketId = "cam",
        bucketDisplayName = "Camera",
        relativePath = "DCIM/Camera/",
        dateAddedSeconds = added
    )

    @Test
    fun selectRecentDraftsReturnsLatestTwelveNewestFirst() {
        val drafts = (1L..20L).map { draftSummary(it, updatedAtMillis = it * 1_000L) }
        val result = HomeDataSelector.selectRecentDrafts(drafts)

        assertEquals(12, result.size)
        assertEquals(20L, result.first().draft.id)
        assertEquals(9L, result.last().draft.id)
    }

    @Test
    fun selectRecentPhotosOrdersByDateAddedDescendingAndCapsAtTwelve() {
        val photos = (1L..16L).map { id ->
            // Invert modified vs added to prove dateAddedSeconds wins
            photo(id = id, added = id * 10L, modified = (100L - id) * 10L)
        }
        val result = HomeDataSelector.selectRecentPhotos(photos)

        assertEquals(12, result.size)
        assertEquals(16L, result.first().id)
        assertEquals(5L, result.last().id)
    }

    @Test
    fun emptyInputsReturnEmptyLists() {
        assertTrue(HomeDataSelector.selectRecentDrafts(emptyList()).isEmpty())
        assertTrue(HomeDataSelector.selectRecentPhotos(emptyList()).isEmpty())
        assertTrue(HomeDataSelector.selectRecentDrafts(listOf(draftSummary(1L, 100L)), limit = 0).isEmpty())
    }
}
