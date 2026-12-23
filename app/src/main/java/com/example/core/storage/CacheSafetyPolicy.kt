package com.example.core.storage

import java.io.File
import java.util.Locale

enum class CacheCleanupScope {
    TEMP_AND_SCRATCH_ONLY,
    THUMBNAILS_ONLY,
    ALL_RECLAIMABLE
}

data class StorageCacheReport(
    val thumbnailCacheBytes: Long = 0L,
    val thumbnailFileCount: Int = 0,
    val decodeScratchBytes: Long = 0L,
    val decodeScratchFileCount: Int = 0,
    val orphanedTempBytes: Long = 0L,
    val orphanedTempFileCount: Int = 0,
    val databaseBytes: Long = 0L,
    val lastCleanedMillis: Long = 0L
) {
    val totalTempAndScratchBytes: Long
        get() = decodeScratchBytes + orphanedTempBytes

    val totalReclaimableBytes: Long
        get() = thumbnailCacheBytes + decodeScratchBytes + orphanedTempBytes

    val totalReclaimableFileCount: Int
        get() = thumbnailFileCount + decodeScratchFileCount + orphanedTempFileCount
}

data class CacheCleanupResult(
    val reportAfterCleanup: StorageCacheReport,
    val reclaimedBytes: Long,
    val removedFileCount: Int,
    val skippedProtectedCount: Int
)

/**
 * Pure-Kotlin storage diagnostics and safe cleanup policy.
 *
 * Guarantees that Room databases (`.db`, `.db-wal`, `.db-shm`), DataStore preferences
 * (`.preferences_pb`), active `.pxe` recipes, custom preset backups, and user files in
 * `files/` or MediaStore are NEVER modified or deleted during cache cleanup.
 */
object CacheSafetyPolicy {

    const val DEFAULT_STALE_TEMP_AGE_MS: Long = 30L * 60L * 1000L // 30 minutes

    private val PROTECTED_EXTENSIONS = setOf(
        "db",
        "db-wal",
        "db-shm",
        "db-journal",
        "pxe",
        "pxlook",
        "pxpack",
        "preferences_pb",
        "sqlite",
        "sqlite3"
    )

    private val PROTECTED_EXACT_NAMES = setOf(
        "databases",
        "datastore",
        "shared_prefs",
        "files",
        "no_backup",
        "code_cache"
    )

    private val PROTECTED_NAME_SUFFIXES = listOf(
        ".db",
        ".db-wal",
        ".db-shm",
        ".db-journal",
        ".pxe",
        ".pxlook.json",
        ".pxpack.json",
        ".preferences_pb"
    )

    fun isProtectedPath(file: File): Boolean {
        val nameLower = file.name.lowercase(Locale.ROOT)
        if (nameLower in PROTECTED_EXACT_NAMES) return true
        if (PROTECTED_NAME_SUFFIXES.any { nameLower.endsWith(it) }) return true
        val ext = file.extension.lowercase(Locale.ROOT)
        if (ext in PROTECTED_EXTENSIONS) return true

        var parent: File? = file.parentFile
        while (parent != null) {
            val parentName = parent.name.lowercase(Locale.ROOT)
            if (parentName in setOf("databases", "datastore", "shared_prefs")) {
                return true
            }
            parent = parent.parentFile
        }
        return false
    }

    fun isSafeOrphanedTempFileName(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        if (PROTECTED_NAME_SUFFIXES.any { lower.endsWith(it) }) return false
        return lower.startsWith("pixeledge_exp_") ||
            lower.startsWith("pixeledge_tmp_") ||
            lower.startsWith("pixeledge_restore_") ||
            lower.endsWith(".tmp") ||
            lower.endsWith(".part") ||
            lower.endsWith(".partial")
    }

    fun isInsideAllowedRoot(candidate: File, allowedRoot: File): Boolean {
        val rootPath = runCatching { allowedRoot.canonicalFile.path }.getOrNull() ?: return false
        val candPath = runCatching { candidate.canonicalFile.path }.getOrNull() ?: return false
        return candPath == rootPath || candPath.startsWith(rootPath + File.separator)
    }

    fun measureDirectory(dir: File): Pair<Long, Int> {
        if (!dir.exists() || !dir.isDirectory) return 0L to 0
        var totalBytes = 0L
        var fileCount = 0
        dir.walkTopDown()
            .onEnter { sub -> !isProtectedPath(sub) }
            .forEach { file ->
                if (file.isFile && !isProtectedPath(file)) {
                    totalBytes += file.length().coerceAtLeast(0L)
                    fileCount++
                }
            }
        return totalBytes to fileCount
    }

