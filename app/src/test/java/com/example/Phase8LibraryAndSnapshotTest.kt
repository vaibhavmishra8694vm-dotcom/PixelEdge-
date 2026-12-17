package com.example

import com.example.core.common.AppConstants
import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.graph.SnapshotChangeType
import com.example.core.graph.SnapshotComparisonEngine
import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.data.repository.DraftAndSnapshotWriteGuard
import com.example.data.repository.GalleryQueryEngine
import com.example.domain.model.GalleryLibraryFilter
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase8LibraryAndSnapshotTest {

    private fun photo(
        id: Long,
        name: String,
        bucketId: String = "cam",
        bucketName: String = "Camera",
        format: ImageFormat = ImageFormat.JPEG,
        size: Long = 2_000_000L,
        modified: Long = 1_700_000_000L + id
    ) = PhotoAsset(
        id = id,
        uriString = "content://media/external/images/$id",
        displayName = name,
        mimeType = format.canonicalMimeType ?: "image/jpeg",
        format = format,
        sizeBytes = size,
        width = 4000,
        height = 3000,
        dateModifiedSeconds = modified,
        dateTakenMillis = modified * 1000L,
        bucketId = bucketId,
        bucketDisplayName = bucketName,
        relativePath = "DCIM/$bucketName"
    )

    @Test
    fun galleryQueryEngineFiltersFavoritesEditedPxeAndCombinesWithAlbumAndSearch() {
        val p1 = photo(1, "IMG_001.jpg")
        val p2 = photo(2, "RAW_002.dng", format = ImageFormat.DNG)
        val p3 = photo(3, "Street_003.jpg", bucketId = "street", bucketName = "Street")
        val all = listOf(p1, p2, p3)

        val favorites = setOf(p2.uriString, p3.uriString)
        val linked = setOf(p1.uriString, p2.uriString)

        val onlyFavs = GalleryQueryEngine.filterAndSort(
            photos = all,
            selectedAlbumId = AppConstants.ALBUM_ALL_ID,
            searchQuery = "",
            sortOrder = GallerySortOrder.NAME_ASC,
            libraryFilter = GalleryLibraryFilter.FAVORITES,
            favoriteUris = favorites,
            projectLinkedUris = linked
        )
        assertEquals(listOf(p2, p3), onlyFavs)

        val rawFavs = GalleryQueryEngine.filterAndSort(
            photos = all,
            selectedAlbumId = AppConstants.ALBUM_RAW_ID,
            searchQuery = "",
            sortOrder = GallerySortOrder.DATE_MODIFIED_DESC,
            libraryFilter = GalleryLibraryFilter.FAVORITES,
            favoriteUris = favorites,
            projectLinkedUris = linked
        )
        assertEquals(listOf(p2), rawFavs)

        val editedOnly = GalleryQueryEngine.filterAndSort(
            photos = all,
            selectedAlbumId = AppConstants.ALBUM_ALL_ID,
            searchQuery = "IMG",
            sortOrder = GallerySortOrder.DATE_MODIFIED_DESC,
            libraryFilter = GalleryLibraryFilter.EDITED_PXE,
            favoriteUris = favorites,
            projectLinkedUris = linked
        )
        assertEquals(listOf(p1), editedOnly)

        val counts = GalleryQueryEngine.computeLibraryCounts(
            photos = all,
            favoriteUris = favorites,
            projectLinkedUris = linked,
            totalProjectsCount = 3
        )
        assertEquals(3, counts.allCount)
        assertEquals(2, counts.favoritesCount)
        assertEquals(2, counts.editedCount)
        assertEquals(3, counts.projectsCount)
    }

    @Test
    fun galleryQueryEngineIndexesDraftsSnapshotsAndExternalSafProjects() {
        val p1 = photo(10, "Sunset_Ridge.dng", format = ImageFormat.DNG)
        val externalUri = "content://com.android.externalstorage/document/saf_42.jpg"

        val editedGraph1 = EditGraph.defaultStudioGraph(p1.uriString)
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.85f))
            .withActiveLook(ActiveLookMetadata("film_kodak_200", "Kodak Warm 200", 1.0f))

        val editedGraph2 = EditGraph.defaultStudioGraph(externalUri)
            .updateParameter(EditNodeId("node_white_balance"), EditGraph.PARAM_TEMPERATURE, NodeParamValue.FloatValue(0.30f))

        val drafts = listOf(
            ProjectDraft(
                id = 1L,
                photoUri = p1.uriString,
                displayName = p1.displayName,
                formatName = "DNG",
                width = 4000,
                height = 3000,
                graphJson = editedGraph1.toCompactJson(),
                updatedAtMillis = 1_000L
            ),
            ProjectDraft(
                id = 2L,
                photoUri = externalUri,
                displayName = "SAF_Portrait.jpg",
                formatName = "JPEG",
                width = 3000,
                height = 4000,
                graphJson = editedGraph2.toCompactJson(),
                updatedAtMillis = 2_000L
            )
        )
        val snapCounts = mapOf(p1.uriString to 3, externalUri to 1)
        val favorites = setOf(p1.uriString)

        val links = GalleryQueryEngine.buildLibraryLinksByUri(drafts, snapCounts, favorites)
        assertEquals(3, links[p1.uriString]?.snapshotCount)
        assertEquals("Kodak Warm 200", links[p1.uriString]?.activeLookName)
        assertTrue(links[p1.uriString]?.isFavorite == true)
        assertTrue((links[p1.uriString]?.editedNodeCount ?: 0) >= 1)

        val summaries = GalleryQueryEngine.buildPxeProjectSummaries(
            drafts = drafts,
            linksByUri = links,
            deviceLibraryUris = setOf(p1.uriString),
            searchQuery = "",
            onlyFavorites = false
        )
        assertEquals(2, summaries.size)
        // Newest updatedAtMillis first
        assertEquals(externalUri, summaries[0].draft.photoUri)
        assertFalse(summaries[0].isInDeviceLibrary)
        assertEquals(p1.uriString, summaries[1].draft.photoUri)
        assertTrue(summaries[1].isInDeviceLibrary)

        val lookFiltered = GalleryQueryEngine.buildPxeProjectSummaries(
            drafts = drafts,
            linksByUri = links,
            deviceLibraryUris = setOf(p1.uriString),
            searchQuery = "Kodak",
            onlyFavorites = true
        )
        assertEquals(listOf(p1.uriString), lookFiltered.map { it.draft.photoUri })
    }

    @Test
    fun monotonicGenerationPreventsStaleAsyncGalleryFilterUpdates() {
        val gen = MonotonicGeneration()
        val staleToken = gen.advance()
        val newerToken = gen.advance()

        assertFalse(gen.isCurrent(staleToken))
        assertTrue(gen.isCurrent(newerToken))
    }

    @Test
    fun multiSnapshotCreateRenameInspectRestoreDeleteAndPxeRoundTrip() {
        val base = EditGraph.defaultStudioGraph("content://photo/p8s1")
        val manager = EditGraphHistoryManager(base)

        val warmLookGraph = base
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.6f))
            .updateParameter(EditNodeId("node_white_balance"), EditGraph.PARAM_TEMPERATURE, NodeParamValue.FloatValue(0.25f))
            .withActiveLook(ActiveLookMetadata("cine_warm", "Cinema Warm", 0.9f))
        manager.commit(warmLookGraph, "Warm Look")
        val (snap1, _) = manager.createSnapshot("Golden Base")

        val maskedBwGraph = warmLookGraph
            .setNodeMaskStack(
                EditNodeId("node_color_grade"),
                NodeMaskStack(
                    components = listOf(
                        MaskComponent.RadialGradient(id = "r1", centerX = 0.5f, centerY = 0.5f)
                    )
                )
            )
            .addNode(EditGraph.defaultNodeForKind(EditNodeKind.DEHAZE, EditNodeId("node_dehaze")))
        manager.commit(maskedBwGraph, "Masked + Dehaze")

        // Inspect snap1 vs current maskedBwGraph
        val diff = SnapshotComparisonEngine.inspect(snap1, manager.state().currentGraph)
        assertFalse(diff.matchesCurrentGraph)
        assertEquals("Cinema Warm (90%)", diff.activeLookLabel)
        assertTrue(
            diff.nodeChangesVsCurrent.any {
                it.nodeId == EditNodeId("node_color_grade") && it.changeType == SnapshotChangeType.MODIFIED
            }
        )
        assertTrue(
            diff.nodeChangesVsCurrent.any {
                it.nodeId == EditNodeId("node_dehaze") && it.changeType == SnapshotChangeType.REMOVED_IN_SNAPSHOT
            }
        )

        // Rename snapshot validation
        val (blankRename, _) = manager.renameSnapshot(snap1.id, "   ")
        assertNull(blankRename)
        val (renamed, stateAfterRename) = manager.renameSnapshot(snap1.id, "Sunset Grade v2")
        assertNotNull(renamed)
        assertEquals("Sunset Grade v2", renamed?.name)
        assertEquals("Sunset Grade v2", stateAfterRename.snapshots.first().name)

        // .pxe round-trip preserves renamed snapshots
        val encoded = PxeRecipeCodec.encode(
            graph = manager.state().currentGraph,
            snapshots = manager.state().snapshots,
            pretty = false
        )
        val decoded = PxeRecipeCodec.decode(encoded)
        assertTrue(decoded is AppResult.Success)
        val doc = (decoded as AppResult.Success).data
        assertEquals(1, doc.snapshots.size)
        assertEquals("Sunset Grade v2", doc.snapshots.first().name)

        // Restore renamed snapshot & confirm dirty-node invalidation
        val tracker = EditGraphDirtyTracker<String>()
        tracker.evaluateDiff(manager.state().currentGraph)
        val restoredState = manager.restoreSnapshot(snap1.id)
        val restoreDiff = tracker.evaluateDiff(restoredState.currentGraph)
        assertFalse(restoreDiff.isFullCacheHit)
        assertTrue(EditNodeId("node_color_grade") in restoreDiff.dirtyNodeIds)
        assertTrue(EditNodeId("node_exposure") in restoreDiff.cleanNodeIds)

        // Equivalent graph check matches restored current
        val postInspect = SnapshotComparisonEngine.inspect(
            restoredState.snapshots.first(),
            restoredState.currentGraph
        )
        assertTrue(postInspect.matchesCurrentGraph)

        // Delete snapshot
        val afterDelete = manager.deleteSnapshot(snap1.id)
        assertTrue(afterDelete.snapshots.isEmpty())
    }

    @Test
    fun draftAndSnapshotWriteGuardDeduplicatesAndRejectsStaleTokens() {
        val guard = DraftAndSnapshotWriteGuard()
        val uri = "content://photo/42"
        val jsonV1 = "{\"v\":1}"
        val jsonV2 = "{\"v\":2}"

        // Latest token writes, duplicate payload skipped, stale token rejected
        assertTrue(guard.shouldWriteDraftIfLatest(uri, jsonV1, generation = 5L) { true })
        assertFalse(guard.shouldWriteDraftIfLatest(uri, jsonV1, generation = 6L) { true })
        assertFalse(guard.shouldWriteDraftIfLatest(uri, jsonV2, generation = 4L) { true })
        assertFalse(guard.shouldWriteDraftIfLatest(uri, jsonV2, generation = 7L) { false })
        assertTrue(guard.shouldWriteDraftIfLatest(uri, jsonV2, generation = 7L) { true })

        // Snapshot dedup & rename tracking
        assertTrue(guard.shouldWriteSnapshot("snap_1", "Look A", jsonV1))
        assertFalse(guard.shouldWriteSnapshot("snap_1", "Look A", jsonV1))
        guard.markSnapshotRenamed("snap_1", "Look B", jsonV1)
        assertFalse(guard.shouldWriteSnapshot("snap_1", "Look B", jsonV1))
        guard.clearSnapshot("snap_1")
        assertTrue(guard.shouldWriteSnapshot("snap_1", "Look B", jsonV1))
    }
}
