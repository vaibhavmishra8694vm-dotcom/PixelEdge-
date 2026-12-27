package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import com.example.core.common.DispatcherProvider
import com.example.core.gpu.ImagePyramidPlan
import com.example.core.gpu.PyramidLevel
import com.example.core.gpu.TileGridPlan
import com.example.core.gpu.TileMemoryBudget
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeKind
import com.example.core.graph.EditSnapshot
import com.example.core.graph.NodeParamValue
import com.example.core.imaging.BitDepth
import com.example.core.imaging.ColorPipelineTransform
import com.example.core.imaging.ColorSpaceDescriptor
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.ImageMetadataDescriptor
import com.example.core.imaging.InputColorProfile
import com.example.core.imaging.WorkingColorSpace
import com.example.core.storage.CacheDirectoryManager
import com.example.core.storage.ExifMetadataReader
import com.example.core.storage.MediaStoreDataSource
import com.example.core.storage.SafDocumentHelper
import com.example.data.local.PixelEdgeDatabase
import com.example.data.local.ProjectDraftDao
import com.example.data.local.ProjectDraftEntity
import com.example.data.local.ProjectSnapshotDao
import com.example.data.local.ProjectSnapshotEntity
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.domain.model.ImageFormat
import com.example.domain.model.ProjectDraft
import com.example.ui.editor.EditorCanvasState
import com.example.ui.editor.EditorEffect
import com.example.ui.editor.EditorProjectController
import com.example.ui.editor.EditorSavedStateStore
import com.example.ui.editor.EditorUiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class DraftPersistenceLifecycleTest {

    private lateinit var context: Context
    private lateinit var testDispatcher: TestDispatcher
    private lateinit var dispatchers: DispatcherProvider
    private lateinit var database: PixelEdgeDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = testDispatcher
            override val io: CoroutineDispatcher = testDispatcher
            override val default: CoroutineDispatcher = testDispatcher
            override val unconfined: CoroutineDispatcher = testDispatcher
        }
        database = Room.inMemoryDatabaseBuilder(context, PixelEdgeDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCoroutineContext(testDispatcher)
            .build()
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun reopeningPhoto_afterFiveSaves_newControllerPersistsLatestEdit() = runTest(testDispatcher) {
        val photoUri = "content://media/external/images/media/42"
        val repo = ProjectDraftRepository(
            appContext = context,
            draftDao = database.projectDraftDao(),
            snapshotDao = database.projectSnapshotDao(),
            favoriteDao = database.favoritePhotoDao(),
            dispatchers = dispatchers
        )
        val mediaRepo = createMediaRepository()

        val firstScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val firstHistory = EditGraphHistoryManager(EditGraph.defaultStudioGraph(photoUri))
        val firstController = createController(firstScope, photoUri, firstHistory, repo, mediaRepo)

        // Perform 5 saves in session 1 so the singleton write guard records generation 5.
        for (i in 1..5) {
            val edited = graphWithExposure(photoUri, i * 0.1f)
            firstHistory.replaceBaselineFromRecovery(edited, actionLabel = "Edit $i")
            firstController.scheduleDebouncedDraftSave(edited)
            testDispatcher.scheduler.advanceTimeBy(700L)
            testDispatcher.scheduler.runCurrent()
        }
        firstController.cancelJobs()
        firstScope.cancel()

        // Reopen the same photo with a brand new controller (local draftSaveGen starts at 0).
        val secondScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val secondHistory = EditGraphHistoryManager(EditGraph.defaultStudioGraph(photoUri))
        val secondController = createController(secondScope, photoUri, secondHistory, repo, mediaRepo)
        val latestEdit = graphWithExposure(photoUri, 1.75f)
        val expectedJson = latestEdit.toCompactJson()

        secondHistory.replaceBaselineFromRecovery(latestEdit, actionLabel = "Reopened edit")
        secondController.scheduleDebouncedDraftSave(latestEdit)
        testDispatcher.scheduler.advanceTimeBy(700L)
        testDispatcher.scheduler.runCurrent()

        val persisted = repo.getDraftByUri(photoUri)
        assertNotNull(persisted)
        assertEquals(expectedJson, persisted!!.graphJson)

        secondController.cancelJobs()
        secondScope.cancel()
    }

    @Test
    fun clearViewModelLifecycle_withPausedDispatcher_flushesDraftToRoom() = runTest(testDispatcher) {
        val photoUri = "content://media/external/images/media/99"
        val ioDispatcher = StandardTestDispatcher(testDispatcher.scheduler)
        val splitDispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = testDispatcher
            override val io: CoroutineDispatcher = ioDispatcher
            override val default: CoroutineDispatcher = testDispatcher
            override val unconfined: CoroutineDispatcher = testDispatcher
        }
        val repo = ProjectDraftRepository(
            appContext = context,
            draftDao = database.projectDraftDao(),
            snapshotDao = database.projectSnapshotDao(),
            favoriteDao = database.favoritePhotoDao(),
            dispatchers = splitDispatchers
        )
        val mediaRepo = createMediaRepository()

        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val history = EditGraphHistoryManager(EditGraph.defaultStudioGraph(photoUri))
        val controller = createController(vmScope, photoUri, history, repo, mediaRepo)

        val edited = graphWithExposure(photoUri, 0.85f)
        history.replaceBaselineFromRecovery(edited, actionLabel = "Exit edit")
        controller.markPendingAutoSave()

        // Mirror EditorViewModel.onCleared() ordering with IO dispatcher still paused.
        controller.flushPendingDraftSave()
        controller.cancelJobs()
        vmScope.cancel()

        // While paused, Room has not received the write yet.
        assertNull(database.projectDraftDao().getDraftByUri(photoUri))

        // Resuming the paused dispatcher executes the background flush upsert.
        advanceUntilIdle()
        val persisted = database.projectDraftDao().getDraftByUri(photoUri)
        assertNotNull(persisted)
        assertEquals(edited.toCompactJson(), persisted!!.graphJson)
    }

    @Test
    fun saveDraftIfLatest_firstUpsertThrows_retryWithSamePayloadWritesToRoom() = runTest(testDispatcher) {
        val photoUri = "content://media/external/images/media/101"
        val flakyDao = FailOnceDraftDao(database.projectDraftDao())
        val repo = ProjectDraftRepository(
            appContext = context,
            draftDao = flakyDao,
            snapshotDao = database.projectSnapshotDao(),
            favoriteDao = database.favoritePhotoDao(),
            dispatchers = dispatchers
        )
        val draft = ProjectDraft(
            photoUri = photoUri,
            displayName = "sample.jpg",
            formatName = ImageFormat.JPEG.name,
            width = 100,
            height = 100,
            graphJson = graphWithExposure(photoUri, 0.5f).toCompactJson(),
            updatedAtMillis = 1234L
        )
        val token = repo.mintDraftToken(photoUri)

        try {
            repo.saveDraftIfLatest(draft, generation = token) { true }
            fail("Expected first upsertDraft attempt to throw")
        } catch (_: IOException) {
            // Expected failure
        }
        assertEquals(1, flakyDao.upsertAttempts)
        assertNull(database.projectDraftDao().getDraftByUri(photoUri))

        // Retrying with the exact same payload must succeed and write to Room.
        assertTrue(repo.saveDraftIfLatest(draft, generation = token) { true })
        assertEquals(2, flakyDao.upsertAttempts)
        assertEquals(draft.graphJson, database.projectDraftDao().getDraftByUri(photoUri)?.graphJson)

        // Subsequent duplicate write with the same payload is deduplicated after success.
        val nextToken = repo.mintDraftToken(photoUri)
        assertFalse(repo.saveDraftIfLatest(draft, generation = nextToken) { true })
        assertEquals(2, flakyDao.upsertAttempts)
    }

    @Test
    fun saveDraftAndSnapshot_firstUpsertThrows_retryPersistsBoth() = runTest(testDispatcher) {
        val photoUri = "content://media/external/images/media/102"
        val flakyDraftDao = FailOnceDraftDao(database.projectDraftDao())
        val flakySnapshotDao = FailOnceSnapshotDao(database.projectSnapshotDao())
        val repo = ProjectDraftRepository(
            appContext = context,
            draftDao = flakyDraftDao,
            snapshotDao = flakySnapshotDao,
            favoriteDao = database.favoritePhotoDao(),
            dispatchers = dispatchers
        )
        val graph = graphWithExposure(photoUri, -0.4f)
        val draft = ProjectDraft(
            photoUri = photoUri,
            displayName = "snap.jpg",
            formatName = ImageFormat.JPEG.name,
            width = 100,
            height = 100,
            graphJson = graph.toCompactJson(),
            updatedAtMillis = 5678L
        )

        try {
            repo.saveDraft(draft)
            fail("Expected first saveDraft to throw")
        } catch (_: IOException) {
            // Expected failure
        }
        repo.saveDraft(draft)
        assertEquals(2, flakyDraftDao.upsertAttempts)
        assertEquals(draft.graphJson, database.projectDraftDao().getDraftByUri(photoUri)?.graphJson)

        val snapshot = EditSnapshot(id = "snap_retry", name = "Warm", createdAtMillis = 9000L, graph = graph)
        try {
            repo.saveSnapshot(photoUri, snapshot)
            fail("Expected first saveSnapshot to throw")
        } catch (_: IOException) {
            // Expected failure
        }
        assertTrue(repo.saveSnapshot(photoUri, snapshot))
        assertEquals(2, flakySnapshotDao.upsertAttempts)
        assertNotNull(database.projectSnapshotDao().getSnapshotById("snap_retry"))
        assertFalse(repo.saveSnapshot(photoUri, snapshot))
        assertEquals(2, flakySnapshotDao.upsertAttempts)
    }

    private fun createController(
        scope: CoroutineScope,
        photoUri: String,
        history: EditGraphHistoryManager,
        repo: ProjectDraftRepository,
        mediaRepo: MediaRepository
    ): EditorProjectController {
        val ready = createReadyCanvasState(history.state().currentGraph)
        val uiState = MutableStateFlow(EditorUiState(uriString = photoUri, canvasState = ready))
        return EditorProjectController(
            scope = scope,
            uiState = uiState,
            effects = MutableSharedFlow<EditorEffect>(extraBufferCapacity = 8),
            stateStore = EditorSavedStateStore(SavedStateHandle()),
            historyManager = history,
            mediaRepository = mediaRepo,
            projectDraftRepository = repo,
            photoUriProvider = { photoUri },
            onPhotoUriRelinked = {},
            syncHistoryToUiState = {},
            hydrateSmartMasks = {},
            dismissSheet = {}
        )
    }

    private fun createMediaRepository(): MediaRepository = MediaRepository(
        mediaStoreDataSource = MediaStoreDataSource(context, dispatchers),
        exifMetadataReader = ExifMetadataReader(context, dispatchers),
        safDocumentHelper = SafDocumentHelper(context, dispatchers),
        cacheDirectoryManager = CacheDirectoryManager(context, dispatchers),
        thumbnailImageLoader = ImageLoader.Builder(context).build()
    )

    private fun graphWithExposure(photoUri: String, ev: Float): EditGraph {
        val base = EditGraph.defaultStudioGraph(photoUri)
        val exposureNode = base.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        return base.updateParameter(exposureNode.id, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(ev))
    }

    private fun createReadyCanvasState(graph: EditGraph): EditorCanvasState.Ready {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        return EditorCanvasState.Ready(
            bitmap = bitmap,
            descriptor = ImageMetadataDescriptor(
                width = 100,
                height = 100,
                format = ImageFormat.JPEG,
                bitDepth = BitDepth.BIT_8,
                colorSpace = ColorSpaceDescriptor("sRGB", isWideGamut = false, transferFunction = "sRGB"),
                decodedWidth = 100,
                decodedHeight = 100,
                isSubsampledForPreview = false
            ),
            colorTransform = ColorPipelineTransform(
                inputProfile = InputColorProfile.SRGB,
                workingSpace = WorkingColorSpace.LINEAR_SCENE_REFERRED_SRGB,
                outputTarget = DisplayColorTarget.SRGB_DISPLAY,
                inputToWorkingMatrix3x3 = identity,
                workingToOutputMatrix3x3 = identity,
                enableSceneToneMapping = false
            ),
            pyramidPlan = ImagePyramidPlan(
                originalWidth = 100,
                originalHeight = 100,
                levels = listOf(PyramidLevel(0, 100, 100, 1f, 100L * 100L * 8L)),
                interactivePreviewLevelIndex = 0,
                totalPyramidBytesFp16 = 100L * 100L * 8L
            ),
            tileGridPlan = TileGridPlan(
                imageWidth = 100,
                imageHeight = 100,
                tileSizePx = 512,
                overlapHaloPx = 0,
                columns = 1,
                rows = 1,
                tiles = emptyList(),
                peakSingleTileBytesFp16 = 0L
            ),
            budget = TileMemoryBudget(
                tileSizePx = 512,
                overlapHaloPx = 0,
                pyramidMaxPreviewDimPx = 1024,
                maxCachedTextures = 4,
                maxCachedFbos = 4,
                useHalfFloat16Bit = true
            ),
            displayName = "test.jpg",
            graph = graph
        )
    }

    private class FailOnceDraftDao(private val delegate: ProjectDraftDao) : ProjectDraftDao {
        var upsertAttempts = 0
            private set

        override fun observeAllDrafts(): Flow<List<ProjectDraftEntity>> = delegate.observeAllDrafts()
        override suspend fun getAllDrafts(): List<ProjectDraftEntity> = delegate.getAllDrafts()
        override fun observeDraftByUri(photoUri: String): Flow<ProjectDraftEntity?> = delegate.observeDraftByUri(photoUri)
        override suspend fun getDraftByUri(photoUri: String): ProjectDraftEntity? = delegate.getDraftByUri(photoUri)
        override suspend fun deleteDraftByUri(photoUri: String) = delegate.deleteDraftByUri(photoUri)
        override fun observeDraftCount(): Flow<Int> = delegate.observeDraftCount()

        override suspend fun upsertDraft(draft: ProjectDraftEntity): Long {
            upsertAttempts++
            if (upsertAttempts == 1) throw IOException("Simulated Room write failure")
            return delegate.upsertDraft(draft)
        }
    }

    private class FailOnceSnapshotDao(private val delegate: ProjectSnapshotDao) : ProjectSnapshotDao {
        var upsertAttempts = 0
            private set

        override suspend fun getAllSnapshots(): List<ProjectSnapshotEntity> = delegate.getAllSnapshots()
        override fun observeSnapshotsForPhoto(photoUri: String): Flow<List<ProjectSnapshotEntity>> = delegate.observeSnapshotsForPhoto(photoUri)
        override suspend fun getSnapshotsForPhoto(photoUri: String): List<ProjectSnapshotEntity> = delegate.getSnapshotsForPhoto(photoUri)
        override suspend fun getSnapshotById(snapshotId: String): ProjectSnapshotEntity? = delegate.getSnapshotById(snapshotId)
        override fun observeSnapshotCountsByUri() = delegate.observeSnapshotCountsByUri()
        override suspend fun renameSnapshot(snapshotId: String, newName: String) = delegate.renameSnapshot(snapshotId, newName)
        override suspend fun rebindPhotoUri(oldPhotoUri: String, newPhotoUri: String) = delegate.rebindPhotoUri(oldPhotoUri, newPhotoUri)
        override suspend fun deleteSnapshotById(snapshotId: String) = delegate.deleteSnapshotById(snapshotId)
        override suspend fun deleteSnapshotsForPhoto(photoUri: String) = delegate.deleteSnapshotsForPhoto(photoUri)

        override suspend fun upsertSnapshot(snapshot: ProjectSnapshotEntity) {
            upsertAttempts++
            if (upsertAttempts == 1) throw IOException("Simulated Room snapshot failure")
            delegate.upsertSnapshot(snapshot)
        }
    }
}
