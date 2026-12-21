package com.example.ui.exports

import com.example.core.imaging.BatchExportItemStatus
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportNamingConfig
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset

/**
 * Merged view model item for an exported photo shown in the PixelEdge tab and viewer.
 */
data class ExportedPhotoItem(
    val uriString: String,
    val id: Long,
    val displayName: String,
    val folderPath: String,
    val formatLabel: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val timestampMillis: Long,
    val presetId: String?,
    val sourceUri: String?,
    val sourceDisplayName: String?,
    val canReeditOriginal: Boolean,
    val isFileMissing: Boolean,
    val hasHistoryMetadata: Boolean
)

/**
 * Pure Kotlin engine for matching exported MediaStore folders, merging with Room
 * export history, and handling missing files gracefully.
 */
object ExportedPhotosEngine {

    private const val SAF_FOLDER_SENTINEL = "saf document"
    private const val BASE_PICTURES_PREFIX = "Pictures/"

    /**
     * Builds normalized relative folder prefixes under Pictures/ from built-in presets
     * plus any custom output subfolders recorded in export_history.
     */
    fun buildExportFolderPrefixes(
        historyRecords: List<ExportHistoryRecord>,
        presetSubfolders: List<String> = ExportNamingConfig.SUBFOLDER_PRESETS
    ): List<String> {
        val normalized = linkedSetOf<String>()
        val rawFolders = buildList {
            add("PixelEdge")
            addAll(presetSubfolders)
            historyRecords.forEach { rec ->
                if (rec.outputSubfolder.isNotBlank()) {
                    add(rec.outputSubfolder)
                }
            }
        }
        for (raw in rawFolders) {
            val clean = normalizeSubfolder(raw) ?: continue
            val prefix = if (clean.startsWith("Pictures/", ignoreCase = true)) {
                clean
            } else {
                "$BASE_PICTURES_PREFIX$clean"
            }
            normalized.add(prefix.trimEnd('/') + "/")
        }
        return normalized.toList()
    }

    fun normalizeSubfolder(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val collapsed = raw
            .replace('\\', '/')
            .trim()
            .trim('/')
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("/")
        if (collapsed.isEmpty()) return null
        if (collapsed.equals(SAF_FOLDER_SENTINEL, ignoreCase = true)) return null
        return collapsed
    }

    fun isInExportFolders(
        relativePathOrFilePath: String?,
        folderPrefixes: List<String>
    ): Boolean {
        if (relativePathOrFilePath.isNullOrBlank() || folderPrefixes.isEmpty()) return false
        val normalized = relativePathOrFilePath.replace('\\', '/').trim()
        val lower = normalized.lowercase()
        return folderPrefixes.any { prefix ->
            val pLower = prefix.replace('\\', '/').trim('/').lowercase()
            // Match either RELATIVE_PATH ("Pictures/PixelEdge/") or legacy absolute DATA path ("/storage/.../Pictures/PixelEdge/IMG.jpg")
            lower == pLower ||
                lower.startsWith("$pLower/") ||
                lower.contains("/$pLower/") ||
                lower.endsWith("/$pLower")
        }
    }

