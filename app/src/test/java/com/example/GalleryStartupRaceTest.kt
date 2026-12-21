package com.example

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.gpu.GpuCapabilityDetector
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.FullResExportEngine
import com.example.core.gpu.OffscreenTileRenderer
import com.example.core.ml.AndroidMlDelegateDetector
import com.example.core.ml.HardwareProfileInspector
import com.example.core.storage.CacheDirectoryManager
import com.example.core.storage.ExifMetadataReader
import com.example.core.storage.ExportFileWriter
import com.example.core.storage.MediaStoreDataSource
import com.example.core.storage.SafDocumentHelper
import com.example.data.local.FavoritePhotoEntity
import com.example.data.local.PixelEdgeDatabase
import com.example.data.local.ProjectDraftEntity
import com.example.data.local.SettingsDataStore
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.ImageFormat
import com.example.domain.model.MediaPermissionState
import com.example.domain.model.PhotoAsset
import com.example.ui.gallery.GalleryViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class GalleryStartupRaceTest {

    private lateinit var testDispatcher: TestDispatcher
    private lateinit var database: PixelEdgeDatabase
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, PixelEdgeDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCoroutineContext(testDispatcher)
            .build()
        viewModelStore = ViewModelStore()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        database.close()
        Dispatchers.resetMain()
    }

    private fun testDispatchers(dispatcher: CoroutineDispatcher) = object : DispatcherProvider {
        override val main: CoroutineDispatcher = dispatcher
        override val io: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
        override val unconfined: CoroutineDispatcher = dispatcher
    }

    private fun fakePhoto(id: Long, name: String): PhotoAsset = PhotoAsset(
        id = id,
        uriString = "content://media/external/images/media/$id",
        displayName = name,
        mimeType = "image/jpeg",
        format = ImageFormat.JPEG,
        sizeBytes = 1_024_000L,
        width = 4000,
        height = 3000,
        dateModifiedSeconds = 1_700_000_000L + id,
        dateTakenMillis = (1_700_000_000L + id) * 1000L,
        bucketId = "cam",
        bucketDisplayName = "Camera",
        relativePath = "DCIM/Camera/"
    )

    private fun createViewModel(
        context: Context,
        mediaRepository: MediaRepository,
        dispatchers: DispatcherProvider
    ): GalleryViewModel {
        val settingsRepo = SettingsRepository(SettingsDataStore(context))
        val draftRepo = ProjectDraftRepository(
            appContext = context,
            draftDao = database.projectDraftDao(),
            snapshotDao = database.projectSnapshotDao(),
            favoriteDao = database.favoritePhotoDao(),
            dispatchers = dispatchers
        )
        val exportHistoryRepo = ExportHistoryRepository(
            exportHistoryDao = database.exportHistoryDao(),
            dispatchers = dispatchers
        )
        val hardwareProfileInspector = HardwareProfileInspector(
            context = context,
            gpuDetector = GpuCapabilityDetector(context, dispatchers),
            mlDetector = AndroidMlDelegateDetector(context),
            dispatchers = dispatchers
        )
        val batchExportEngine = BatchExportEngine(
            dispatchers = dispatchers,
            singleItemExporter = FullResExportEngine(
                context = context,
                dispatchers = dispatchers,
                offscreenTileRenderer = com.example.core.gpu.OffscreenTileRenderer(dispatchers),
                exportFileWriter = ExportFileWriter(context, dispatchers),
                hardwareProfileInspector = hardwareProfileInspector,
                thermalStatusProvider = com.example.core.ai.AndroidThermalStatusProvider(context)
            )
        )
        return GalleryViewModel(
            mediaRepository = mediaRepository,
            settingsRepository = settingsRepo,
            projectDraftRepository = draftRepo,
            exportHistoryRepository = exportHistoryRepo,
            batchExportEngine = batchExportEngine,
            hardwareProfileInspector = hardwareProfileInspector,
            dispatchers = dispatchers,
            savedStateHandle = SavedStateHandle()
        ).also { vm ->
            ViewModelProvider(
                viewModelStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T = vm as T
                }
            )["gallery_vm", GalleryViewModel::class.java]
        }
    }

    private fun createFakeMediaRepository(
        context: Context,
        dispatchers: DispatcherProvider,
        deferred: CompletableDeferred<AppResult<List<PhotoAsset>>>
    ): MediaRepository {
        val dataSource = MediaStoreDataSource(context, dispatchers)
        val exifReader = ExifMetadataReader(context, dispatchers)
        val safHelper = SafDocumentHelper(context, dispatchers)
        val cacheManager = CacheDirectoryManager(context, dispatchers)
        val imageLoader = ImageLoader.Builder(context).build()
        return object : MediaRepository(dataSource, exifReader, safHelper, cacheManager, imageLoader) {
            override fun observeLibraryChanges(): Flow<Unit> = emptyFlow()
            override suspend fun loadAllPhotos(): AppResult<List<PhotoAsset>> = deferred.await()
        }
    }

    @Test
    fun metadataEmissionsDuringInFlightInitialLoadNeverLeaveIsLoadingStuckTrue() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatchers = testDispatchers(testDispatcher)
        val loadDeferred = CompletableDeferred<AppResult<List<PhotoAsset>>>()
        val mediaRepo = createFakeMediaRepository(context, dispatchers, loadDeferred)
        val viewModel = createViewModel(context, mediaRepo, dispatchers)

        viewModel.onPermissionStateEvaluated(MediaPermissionState.GRANTED_FULL)
        testScheduler.runCurrent()

        // Initial load is genuinely in flight.
        assertTrue("Expected isLoading=true while initial load is in flight", viewModel.uiState.value.isLoading)

        val photos = listOf(
            fakePhoto(1L, "IMG_001.jpg"),
            fakePhoto(2L, "IMG_002.jpg"),
            fakePhoto(3L, "IMG_003.jpg")
        )

        // Complete the library load AND immediately race Room drafts/favorites emissions
        // before the load's recompute job finishes.
        loadDeferred.complete(AppResult.Success(photos))
        database.projectDraftDao().upsertDraft(
            ProjectDraftEntity(
                photoUri = photos.first().uriString,
                displayName = photos.first().displayName,
                formatName = "JPEG",
                width = 4000,
                height = 3000,
                graphJson = "{}",
                updatedAtMillis = 1_700_000_999_000L
            )
        )
        database.favoritePhotoDao().upsertFavorite(
            FavoritePhotoEntity(
                photoUri = photos[1].uriString,
                starredAtMillis = 1_700_000_999_500L
            )
        )

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse("isLoading must never stay stuck true after load completes", state.isLoading)
        assertEquals(3, state.displayedPhotos.size)
        assertEquals(3, state.totalLibraryCount)
        assertEquals(1, state.libraryCounts.favoritesCount)
        assertEquals(1, state.libraryCounts.editedCount)
    }

    @Test
    fun emptyLoadResultClearsLoadingAndCannotFlipBackOnMetadataUpdates() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatchers = testDispatchers(testDispatcher)
        val loadDeferred = CompletableDeferred<AppResult<List<PhotoAsset>>>()
        val mediaRepo = createFakeMediaRepository(context, dispatchers, loadDeferred)
        val viewModel = createViewModel(context, mediaRepo, dispatchers)

        viewModel.onPermissionStateEvaluated(MediaPermissionState.GRANTED_FULL)
        testScheduler.runCurrent()
        assertTrue(viewModel.uiState.value.isLoading)

        loadDeferred.complete(AppResult.Success(emptyList()))
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)

        // Subsequent metadata emission must not flip isLoading back to true.
        database.favoritePhotoDao().upsertFavorite(
            FavoritePhotoEntity(
                photoUri = "content://media/external/images/media/99",
                starredAtMillis = 1_700_001_000_000L
            )
        )
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
    }
}
