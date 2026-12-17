package com.example

import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditSnapshot
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.ActiveLookMetadata
import com.example.data.repository.GalleryQueryEngine
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase8IntegrityAndPolishTest {

    @Test
    fun deduplicateSnapshotIdsResolvesCollisionsAndBlankIdsWithoutLoss() {
        val uri = "content://media/external/images/1"
        val baseGraph = EditGraph.defaultStudioGraph(uri)
        val raw = listOf(
            EditSnapshot(id = "snap_100", name = "First", createdAtMillis = 100L, graph = baseGraph),
            EditSnapshot(id = "snap_100", name = "Second", createdAtMillis = 200L, graph = baseGraph),
            EditSnapshot(id = "snap_100_2", name = "Third", createdAtMillis = 300L, graph = baseGraph),
            EditSnapshot(id = "", name = "Blank", createdAtMillis = 400L, graph = baseGraph)
        )

        val (deduped, fixedCount) = PxeIntegrityEngine.deduplicateSnapshotIds(raw)
        assertEquals(4, deduped.size)
        assertEquals(2, fixedCount)
        assertEquals(4, deduped.map { it.id }.toSet().size)
        assertTrue(deduped.all { it.id.isNotBlank() })
        assertEquals(listOf("First", "Second", "Third", "Blank"), deduped.map { it.name })
    }

    @Test
    fun decodeWithIntegrityRecoverySalvagesValidNodesAndSnapshotsOnPartialCorruption() {
        val uri = "content://media/external/images/55"
        val editedGraph = EditGraph.defaultStudioGraph(uri)
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(1.35f))
            .withActiveLook(ActiveLookMetadata("kodak_gold", "Kodak Gold", 0.85f))

        val snapGood = EditSnapshot(
            id = "snap_ok",
            name = "Warm Peak",
            createdAtMillis = 10_000L,
            graph = editedGraph
        )
        val validJson = PxeRecipeCodec.encode(editedGraph, listOf(snapGood), pretty = false)

        // Inject one corrupt snapshot entry inside the snapshots array while keeping valid JSON syntax
        val partiallyCorruptJson = validJson.replace(
            "\"snapshots\":[",
            "\"snapshots\":[{\"id\":\"broken_snap\",\"name\":\"Broken\"},"
        )

        val recovered = PxeIntegrityEngine.decodeWithIntegrityRecovery(
            rawJson = partiallyCorruptJson,
            fallbackSourceUri = uri
        )
        assertNotNull(recovered.document)
        assertTrue(recovered.recoveredPartialDraft)
        assertEquals(1, recovered.skippedCorruptSnapshots)
        val doc = recovered.document!!
        assertEquals(1, doc.snapshots.size)
        assertEquals("snap_ok", doc.snapshots.first().id)
        val ev = doc.graph.findNode(EditNodeId("node_exposure"))?.floatParam(EditGraph.PARAM_EXPOSURE_EV, 0f) ?: 0f
        assertEquals(1.35f, ev, 0.001f)
        assertEquals("Kodak Gold", doc.graph.activeLook?.lookName)

        // Complete JSON syntax corruption returns null gracefully without throwing
        val broken = PxeIntegrityEngine.decodeWithIntegrityRecovery("{not:valid:::", uri)
        assertNull(broken.document)
        assertNotNull(broken.errorMessage)
    }

    @Test
    fun synthesizeDraftFromOrphanSnapshotsReconstructsParentDraftWithoutLoss() {
        val uri = "content://com.android.providers.media.documents/document/image%3A88/Landscape_Pro.dng"
        val olderGraph = EditGraph.defaultStudioGraph(uri)
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.3f))
            .copy(updatedAtMillis = 1_000L)
        val newerGraph = olderGraph
            .updateParameter(EditNodeId("node_color_grade"), EditGraph.PARAM_SATURATION, NodeParamValue.FloatValue(18f))
            .copy(updatedAtMillis = 4_500L)

        val snapshots = listOf(
            EditSnapshot("snap_old", "Base", 1_000L, olderGraph),
            EditSnapshot("snap_new", "Vivid", 5_000L, newerGraph)
        )

        val restoredDraft = PxeIntegrityEngine.synthesizeDraftFromOrphanSnapshots(
            photoUri = uri,
            snapshots = snapshots
        )
        assertNotNull(restoredDraft)
        assertEquals("Landscape_Pro.dng", restoredDraft!!.displayName)
        assertEquals(ImageFormat.DNG.name, restoredDraft.formatName)
        assertEquals(5_000L, restoredDraft.updatedAtMillis)

        val decoded = PxeIntegrityEngine.decodeWithIntegrityRecovery(restoredDraft.graphJson, uri).document
        assertNotNull(decoded)
        val sat = decoded!!.graph.findNode(EditNodeId("node_color_grade"))
            ?.floatParam(EditGraph.PARAM_SATURATION, 0f) ?: 0f
        assertEquals(18f, sat, 0.001f)
    }

    @Test
    fun rewriteGraphSourceUriAndDetectMovedPhotoCandidateMatchAccurately() {
        val oldUri = "content://media/external/images/999"
        val newUri = "content://media/external/images/2048"
        val edited = EditGraph.defaultStudioGraph(oldUri)
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(-0.6f))
        val rewritten = PxeIntegrityEngine.rewriteGraphSourceUri(edited.toCompactJson(), newUri)
        assertNotNull(rewritten)
        val decoded = PxeIntegrityEngine.decodeWithIntegrityRecovery(rewritten!!, "").document!!
        assertEquals(newUri, decoded.graph.sourceUri)
        val ev = decoded.graph.findNode(EditNodeId("node_exposure"))?.floatParam(EditGraph.PARAM_EXPOSURE_EV, 0f) ?: 0f
        assertEquals(-0.6f, ev, 0.001f)

        val missingDraft = ProjectDraft(
            photoUri = oldUri,
            displayName = "Bridge_Night.dng",
            formatName = ImageFormat.DNG.name,
            width = 6000,
            height = 4000,
            graphJson = edited.toCompactJson(),
            updatedAtMillis = 99_000L
        )

        val wrongDimsSameName = photo(1L, newUri + "_bad", "Bridge_Night.dng", ImageFormat.DNG, 1920, 1080)
        val exactMatch = photo(2L, newUri, "Bridge_Night.dng", ImageFormat.DNG, 6000, 4000)
        val suggested = PxeIntegrityEngine.detectMovedPhotoCandidate(
            missingDraft = missingDraft,
            libraryPhotos = listOf(wrongDimsSameName, exactMatch)
        )
        assertEquals(exactMatch.uriString, suggested?.uriString)

        // Ambiguous candidates without dimension lock should not guess randomly
        val unknownDimsDraft = missingDraft.copy(width = 0, height = 0)
        val dup1 = photo(10L, "content://a/1", "Bridge_Night.dng", ImageFormat.DNG, 4000, 3000)
        val dup2 = photo(11L, "content://b/2", "Bridge_Night.dng", ImageFormat.DNG, 4000, 3000)
        assertNull(
            PxeIntegrityEngine.detectMovedPhotoCandidate(
                missingDraft = unknownDimsDraft,
                libraryPhotos = listOf(dup1, dup2)
            )
        )
    }

    @Test
    fun editGraphHistoryManagerAndGalleryQueryEngineEnforceUniqueSnapshotIdsAndRecoveryLinks() {
        val uri = "content://media/external/images/77"
        val base = EditGraph.defaultStudioGraph(uri)
        val manager = EditGraphHistoryManager(
            initialGraph = base,
            initialSnapshots = listOf(
                EditSnapshot("dup_id", "A", 10L, base),
                EditSnapshot("dup_id", "B", 20L, base)
            )
        )
        val initialIds = manager.state().snapshots.map { it.id }
        assertEquals(2, initialIds.toSet().size)

        // Rapid snapshot creation within same millisecond must always yield unique IDs
        repeat(5) { idx ->
            manager.createSnapshot("Quick $idx")
        }
        val allIds = manager.state().snapshots.map { it.id }
        assertEquals(7, allIds.size)
        assertEquals(7, allIds.toSet().size)

        // GalleryQueryEngine should retain orphan snapshot counts and recover active edits from partial JSON
        val validWithLook = base
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.8f))
            .withActiveLook(ActiveLookMetadata("cine_1", "Cine Teals", 1f))
        val encoded = validWithLook.toCompactJson()
        val links = GalleryQueryEngine.buildLibraryLinksByUri(
            drafts = listOf(
                ProjectDraft(
                    photoUri = uri,
                    displayName = "Shot.jpg",
                    formatName = "JPEG",
                    width = 4000,
                    height = 3000,
                    graphJson = encoded,
                    updatedAtMillis = 5000L
                )
            ),
            snapshotCountsByUri = mapOf(
                uri to 2,
                "content://orphan/900" to 3
            ),
            favoriteUris = setOf("content://orphan/900")
        )
        assertEquals(2, links[uri]?.snapshotCount)
        assertEquals("Cine Teals", links[uri]?.activeLookName)
        assertTrue(links["content://orphan/900"]?.hasProjectLink == true)
        assertEquals(3, links["content://orphan/900"]?.snapshotCount)
    }

    private fun photo(
        id: Long,
        uri: String,
        name: String,
        format: ImageFormat,
        width: Int,
        height: Int
    ): PhotoAsset = PhotoAsset(
        id = id,
        uriString = uri,
        displayName = name,
        mimeType = format.canonicalMimeType.orEmpty(),
        format = format,
        sizeBytes = 2_048_000L,
        width = width,
        height = height,
        dateModifiedSeconds = 1_700_000_000L + id,
        dateTakenMillis = (1_700_000_000L + id) * 1000L,
        bucketId = "cam",
        bucketDisplayName = "Camera",
        relativePath = "DCIM/Camera"
    )
}