    fun mergeMediaWithHistory(
        mediaPhotos: List<PhotoAsset>,
        historyRecords: List<ExportHistoryRecord>,
        existingDraftUris: Set<String>,
        existingLibraryUris: Set<String>,
        includeMissingHistoryEntries: Boolean = false
    ): List<ExportedPhotoItem> {
        val historyByUri = LinkedHashMap<String, ExportHistoryRecord>()
        val historyByName = LinkedHashMap<String, ExportHistoryRecord>()

        val sortedHistory = historyRecords
            .filter { !it.outputUri.isNullOrBlank() && it.status == BatchExportItemStatus.SUCCEEDED }
            .sortedByDescending { it.createdAtMillis }

        for (rec in sortedHistory) {
            val outUri = rec.outputUri ?: continue
            historyByUri.putIfAbsent(outUri, rec)
            val key = rec.outputDisplayName.trim().lowercase()
            if (key.isNotEmpty()) {
                historyByName.putIfAbsent(key, rec)
            }
        }

        val matchedHistoryUris = HashSet<String>()
        val merged = ArrayList<ExportedPhotoItem>(mediaPhotos.size + 4)

        for (photo in mediaPhotos) {
            val history = historyByUri[photo.uriString]
                ?: historyByName[photo.displayName.trim().lowercase()]
            val matchedUri = history?.outputUri
            if (matchedUri != null) {
                matchedHistoryUris.add(matchedUri)
            }
            val sourceUri = history?.sourceUri?.takeIf { it.isNotBlank() }
            val canReedit = sourceUri != null &&
                (sourceUri in existingDraftUris || sourceUri in existingLibraryUris)
            val timestampMs = history?.createdAtMillis
                ?: maxOf(
                    photo.dateTakenMillis ?: 0L,
                    photo.dateAddedSeconds * 1000L,
                    photo.dateModifiedSeconds * 1000L
                )
            val folder = normalizeSubfolder(photo.relativePath)
                ?: history?.outputSubfolder?.takeIf { it.isNotBlank() }
                ?: "Pictures/PixelEdge"
            val formatLabel = history?.format?.name
                ?: photo.format.takeIf { it != ImageFormat.UNKNOWN }?.badgeLabel
                ?: photo.format.name
            val width = if (photo.width > 0) photo.width else (history?.outputWidth ?: 0)
            val height = if (photo.height > 0) photo.height else (history?.outputHeight ?: 0)
            val sizeBytes = if (photo.sizeBytes > 0L) photo.sizeBytes else (history?.fileSizeBytes ?: 0L)

            merged.add(
                ExportedPhotoItem(
                    uriString = photo.uriString,
                    id = photo.id,
                    displayName = photo.displayName,
                    folderPath = folder,
                    formatLabel = formatLabel,
                    mimeType = photo.mimeType.ifBlank { mimeTypeForFormat(formatLabel) },
                    width = width,
                    height = height,
                    sizeBytes = sizeBytes,
                    timestampMillis = timestampMs,
                    presetId = history?.presetId,
                    sourceUri = sourceUri,
                    sourceDisplayName = history?.sourceDisplayName,
                    canReeditOriginal = canReedit,
                    isFileMissing = false,
                    hasHistoryMetadata = history != null
                )
            )
        }

        if (includeMissingHistoryEntries) {
            for (rec in sortedHistory) {
                val outUri = rec.outputUri ?: continue
                if (outUri in matchedHistoryUris) continue
                // Skip SAF documents if they don't belong to PixelEdge folders
                if (rec.outputSubfolder.equals(SAF_FOLDER_SENTINEL, ignoreCase = true)) continue
                val sourceUri = rec.sourceUri.takeIf { it.isNotBlank() }
                val canReedit = sourceUri != null &&
                    (sourceUri in existingDraftUris || sourceUri in existingLibraryUris)
                merged.add(
                    ExportedPhotoItem(
                        uriString = outUri,
                        id = -(rec.id.takeIf { it > 0L } ?: (rec.createdAtMillis and 0x7FFFFFFF)),
                        displayName = rec.outputDisplayName.ifBlank { "Exported photo" },
                        folderPath = rec.outputSubfolder.ifBlank { "Pictures/PixelEdge" },
                        formatLabel = rec.format.name,
                        mimeType = mimeTypeForFormat(rec.format.name),
                        width = rec.outputWidth,
                        height = rec.outputHeight,
                        sizeBytes = rec.fileSizeBytes,
                        timestampMillis = rec.createdAtMillis,
                        presetId = rec.presetId,
                        sourceUri = sourceUri,
                        sourceDisplayName = rec.sourceDisplayName,
                        canReeditOriginal = canReedit,
                        isFileMissing = true,
                        hasHistoryMetadata = true
                    )
                )
            }
        }

        return merged.sortedByDescending { it.timestampMillis }
    }

    private fun mimeTypeForFormat(formatName: String): String = when (formatName.uppercase()) {
        "PNG" -> "image/png"
        "WEBP", "WEBP_LOSSLESS", "WEBP_LOSSY" -> "image/webp"
        "HEIF", "HEIC" -> "image/heif"
        "AVIF" -> "image/avif"
        "TIFF", "TIFF_16" -> "image/tiff"
        "DNG" -> "image/x-adobe-dng"
        else -> "image/jpeg"
    }
}
