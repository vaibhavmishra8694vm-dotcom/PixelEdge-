package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.StreamSizeLimitExceededException
import com.example.core.common.UriFileHelper
import com.example.core.graph.CopyEditsOptions
import com.example.core.graph.EditClipboardEngine
import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.EditPasteMode
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.graph.PxeMaskCodec
import com.example.core.graph.StudioLookPackCodec
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.core.imaging.lens.LensProfileRepository
import com.example.core.storage.OverlayAssetStore
import com.example.data.local.FavoritePhotoEntity
import com.example.data.local.PixelEdgeDatabase
import com.example.data.local.ProjectDraftEntity
import com.example.data.local.ProjectSnapshotEntity
import com.example.data.repository.LibraryBackupCodec
import com.example.data.repository.LibraryBackupPayload
import com.example.data.repository.LibraryOrganizationRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class Step8DataLayerFixesTest {

    private lateinit var context: Context
    private lateinit var database: PixelEdgeDatabase

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, PixelEdgeDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun buildSamplePreset(id: String, name: String, baseId: String): StudioLookPreset {
        val base = EditGraph.defaultStudioGraph("content://media/external/images/media/1")
        val styled = StudioLookEngine.applyLook(base, StudioLookCatalog.findBuiltIn(baseId)!!, 1.0f)
        return StudioLookEngine.captureCustomPreset(
            graph = styled,
            id = id,
            name = name,
            subtitle = "Test preset",
            timestampMillis = 1_700_000_000_000L
        )
    }

    // ── BUG-050: OverlayAssetStore bounded stream + downsampling ─────────────

    @Test
    fun bug050_copyStreamBoundedWithSha256_acceptsValidAndRejectsOversized() {
        val tempFile = File.createTempFile("bug050_test_", ".bin")
        try {
            val payload = ByteArray(1024) { (it % 251).toByte() }
            val expectedSha = MessageDigest.getInstance("SHA-256")
                .digest(payload)
                .joinToString("") { "%02x".format(it) }

            val actualSha = OverlayAssetStore.copyStreamBoundedWithSha256(
                input = ByteArrayInputStream(payload),
                destFile = tempFile,
                maxBytes = 2048L
            )
            assertEquals(expectedSha, actualSha)
            assertEquals(payload.size.toLong(), tempFile.length())

            var threw = false
            try {
                OverlayAssetStore.copyStreamBoundedWithSha256(
                    input = ByteArrayInputStream(payload),
                    destFile = tempFile,
                    maxBytes = 512L
                )
            } catch (_: StreamSizeLimitExceededException) {
                threw = true
            }
            assertTrue("Expected StreamSizeLimitExceededException for oversized stream", threw)
            assertFalse("Temp file must be deleted when byte cap is exceeded", tempFile.exists())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun bug050_computeSampleSize_downsamplesTightlyAndHandlesZeroMaxEdge() {
        assertEquals(1, OverlayAssetStore.computeSampleSize(4000, 3000, 0))
        assertEquals(1, OverlayAssetStore.computeSampleSize(4096, 3072, 4096))
        assertEquals(2, OverlayAssetStore.computeSampleSize(8192, 6144, 4096))
        assertEquals(4, OverlayAssetStore.computeSampleSize(16384, 12288, 4096))
    }

    // ── BUG-051: data_extraction_rules.xml device transfer includes ──────────

    @Test
    fun bug051_dataExtractionRules_includesUserAssetsAndLocalePrefs() {
        val xmlFile = File("src/main/res/xml/data_extraction_rules.xml")
        val content = xmlFile.readText()
        val deviceTransfer = content.substringAfter("<device-transfer>").substringBefore("</device-transfer>")
        assertTrue(deviceTransfer.contains("""domain="file" path="overlay_assets""""))
        assertTrue(deviceTransfer.contains("""domain="file" path="watermarks""""))
        assertTrue(deviceTransfer.contains("""domain="file" path="lens_profiles""""))
        assertTrue(deviceTransfer.contains("""domain="sharedpref" path="pixeledge_locale_prefs.xml""""))

        val cloudBackup = content.substringAfter("<cloud-backup>").substringBefore("</cloud-backup>")
        assertTrue(cloudBackup.contains("""<exclude domain="file" path="." />"""))
    }

    // ── BUG-052: transactions, ignored insert counts, non-MediaStore & relink ──

    @Test
    fun bug052_cleanupMissingPhotos_doesNotPurgeNonMediaStoreUris() = runTest {
        val repo = LibraryOrganizationRepository(
            dao = database.libraryOrganizationDao(),
            dispatchers = testDispatchers,
            database = database
        )
        val keepMediaUri = "content://media/external/images/media/10"
        val staleMediaUri = "content://media/external/images/media/20"
        val safUri = "content://com.android.providers.downloads.documents/document/99"
        val fileUri = "file:///data/user/0/com.example/files/imported.dng"

        repo.setStarRating(listOf(keepMediaUri, staleMediaUri, safUri, fileUri), 4)
        database.libraryOrganizationDao().insertAllFavoritesIgnore(
            listOf(
                FavoritePhotoEntity(keepMediaUri, 1L),
                FavoritePhotoEntity(staleMediaUri, 2L),
                FavoritePhotoEntity(safUri, 3L),
                FavoritePhotoEntity(fileUri, 4L)
            )
        )
        val album = repo.createAlbum("Mixed")!!
        repo.addPhotosToAlbum(album.albumId, listOf(keepMediaUri, staleMediaUri, safUri, fileUri))

        val removed = repo.cleanupMissingPhotos(setOf(keepMediaUri))
        assertEquals(3, removed)

        val remainingMeta = repo.observeMetadataByUri().first().keys
        assertEquals(setOf(keepMediaUri, safUri, fileUri), remainingMeta)

        val remainingAlbum = repo.observeAlbumPhotoUrisMap().first()[album.albumId]
        assertEquals(setOf(keepMediaUri, safUri, fileUri), remainingAlbum)

        val remainingFavs = database.libraryOrganizationDao().getAllFavorites().map { it.photoUri }.toSet()
        assertEquals(setOf(keepMediaUri, safUri, fileUri), remainingFavs)
    }

    @Test
    fun bug052_restoreBackupJson_countsOnlyActualInsertedRows() = runTest {
        val repo = LibraryOrganizationRepository(
            dao = database.libraryOrganizationDao(),
            dispatchers = testDispatchers,
            database = database
        )
        val uriExisting = "content://media/external/images/media/1"
        val uriNew = "content://media/external/images/media/2"
        val album = repo.createAlbum("Existing")!!

        database.libraryOrganizationDao().insertAllFavoritesIgnore(
            listOf(FavoritePhotoEntity(uriExisting, 100L))
        )
        repo.addPhotosToAlbum(album.albumId, listOf(uriExisting))

        val backupJson = LibraryBackupCodec.encode(
            LibraryBackupPayload(
                favoriteUris = listOf(uriExisting, uriNew),
                albums = listOf(album),
                albumPhotoLinks = listOf(album.albumId to uriExisting, album.albumId to uriNew)
            )
        )
        val restore = repo.restoreBackupJson(backupJson).getOrThrow()
        assertEquals(1, restore.favoritesRestored)
        assertEquals(1, restore.linksRestored)
    }

    @Test
    fun bug052_relinkProject_rejectsTargetDraftAndSnapshotConflictsAndPreservesFavoriteTimestamp() = runTest {
        val draftRepo = ProjectDraftRepository(
            appContext = context,
            draftDao = database.projectDraftDao(),
            snapshotDao = database.projectSnapshotDao(),
            favoriteDao = database.favoritePhotoDao(),
            dispatchers = testDispatchers,
            database = database
        )
        val oldUri = "content://media/external/images/media/old"
        val existingTargetUri = "content://media/external/images/media/target_with_draft"
        val cleanTargetUri = "content://media/external/images/media/target_clean"
        val oldJson = EditGraph.defaultStudioGraph(oldUri).toCompactJson()
        val targetJson = EditGraph.defaultStudioGraph(existingTargetUri).toCompactJson()

        database.projectDraftDao().upsertDraft(
            ProjectDraftEntity(
                photoUri = oldUri,
                displayName = "old.jpg",
                formatName = "JPEG",
                width = 100,
                height = 100,
                graphJson = oldJson,
                updatedAtMillis = 10L
            )
        )
        database.projectDraftDao().upsertDraft(
            ProjectDraftEntity(
                photoUri = existingTargetUri,
                displayName = "target.jpg",
                formatName = "JPEG",
                width = 200,
                height = 200,
                graphJson = targetJson,
                updatedAtMillis = 20L
            )
        )

        val conflictPhoto = PhotoAsset(
            id = 1L,
            uriString = existingTargetUri,
            displayName = "target.jpg",
            mimeType = "image/jpeg",
            format = ImageFormat.JPEG,
            sizeBytes = 100L,
            width = 200,
            height = 200,
            dateModifiedSeconds = 1L,
            dateTakenMillis = 1000L,
            bucketId = "cam",
            bucketDisplayName = "Camera",
            relativePath = "DCIM/Camera/"
        )
        val conflictRes = draftRepo.relinkProject(oldUri, conflictPhoto)
        assertTrue("Expected error when target already has a draft", conflictRes is AppResult.Error)
        assertNotNull(database.projectDraftDao().getDraftByUri(oldUri))
        assertEquals(targetJson, database.projectDraftDao().getDraftByUri(existingTargetUri)?.graphJson)

        // Snapshot collision rejection
        val snapTargetUri = "content://media/external/images/media/target_with_snaps"
        database.projectSnapshotDao().upsertSnapshot(
            ProjectSnapshotEntity("snap_old", oldUri, "Old", oldJson, 10L)
        )
        database.projectSnapshotDao().upsertSnapshot(
            ProjectSnapshotEntity("snap_target", snapTargetUri, "Target", EditGraph.defaultStudioGraph(snapTargetUri).toCompactJson(), 20L)
        )
        val snapConflictRes = draftRepo.relinkProject(
            oldUri,
            conflictPhoto.copy(uriString = snapTargetUri)
        )
        assertTrue("Expected error when target already has snapshots", snapConflictRes is AppResult.Error)
        assertEquals(1, database.projectSnapshotDao().getSnapshotsForPhoto(oldUri).size)
        assertEquals(1, database.projectSnapshotDao().getSnapshotsForPhoto(snapTargetUri).size)

        // Favorite timestamp preservation on valid relink
        database.projectSnapshotDao().deleteSnapshotsForPhoto(oldUri)
        database.favoritePhotoDao().upsertFavorite(FavoritePhotoEntity(oldUri, 100L))
        database.favoritePhotoDao().upsertFavorite(FavoritePhotoEntity(cleanTargetUri, 50L))
        val okRes = draftRepo.relinkProject(oldUri, conflictPhoto.copy(uriString = cleanTargetUri))
        assertTrue(okRes is AppResult.Success)
        assertNull(database.projectDraftDao().getDraftByUri(oldUri))
        assertNotNull(database.projectDraftDao().getDraftByUri(cleanTargetUri))
        val favs = database.libraryOrganizationDao().getAllFavorites().associateBy { it.photoUri }
        assertNull(favs[oldUri])
        assertEquals(50L, favs[cleanTargetUri]?.starredAtMillis)
    }

    // ── BUG-054: UriFileHelper thread-safe DecimalFormat ─────────────────────

    @Test
    fun bug054_formatFileSize_isThreadSafeUnderConcurrentCalls() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            val expectedMb = UriFileHelper.formatFileSize(1_572_864L)
            val tasks = (0 until 200).map {
                Callable {
                    UriFileHelper.formatFileSize(1_572_864L) == expectedMb &&
                        UriFileHelper.formatFileSize(0L) == "0 B"
                }
            }
            val results = pool.invokeAll(tasks)
            assertTrue(results.all { it.get() })
        } finally {
            pool.shutdown()
            pool.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    // ── BUG-058: LensProfileRepository filename truncation keeps .xml ────────

    @Test
    fun bug058_sanitizeFileName_truncatesStemBeforeXmlExtension() {
        val repo = LensProfileRepository(context)
        val veryLong = "a".repeat(120) + ".xml"
        val sanitizedWithExt = repo.sanitizeFileName(veryLong)
        assertTrue(sanitizedWithExt.endsWith(".xml"))
        assertTrue(sanitizedWithExt.length <= 80)

        val veryLongNoExt = "b".repeat(120)
        val sanitizedNoExt = repo.sanitizeFileName(veryLongNoExt)
        assertTrue(sanitizedNoExt.endsWith(".xml"))
        assertTrue(sanitizedNoExt.length <= 80)

        val normal = repo.sanitizeFileName("sony_fe_50mm.xml")
        assertEquals("sony_fe_50mm.xml", normal)
    }

    // ── BUG-063: layerId, preset overwrite dedup, brush caps, corrupt flagging ─

    @Test
    fun bug063_editClipboardEngine_preservesValidLayerIdAndClearsDanglingLayerId() {
        val layer = EditLayer(id = "layer_keep", name = "Sky")
        val baseSource = EditGraph.defaultStudioGraph("content://media/external/images/media/src")
        val exposureNode = baseSource.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
            .copy(parameters = mapOf("exposure" to NodeParamValue.FloatValue(1.25f)), layerId = "layer_keep")
        val whiteBalanceNode = baseSource.nodes.first { it.kind == EditNodeKind.WHITE_BALANCE }
            .copy(parameters = mapOf("temperature" to NodeParamValue.FloatValue(0.4f)), layerId = "layer_missing")
        val sourceGraph = baseSource.copy(
            nodes = baseSource.nodes.map {
                when (it.kind) {
                    EditNodeKind.EXPOSURE_TONE -> exposureNode
                    EditNodeKind.WHITE_BALANCE -> whiteBalanceNode
                    else -> it
                }
            },
            layers = listOf(layer)
        )
        val targetGraph = EditGraph.defaultStudioGraph("content://media/external/images/media/dst")

        val pasteReplace = EditClipboardEngine.pasteGraphIntoTarget(
            targetGraph = targetGraph,
            sourceGraph = sourceGraph,
            mode = EditPasteMode.REPLACE,
            options = CopyEditsOptions(includeAutoMasks = true, includeGlobalGradientMasks = true)
        )
        assertEquals(
            "layer_keep",
            pasteReplace.graph.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }.layerId
        )
        assertNull(
            pasteReplace.graph.nodes.first { it.kind == EditNodeKind.WHITE_BALANCE }.layerId
        )
    }

    @Test
    fun bug063_studioLookPackCodec_overwriteReconcilesSplitIdAndNameCollision() {
        val existingA = buildSamplePreset("preset_id_a", "Alpha Look", "film_portra_400")
        val existingB = buildSamplePreset("preset_id_b", "Beta Look", "cinema_teal_amber")
        // Incoming matches existingA by ID and existingB by name
        val incoming = buildSamplePreset("preset_id_a", "Beta Look", "film_trix_bw")

        val plan = StudioLookPackCodec.planImport(
            incoming = listOf(incoming),
            existing = listOf(existingA, existingB),
            strategy = PresetImportConflictStrategy.OVERWRITE_EXISTING,
            nowMillis = 2_000_000L
        )
        assertEquals(1, plan.updatedCount)
        assertEquals(listOf("preset_id_a"), plan.toUpsert.map { it.id })
        assertEquals("Beta Look", plan.toUpsert.single().name)
        assertEquals(listOf("preset_id_b"), plan.toDeleteIds)
    }

    @Test
    fun bug063_pxeMaskCodec_capsBrushStrokesAndPointsDuringDecode() {
        val tooManyPts = (0 until (MaskBrushStroke.MAX_POINTS_PER_STROKE + 40)).joinToString(",") {
            val v = (it % 100) / 100.0
            "$v,$v"
        }
        val strokesJson = (0 until (MaskBrushStroke.MAX_STROKES_PER_LAYER + 15)).joinToString(",") { idx ->
            """{"id":"s$idx","size":0.1,"feather":0.5,"flow":1.0,"opacity":1.0,"isEraser":false,"pts":[$tooManyPts]}"""
        }
        val stackJson = """[{"type":"brush","id":"b1","label":"Brush","isEnabled":true,"combineMode":"ADD","inverted":false,"opacity":1.0,"strokes":[$strokesJson]}]"""
        val recipeJson = """{"format":"pixeledge.pxe","schemaVersion":2,"graphId":"g1","sourceUri":"content://media/external/images/media/1","nodes":[{"id":"exp_1","kind":"EXPOSURE_TONE","isEnabled":true,"opacity":1.0,"params":{"exposure":0.5},"maskStack":{"inverted":false,"opacity":1.0,"components":$stackJson}}]}"""

        val result = PxeIntegrityEngine.decodeWithIntegrityRecovery(recipeJson, "content://fallback")
        val decodedNode = result.document?.graph?.nodes?.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE }
        val brush = decodedNode?.maskStack?.components?.singleOrNull() as? MaskComponent.BrushLayer
        assertNotNull(brush)
        assertEquals(MaskBrushStroke.MAX_STROKES_PER_LAYER, brush!!.strokes.size)
        assertTrue(brush.strokes.all { it.points.size == MaskBrushStroke.MAX_POINTS_PER_STROKE })
    }

    @Test
    fun bug063_pxeIntegrityEngine_flagsEveryDroppedCorruptElement() {
        val json = """
            {
              "format": "pixeledge.pxe",
              "schemaVersion": 2,
              "graphId": "g_partial",
              "sourceUri": "content://media/external/images/media/1",
              "activeLook": {"id": "", "name": "BadLook", "strength": 1.0},
              "nodes": [
                {"id": "exp_ok", "kind": "EXPOSURE_TONE", "isEnabled": true, "opacity": 1.0, "params": {"exposure": 0.25}}
              ],
              "snapshots": [
                {
                  "id": "snap_1",
                  "name": "Mixed",
                  "createdAtMillis": 1000,
                  "activeLook": {"id": "ok_look", "name": "BadStrength", "strength": "oops"},
                  "nodes": [
                    {"id": "s_ok", "kind": "EXPOSURE_TONE", "isEnabled": true, "opacity": 1.0, "params": {"exposure": 0.5}},
                    {"id": "s_bad", "kind": "NOT_A_REAL_KIND"}
                  ],
                  "layers": [
                    {"id": "", "name": "MissingId"}
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = PxeIntegrityEngine.decodeWithIntegrityRecovery(json, "content://fallback")
        assertNotNull(result.document)
        assertTrue("Partial recovery must be flagged", result.recoveredPartialDraft)
        assertEquals(4, result.skippedCorruptElements)
    }
}
