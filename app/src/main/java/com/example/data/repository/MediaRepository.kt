package com.example.data.repository

import android.net.Uri
import coil.ImageLoader
import com.example.core.common.AppResult
import com.example.core.storage.CacheCleanupResult
import com.example.core.storage.CacheCleanupScope
import com.example.core.storage.CacheDirectoryManager
import com.example.core.storage.ExifMetadataReader
import com.example.core.storage.MediaStoreDataSource
import com.example.core.storage.SafDocumentHelper
import com.example.core.storage.StorageCacheReport
import com.example.domain.model.ExifSummary
import com.example.domain.model.PhotoAsset
import kotlinx.coroutines.flow.Flow
import java.util.concurrent.ConcurrentHashMap

open class MediaRepository(
    private val mediaStoreDataSource: MediaStoreDataSource,
    private val exifMetadataReader: ExifMetadataReader,
    private val safDocumentHelper: SafDocumentHelper,
    private val cacheDirectoryManager: CacheDirectoryManager,
    private val thumbnailImageLoader: ImageLoader
) {
    private val cameraModelCache = ConcurrentHashMap<String, String>()

    open fun observeLibraryChanges(): Flow<Unit> = mediaStoreDataSource.observeMediaChanges()

    open suspend fun loadAllPhotos(): AppResult<List<PhotoAsset>> =
        mediaStoreDataSource.queryAllPhotos()

    open suspend fun loadPhotosInFolders(folderPrefixes: List<String>): AppResult<List<PhotoAsset>> =
        mediaStoreDataSource.queryPhotosInFolders(folderPrefixes)

    open suspend fun deletePhotos(uris: List<Uri>): com.example.core.storage.DeleteMediaResult =
        mediaStoreDataSource.deletePhotos(uris)

    suspend fun readExif(photo: PhotoAsset): AppResult<ExifSummary> {
        val result = exifMetadataReader.readExif(photo)
        if (result is AppResult.Success) {
            result.data.cameraFullName?.let { camera ->
                cameraModelCache[photo.uriString] = camera
            }
        }
        return result
    }

    suspend fun readExifForUri(uri: Uri): AppResult<ExifSummary> {
        val result = exifMetadataReader.readExifForUri(uri)
        if (result is AppResult.Success) {
            result.data.cameraFullName?.let { camera ->
                cameraModelCache[uri.toString()] = camera
            }
        }
        return result
    }

    fun getCachedCameraModels(): Map<String, String> = cameraModelCache.toMap()

    suspend fun resolveExternalUri(uri: Uri): AppResult<PhotoAsset> =
        safDocumentHelper.resolveDocumentAsPhotoAsset(uri)

    fun persistSafPermission(uri: Uri) = safDocumentHelper.tryPersistReadPermission(uri)

    suspend fun getCacheSizeBytes(): Long = cacheDirectoryManager.calculateTotalCacheSizeBytes()

    suspend fun getStorageCacheReport(lastCleanedMillis: Long = 0L): StorageCacheReport =
        cacheDirectoryManager.inspectStorageReport(lastCleanedMillis)

    suspend fun clearCaches(): Long = cacheDirectoryManager.clearAllCaches(thumbnailImageLoader)

    suspend fun clearStorageCaches(
        scope: CacheCleanupScope,
        cleanedAtMillis: Long = System.currentTimeMillis()
    ): CacheCleanupResult = cacheDirectoryManager.clearReclaimableCaches(
        scope = scope,
        imageLoader = thumbnailImageLoader,
        cleanedAtMillis = cleanedAtMillis
    )

    suspend fun pruneStaleTempFilesOnStartup(): Int =
        cacheDirectoryManager.pruneStaleTempFilesOnStartup()

    fun isUriReadable(uriString: String): Boolean =
        safDocumentHelper.isUriReadable(uriString)
}
