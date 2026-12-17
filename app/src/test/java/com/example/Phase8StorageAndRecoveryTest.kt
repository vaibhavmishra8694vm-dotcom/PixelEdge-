package com.example

import com.example.core.common.AppConstants
import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.graph.DraftRecoveryEngine
import com.example.core.graph.DraftRecoverySource
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.storage.CacheSafetyPolicy
import com.example.data.repository.GalleryQueryEngine
import com.example.domain.model.GalleryLibraryFilter
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Phase8StorageAndRecoveryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun resolveInitialDraftRecoversRoomDraftWithCleanUndoBaseline() {
        val uri = "content://media/external/images/101"
        val edited = EditGraph.defaultStudioGraph(uri)
            .updateParameter(
                EditNodeId("node_exposure"),
                EditGraph.PARAM_EXPOSURE_EV,
                NodeParamValue.FloatValue(1.1f)
            )
            .withActiveLook(ActiveLookMetadata("film_kodak_200", "Kodak Warm 200", 0.9f))

        val draft = ProjectDraft(
            photoUri = uri,
            displayName = "Sunset.dng",
            formatName = "DNG",
            width = 4000,
            height = 3000,
            graphJson = edited.toCompactJson(),
            updatedAtMillis = 1_700_000_500_000L
        )

        val resolution = DraftRecoveryEngine.resolveInitialDraft(
            photoUri = uri,
            savedStateGraph = null,
            hadSavedGraphOnInit = false,
            persistedDraft = draft
        )

        assertEquals(DraftRecoverySource.SAVED_ROOM_DRAFT, resolution.source)
        assertTrue(resolution.shouldReplaceHistoryBaseline)
        assertFalse(resolution.shouldFlushToRoomImmediately)
        assertTrue(resolution.shouldNotifyRecoveryBanner)
        assertEquals(1_700_000_500_000L, resolution.recoveredTimestampMillis)
        assertEquals(1, resolution.editedNodeCount)

        // Restoring history baseline clears undo stack, while allowing Reset All to remain undoable.
        val history = EditGraphHistoryManager(EditGraph.defaultStudioGraph(uri))
        history.replaceBaselineFromRecovery(resolution.resolvedGraph, "Restored Draft")
        assertFalse(history.state().canUndo)
        assertEquals(1.1f, exposureOf(history.state().currentGraph), 0.001f)

        val afterReset = history.resetAll()
        assertTrue(afterReset.canUndo)
        assertEquals(0f, exposureOf(afterReset.currentGraph), 0.001f)

        val afterUndo = history.undo()
        assertEquals(1.1f, exposureOf(afterUndo.currentGraph), 0.001f)
    }

    private fun exposureOf(graph: EditGraph): Float =
        graph.findNode(EditNodeId("node_exposure"))?.floatParam(EditGraph.PARAM_EXPOSURE_EV, 0f) ?: 0f

    @Test
    fun resolveInitialDraftDetectsProcessDeathDiffAndSchedulesFlush() {
        val uri = "content://media/external/images/202"
        val olderPersisted = EditGraph.defaultStudioGraph(uri)
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.4f))
        val newerInFlight = olderPersisted
            .updateParameter(EditNodeId("node_color_grade"), EditGraph.PARAM_SATURATION, NodeParamValue.FloatValue(22f))

        val persistedDraft = ProjectDraft(
            photoUri = uri,
            displayName = "Portrait.jpg",
            formatName = "JPEG",
            width = 3000,
            height = 4000,
            graphJson = olderPersisted.toCompactJson(),
            updatedAtMillis = 1_700_000_100_000L
        )

        val resolution = DraftRecoveryEngine.resolveInitialDraft(
            photoUri = uri,
            savedStateGraph = newerInFlight,
            hadSavedGraphOnInit = true,
            persistedDraft = persistedDraft,
            nowMillis = 1_700_000_999_000L
        )

        assertEquals(DraftRecoverySource.CONFLICT_NEWEST_SESSION, resolution.source)
        assertFalse(resolution.shouldReplaceHistoryBaseline)
        assertTrue(resolution.shouldFlushToRoomImmediately)
        assertTrue(resolution.shouldNotifyRecoveryBanner)
        assertEquals(2, resolution.editedNodeCount)
    }

    @Test
    fun resolveInitialDraftHandlesCorruptPxeJsonWithoutCrashing() {
        val uri = "content://media/external/images/303"
        val corruptDraft = ProjectDraft(
            photoUri = uri,
            displayName = "Broken.jpg",
            formatName = "JPEG",
            width = 1200,
            height = 800,
            graphJson = "{corrupt_not_valid_pxe",
            updatedAtMillis = 1234L
        )

        val resolution = DraftRecoveryEngine.resolveInitialDraft(
            photoUri = uri,
            savedStateGraph = null,
            hadSavedGraphOnInit = false,
            persistedDraft = corruptDraft
        )

        assertEquals(DraftRecoverySource.NONE, resolution.source)
        assertFalse(resolution.shouldNotifyRecoveryBanner)
        assertEquals(0, resolution.editedNodeCount)
        assertTrue(resolution.resolvedGraph.nodes.isNotEmpty())
    }

    @Test
    fun compactGraphJsonForSavedStateStripsOversizedMaskAlphaWhilePreservingRecipe() {
        val uri = "content://media/external/images/404"
        val hugeAlpha = "A".repeat(250_000)
        val smartMask = MaskComponent.SubjectSegmentation(
            id = "subj_1",
            target = SubjectMaskTarget.SUBJECT,
            maskWidth = 256,
            maskHeight = 256,
            alphaB64 = hugeAlpha
        )
        val graph = EditGraph.defaultStudioGraph(uri)
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.75f))
            .setNodeMaskStack(EditNodeId("node_exposure"), NodeMaskStack(components = listOf(smartMask)))

        val compactedJson = DraftRecoveryEngine.compactGraphJsonForSavedState(graph, maxChars = 100_000)
        assertTrue(compactedJson.length <= 100_000)

        val decoded = (PxeRecipeCodec.decode(compactedJson) as AppResult.Success).data.graph
        assertEquals(0.75f, exposureOf(decoded), 0.001f)
        val decodedMask = decoded.findNode(EditNodeId("node_exposure"))
            ?.effectiveMaskStack()
            ?.components
            ?.firstOrNull() as MaskComponent.SubjectSegmentation
        assertEquals("", decodedMask.alphaB64)
        assertTrue(decodedMask.needsGeneration)
    }

    @Test
    fun cacheSafetyPolicyNeverDeletesProtectedDatabasesDataStoreOrPxeFiles() {
        val appRoot = tempFolder.newFolder("app_root")
        val cacheDir = File(appRoot, "cache").apply { mkdirs() }
        val thumbDir = File(cacheDir, "image_manager_disk_cache").apply { mkdirs() }
        val scratchDir = File(cacheDir, "decode_scratch").apply { mkdirs() }
        val dbDir = File(appRoot, "databases").apply { mkdirs() }
        val dsDir = File(appRoot, "datastore").apply { mkdirs() }
        val filesDir = File(appRoot, "files").apply { mkdirs() }

        // Reclaimable cache/temp files
        File(thumbDir, "thumb_1.0").writeBytes(ByteArray(2048))
        File(scratchDir, "raw_preview.tmp").writeBytes(ByteArray(4096))
        val staleOrphan = File(cacheDir, "pixeledge_exp_999.jpg").apply {
            writeBytes(ByteArray(1024))
            setLastModified(1_000_000L)
        }
        val freshOrphan = File(cacheDir, "pixeledge_tmp_active.part").apply {
            writeBytes(ByteArray(512))
            setLastModified(1_700_000_000_000L)
        }

        // Protected files placed both in canonical dirs AND deliberately inside cacheDir to verify fail-safe guards
        val dbFile = File(dbDir, "pixeledge_studio.db").apply { writeBytes(ByteArray(8192)) }
        val walFile = File(dbDir, "pixeledge_studio.db-wal").apply { writeBytes(ByteArray(1024)) }
        val dsFile = File(dsDir, "pixeledge_settings.preferences_pb").apply { writeBytes(ByteArray(512)) }
        val projectRecipeInFiles = File(filesDir, "saved_edit.pxe").apply { writeText("{}") }
        val misplacedPxeInCache = File(cacheDir, "draft_backup.pxe").apply { writeText("{}") }
        val misplacedPresetInThumb = File(thumbDir, "kodak.pxlook.json").apply { writeText("{}") }

        val reportBefore = CacheSafetyPolicy.inspectCacheDirectories(
            cacheRootDir = cacheDir,
            thumbnailCacheDir = thumbDir,
            decodeScratchDir = scratchDir,
            databaseFiles = listOf(dbFile, walFile),
            lastCleanedMillis = 0L
        )
        assertEquals(2048L, reportBefore.thumbnailCacheBytes)
        assertEquals(1, reportBefore.thumbnailFileCount) // .pxlook.json excluded as protected
        assertEquals(4096L, reportBefore.decodeScratchBytes)
        assertEquals(1536L, reportBefore.orphanedTempBytes)
        assertEquals(9216L, reportBefore.databaseBytes)

        assertTrue(CacheSafetyPolicy.isProtectedPath(dbFile))
        assertTrue(CacheSafetyPolicy.isProtectedPath(walFile))
        assertTrue(CacheSafetyPolicy.isProtectedPath(dsFile))
        assertTrue(CacheSafetyPolicy.isProtectedPath(projectRecipeInFiles))
        assertTrue(CacheSafetyPolicy.isProtectedPath(misplacedPxeInCache))
        assertTrue(CacheSafetyPolicy.isProtectedPath(misplacedPresetInThumb))

        // Clean scratch, thumbnails, and stale orphans (>30min relative to nowMillis)
        CacheSafetyPolicy.cleanChildrenSafely(scratchDir, cacheDir)
        CacheSafetyPolicy.cleanChildrenSafely(thumbDir, cacheDir)
        CacheSafetyPolicy.cleanOrphanedRootTempFiles(
            cacheRootDir = cacheDir,
            excludedSubdirs = setOf(thumbDir, scratchDir),
            minAgeMillis = CacheSafetyPolicy.DEFAULT_STALE_TEMP_AGE_MS,
            nowMillis = 1_700_000_000_000L
        )

        // All reclaimable scratch & stale temp removed; active fresh orphan preserved by age gate
        assertFalse(File(scratchDir, "raw_preview.tmp").exists())
        assertFalse(File(thumbDir, "thumb_1.0").exists())
        assertFalse(staleOrphan.exists())
        assertTrue(freshOrphan.exists())

        // Protected files MUST all survive untouched
        assertTrue(dbFile.exists())
        assertTrue(walFile.exists())
        assertTrue(dsFile.exists())
        assertTrue(projectRecipeInFiles.exists())
        assertTrue(misplacedPxeInCache.exists())
        assertTrue(misplacedPresetInThumb.exists())

        // Path traversal guard rejects directory outside allowed root
        val outsideEscape = File(dbDir, "../cache/../../app_root/databases")
        assertFalse(CacheSafetyPolicy.isInsideAllowedRoot(outsideEscape, cacheDir))
    }

    @Test
    fun largeLibraryFilterSortGenerationAndDirtyNodeInvalidationRemainFastAndExact() {
        val photos = (1L..5_000L).map { id ->
            val isRaw = id % 10L == 0L
            PhotoAsset(
                id = id,
                uriString = "content://media/external/images/$id",
                displayName = if (id == 4240L) "Alpine_Twilight_Hero.dng" else "IMG_%05d.%s".format(id, if (isRaw) "dng" else "jpg"),
                mimeType = if (isRaw) "image/x-adobe-dng" else "image/jpeg",
                format = if (isRaw) ImageFormat.DNG else ImageFormat.JPEG,
                sizeBytes = 1_000_000L + id,
                width = 4000,
                height = 3000,
                dateModifiedSeconds = 1_700_000_000L + id,
                dateTakenMillis = (1_700_000_000L + id) * 1000L,
                bucketId = if (id % 2L == 0L) "cam" else "travel",
                bucketDisplayName = if (id % 2L == 0L) "Camera" else "Travel",
                relativePath = if (id % 2L == 0L) "DCIM/Camera" else "Pictures/Travel",
                cameraModel = if (id == 4240L) "Leica M11" else "Pixel 9 Pro"
            )
        }

        val favorites = setOf("content://media/external/images/4240", "content://media/external/images/100")
        val linked = setOf("content://media/external/images/4240")

        val matched = GalleryQueryEngine.filterAndSort(
            photos = photos,
            selectedAlbumId = AppConstants.ALBUM_RAW_ID,
            searchQuery = "leica",
            sortOrder = GallerySortOrder.NAME_ASC,
            libraryFilter = GalleryLibraryFilter.FAVORITES,
            favoriteUris = favorites,
            projectLinkedUris = linked
        )
        assertEquals(listOf(4240L), matched.map { it.id })

        // MonotonicGeneration guards cancel stale background results reliably
        val gen = MonotonicGeneration()
        val t1 = gen.advance()
        val t2 = gen.advance()
        assertFalse(gen.isCurrent(t1))
        assertTrue(gen.isCurrent(t2))

        // Dirty-node downstream tracking invalidates only affected nodes
        val tracker = EditGraphDirtyTracker<String>()
        val graph = EditGraph.defaultStudioGraph("content://media/external/images/4240")
        tracker.evaluateDiff(graph)
        val edited = graph.updateParameter(
            EditNodeId("node_color_grade"),
            EditGraph.PARAM_SATURATION,
            NodeParamValue.FloatValue(15f)
        )
        val diff = tracker.evaluateDiff(edited)
        assertTrue(EditNodeId("node_exposure") in diff.cleanNodeIds)
        assertTrue(EditNodeId("node_white_balance") in diff.cleanNodeIds)
        assertTrue(EditNodeId("node_color_grade") in diff.dirtyNodeIds)
        assertTrue(EditNodeId("node_vignette") in diff.dirtyNodeIds)
    }
}