    fun inspectCacheDirectories(
        cacheRootDir: File,
        thumbnailCacheDir: File,
        decodeScratchDir: File,
        databaseFiles: List<File> = emptyList(),
        lastCleanedMillis: Long = 0L,
        restoreCacheDir: File? = null
    ): StorageCacheReport {
        val (thumbBytes, thumbCount) = measureDirectory(thumbnailCacheDir)
        val (scratchBytes, scratchCount) = measureDirectory(decodeScratchDir)
        val (restoreBytes, restoreCount) = if (restoreCacheDir != null) {
            measureDirectory(restoreCacheDir)
        } else {
            0L to 0
        }
        val excluded = buildSet {
            add(thumbnailCacheDir)
            add(decodeScratchDir)
            if (restoreCacheDir != null) add(restoreCacheDir)
        }
        val (orphanBytes, orphanCount) = measureOrphanedRootTempFiles(
            cacheRootDir = cacheRootDir,
            excludedSubdirs = excluded
        )
        val dbBytes = databaseFiles
            .distinctBy { file -> runCatching { file.canonicalPath }.getOrElse { file.absolutePath } }
            .filter { it.exists() && it.isFile }
            .sumOf { it.length().coerceAtLeast(0L) }

        return StorageCacheReport(
            thumbnailCacheBytes = thumbBytes,
            thumbnailFileCount = thumbCount,
            decodeScratchBytes = scratchBytes + restoreBytes,
            decodeScratchFileCount = scratchCount + restoreCount,
            orphanedTempBytes = orphanBytes,
            orphanedTempFileCount = orphanCount,
            databaseBytes = dbBytes,
            lastCleanedMillis = lastCleanedMillis
        )
    }

    fun measureOrphanedRootTempFiles(
        cacheRootDir: File,
        excludedSubdirs: Set<File>
    ): Pair<Long, Int> {
        if (!cacheRootDir.exists() || !cacheRootDir.isDirectory) return 0L to 0
        val excludedPaths = excludedSubdirs.mapNotNull {
            runCatching { it.canonicalFile.path }.getOrNull()
        }.toSet()

        var bytes = 0L
        var count = 0
        cacheRootDir.listFiles()?.forEach { child ->
            val childCanon = runCatching { child.canonicalFile.path }.getOrNull()
            if (childCanon != null && childCanon in excludedPaths) return@forEach
            if (isProtectedPath(child)) return@forEach
            if (child.isFile && isSafeOrphanedTempFileName(child.name)) {
                bytes += child.length().coerceAtLeast(0L)
                count++
            }
        }
        return bytes to count
    }

    fun cleanChildrenSafely(
        targetDir: File,
        allowedRootDir: File
    ): Pair<Int, Int> {
        if (!targetDir.exists() || !targetDir.isDirectory) return 0 to 0
        if (!isInsideAllowedRoot(targetDir, allowedRootDir)) return 0 to 1
        if (isProtectedPath(targetDir)) return 0 to 1

        var removed = 0
        var skipped = 0
        targetDir.listFiles()?.forEach { child ->
            if (!isInsideAllowedRoot(child, allowedRootDir) || isProtectedPath(child)) {
                skipped++
            } else if (child.isDirectory) {
                val (subRemoved, subSkipped) = cleanChildrenSafely(child, allowedRootDir)
                removed += subRemoved
                skipped += subSkipped
                if (child.listFiles().isNullOrEmpty()) {
                    runCatching { child.delete() }
                }
            } else if (child.isFile) {
                if (runCatching { child.delete() }.getOrDefault(false)) {
                    removed++
                }
            }
        }
        return removed to skipped
    }

    fun cleanOrphanedRootTempFiles(
        cacheRootDir: File,
        excludedSubdirs: Set<File>,
        minAgeMillis: Long = 0L,
        nowMillis: Long = System.currentTimeMillis()
    ): Pair<Int, Int> {
        if (!cacheRootDir.exists() || !cacheRootDir.isDirectory) return 0 to 0
        val excludedPaths = excludedSubdirs.mapNotNull {
            runCatching { it.canonicalFile.path }.getOrNull()
        }.toSet()

        var removed = 0
        var skipped = 0
        cacheRootDir.listFiles()?.forEach { child ->
            val childCanon = runCatching { child.canonicalFile.path }.getOrNull()
            if (childCanon != null && childCanon in excludedPaths) return@forEach
            if (!isInsideAllowedRoot(child, cacheRootDir) || isProtectedPath(child)) {
                skipped++
                return@forEach
            }
            if (child.isFile && isSafeOrphanedTempFileName(child.name)) {
                val ageMs = (nowMillis - child.lastModified()).coerceAtLeast(0L)
                if (minAgeMillis <= 0L || ageMs >= minAgeMillis) {
                    if (runCatching { child.delete() }.getOrDefault(false)) {
                        removed++
                    }
                }
            }
        }
        return removed to skipped
    }
}
