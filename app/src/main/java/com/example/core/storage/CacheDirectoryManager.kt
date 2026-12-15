package com.example.core.storage

import android.content.Context
import coil.ImageLoader
import com.example.core.common.AppConstants
import com.example.core.common.DispatcherProvider
import kotlinx.coroutines.withContext
import java.io.File

class CacheDirectoryManager(
    private val context: Context,
    private val dispatchers: DispatcherProvider
) {

    val thumbnailCacheDir: File
        get() = File(context.cacheDir, AppConstants.THUMBNAIL_DISK_CACHE_DIR).apply { mkdirs() }

    val decodeScratchDir: File
        get() = File(context.cacheDir, AppConstants.DECODE_SCRATCH_CACHE_DIR).apply { mkdirs() }

    suspend fun calculateTotalCacheSizeBytes(): Long = withContext(dispatchers.io) {
        directorySize(thumbnailCacheDir) + directorySize(decodeScratchDir)
    }

    suspend fun clearAllCaches(imageLoader: ImageLoader? = null): Long = withContext(dispatchers.io) {
        imageLoader?.memoryCache?.clear()
        runCatching { imageLoader?.diskCache?.clear() }
        deleteChildren(thumbnailCacheDir)
        deleteChildren(decodeScratchDir)
        calculateTotalCacheSizeBytes()
    }

    private fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) {
                total += file.length()
            }
        }
        return total
    }

    private fun deleteChildren(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { child ->
            runCatching { child.deleteRecursively() }
        }
    }
}
