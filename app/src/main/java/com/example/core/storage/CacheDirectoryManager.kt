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

    val restoreCacheDir: File
        get() = File(context.cacheDir, AppConstants.RESTORE_CACHE_DIR).apply { mkdirs() }

    suspend fun inspectStorageReport(lastCleanedMillis: Long = 0L): StorageCacheReport =
        withContext(dispatchers.io) {
            inspectReportSync(lastCleanedMillis)
        }

    suspend fun calculateTotalCacheSizeBytes(): Long = withContext(dispatchers.io) {
        inspectReportSync(lastCleanedMillis = 0L).totalReclaimableBytes
    }

    suspend fun clearAllCaches(imageLoader: ImageLoader? = null): Long =
        clearReclaimableCaches(
            scope = CacheCleanupScope.ALL_RECLAIMABLE,
            imageLoader = imageLoader,
            cleanedAtMillis = System.currentTimeMillis()
        ).reportAfterCleanup.totalReclaimableBytes

    suspend fun clearReclaimableCaches(
        scope: CacheCleanupScope,
        imageLoader: ImageLoader? = null,
        cleanedAtMillis: Long = System.currentTimeMillis()
    ): CacheCleanupResult = withContext(dispatchers.io) {
        val before = inspectReportSync(lastCleanedMillis = cleanedAtMillis)
        var removedCount = 0
        var skippedProtected = 0

        if (scope == CacheCleanupScope.THUMBNAILS_ONLY || scope == CacheCleanupScope.ALL_RECLAIMABLE) {
            imageLoader?.memoryCache?.clear()
            runCatching { imageLoader?.diskCache?.clear() }
            val (r, s) = CacheSafetyPolicy.cleanChildrenSafely(thumbnailCacheDir, context.cacheDir)
            removedCount += r
            skippedProtected += s
        }

        if (scope == CacheCleanupScope.TEMP_AND_SCRATCH_ONLY || scope == CacheCleanupScope.ALL_RECLAIMABLE) {
            val (rScratch, sScratch) = CacheSafetyPolicy.cleanChildrenSafely(decodeScratchDir, context.cacheDir)
            val (rRestore, sRestore) = CacheSafetyPolicy.cleanChildrenSafely(restoreCacheDir, context.cacheDir)
            val (rOrphan, sOrphan) = CacheSafetyPolicy.cleanOrphanedRootTempFiles(
                cacheRootDir = context.cacheDir,
                excludedSubdirs = setOf(thumbnailCacheDir, decodeScratchDir, restoreCacheDir),
                minAgeMillis = 0L
            )
            removedCount += rScratch + rRestore + rOrphan
            skippedProtected += sScratch + sRestore + sOrphan
        }

        val after = inspectReportSync(lastCleanedMillis = cleanedAtMillis)
        val reclaimed = (before.totalReclaimableBytes - after.totalReclaimableBytes).coerceAtLeast(0L)
        CacheCleanupResult(
            reportAfterCleanup = after,
            reclaimedBytes = reclaimed,
            removedFileCount = removedCount,
            skippedProtectedCount = skippedProtected
        )
    }

    suspend fun pruneStaleTempFilesOnStartup(
        maxAgeMillis: Long = CacheSafetyPolicy.DEFAULT_STALE_TEMP_AGE_MS
    ): Int = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        val (rOrphan, _) = CacheSafetyPolicy.cleanOrphanedRootTempFiles(
            cacheRootDir = context.cacheDir,
            excludedSubdirs = setOf(thumbnailCacheDir, decodeScratchDir, restoreCacheDir),
            minAgeMillis = maxAgeMillis,
            nowMillis = now
        )
        var rScratch = 0
        if (decodeScratchDir.exists() && decodeScratchDir.isDirectory) {
            decodeScratchDir.listFiles()?.forEach { child ->
                if (CacheSafetyPolicy.isInsideAllowedRoot(child, context.cacheDir) &&
                    !CacheSafetyPolicy.isProtectedPath(child)
                ) {
                    val isOrphanRawMmap = child.name.startsWith(
                        com.example.core.imaging.raw.DngLinearRawDecoder.MMAP_FILE_PREFIX
                    )
                    val age = (now - child.lastModified()).coerceAtLeast(0L)
                    if ((isOrphanRawMmap || age >= maxAgeMillis) &&
                        runCatching { child.deleteRecursively() }.getOrDefault(false)
                    ) {
                        rScratch++
                    }
                }
            }
        }
        val rRestore = com.example.core.ai.RestoreDerivedAssetStore(context.cacheDir)
            .pruneOrphans(activeKeys = emptySet(), maxAgeMs = maxAgeMillis, nowMs = now)
        val rLibRaw = com.example.core.imaging.raw.LibRawDecoder.cleanupOrphanedTempFiles(context.cacheDir)
        rOrphan + rScratch + rRestore + rLibRaw
    }

    suspend fun pruneOrphanedRestoreAssets(activeKeys: Set<String>): Int = withContext(dispatchers.io) {
        com.example.core.ai.RestoreDerivedAssetStore(context.cacheDir)
            .pruneOrphans(activeKeys = activeKeys)
    }

    private fun inspectReportSync(lastCleanedMillis: Long): StorageCacheReport {
        val mainDb = context.getDatabasePath(AppConstants.DATABASE_NAME)
        val dbFiles = listOf(
            mainDb,
            File("${mainDb.path}-wal"),
            File("${mainDb.path}-shm")
        )
        return CacheSafetyPolicy.inspectCacheDirectories(
            cacheRootDir = context.cacheDir,
            thumbnailCacheDir = thumbnailCacheDir,
            decodeScratchDir = decodeScratchDir,
            databaseFiles = dbFiles,
            lastCleanedMillis = lastCleanedMillis,
            restoreCacheDir = restoreCacheDir
        )
    }
}
