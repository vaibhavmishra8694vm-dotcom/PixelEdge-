package com.example

import android.content.Context
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.core.common.AppConstants
import com.example.core.common.DefaultDispatcherProvider
import com.example.core.common.DispatcherProvider
import com.example.core.gpu.GpuCapabilityDetector
import com.example.core.gpu.OffscreenTileRenderer
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.FullResExportEngine
import com.example.core.imaging.FullResImageDecoder
import com.example.core.imaging.ImageDecoderContract
import com.example.core.imaging.PyramidProxyGenerator
import com.example.core.ml.AndroidMlDelegateDetector
import com.example.core.ml.HardwareProfileInspector
import com.example.core.storage.CacheDirectoryManager
import com.example.core.storage.ExifMetadataReader
import com.example.core.storage.ExportFileWriter
import com.example.core.storage.MediaStoreDataSource
import com.example.core.storage.PresetDocumentStorage
import com.example.core.storage.SafDocumentHelper
import com.example.data.local.PixelEdgeDatabase
import com.example.data.local.SettingsDataStore
import com.example.data.repository.CustomPresetRepository
import com.example.data.repository.ExportHistoryRepository
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

class PixelEdgeContainer(appContext: Context) {
    val dispatchers: DispatcherProvider = DefaultDispatcherProvider()
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.default)

    val cacheDirectoryManager = CacheDirectoryManager(appContext, dispatchers)

    val thumbnailImageLoader: ImageLoader = ImageLoader.Builder(appContext)
        .memoryCache {
            MemoryCache.Builder(appContext)
                .maxSizePercent(0.22)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDirectoryManager.thumbnailCacheDir)
                .maxSizeBytes(AppConstants.THUMBNAIL_DISK_CACHE_MAX_BYTES)
                .build()
        }
        .respectCacheHeaders(false)
        .allowHardware(true)
        .crossfade(120)
        .build()

    val database: PixelEdgeDatabase = PixelEdgeDatabase.build(appContext)
    val settingsDataStore = SettingsDataStore(appContext)

    val mediaStoreDataSource = MediaStoreDataSource(appContext, dispatchers)
    val exifMetadataReader = ExifMetadataReader(appContext, dispatchers)
    val safDocumentHelper = SafDocumentHelper(appContext, dispatchers)

    val mediaRepository = MediaRepository(
        mediaStoreDataSource = mediaStoreDataSource,
        exifMetadataReader = exifMetadataReader,
        safDocumentHelper = safDocumentHelper,
        cacheDirectoryManager = cacheDirectoryManager,
        thumbnailImageLoader = thumbnailImageLoader
    )

    val settingsRepository = SettingsRepository(settingsDataStore)
    val projectDraftRepository = ProjectDraftRepository(
        appContext = appContext,
        draftDao = database.projectDraftDao(),
        snapshotDao = database.projectSnapshotDao(),
        favoriteDao = database.favoritePhotoDao(),
        dispatchers = dispatchers
    )
    val exportHistoryRepository = ExportHistoryRepository(
        exportHistoryDao = database.exportHistoryDao(),
        dispatchers = dispatchers
    )
    val customPresetRepository = CustomPresetRepository(
        presetDao = database.customPresetDao(),
        dispatchers = dispatchers
    )
    val presetDocumentStorage = PresetDocumentStorage(appContext, dispatchers)

    private val gpuCapabilityDetector = GpuCapabilityDetector(appContext, dispatchers)
    private val mlDelegateDetector = AndroidMlDelegateDetector(appContext)

    val hardwareProfileInspector = HardwareProfileInspector(
        context = appContext,
        gpuDetector = gpuCapabilityDetector,
        mlDetector = mlDelegateDetector,
        dispatchers = dispatchers
    )

    val fullResImageDecoder: ImageDecoderContract = FullResImageDecoder(appContext, dispatchers)
    val pyramidProxyGenerator = PyramidProxyGenerator(appContext, fullResImageDecoder, dispatchers)
    val offscreenTileRenderer = OffscreenTileRenderer(dispatchers)
    val exportFileWriter = ExportFileWriter(appContext, dispatchers)
    val fullResExportEngine = FullResExportEngine(
        context = appContext,
        dispatchers = dispatchers,
        offscreenTileRenderer = offscreenTileRenderer,
        exportFileWriter = exportFileWriter,
        hardwareProfileInspector = hardwareProfileInspector
    )
    val batchExportEngine = BatchExportEngine(
        dispatchers = dispatchers,
        singleItemExporter = fullResExportEngine
    )

    private val _memoryPressureEvents = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    val memoryPressureEvents: SharedFlow<Int> = _memoryPressureEvents.asSharedFlow()

    fun onTrimMemory(level: Int) {
        thumbnailImageLoader.memoryCache?.trimMemory(level)
        _memoryPressureEvents.tryEmit(level)
        appScope.launch {
            hardwareProfileInspector.refreshMemorySnapshot()
        }
    }
}
