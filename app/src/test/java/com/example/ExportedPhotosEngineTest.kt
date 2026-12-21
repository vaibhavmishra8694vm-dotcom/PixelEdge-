package com.example

import com.example.core.imaging.BatchExportItemStatus
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportMetadataMode
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.ui.exports.ExportedPhotosEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportedPhotosEngineTest {

    private fun photo(
        id: Long,
        name: String,
        relPath: String,
        dateAdded: Long = 1_700_000_000L + id,
        format: ImageFormat = ImageFormat.JPEG
    ) = PhotoAsset(
        id = id,
        uriString = "content://media/external/images/media/$id",
        displayName = name,
        mimeType = format.canonicalMimeType ?: "image/jpeg",
        format = format,
        sizeBytes = 2_048_000L,
        width = 4000,
        height = 3000,
        dateModifiedSeconds = dateAdded,
        dateTakenMillis = dateAdded * 1000L,
        bucketId = "exp",
        bucketDisplayName = "PixelEdge",
        relativePath = relPath,
        dateAddedSeconds = dateAdded
    )

    private fun historyRecord(
        id: Long,
        outputUri: String,
        outputName: String,
        subfolder: String = "PixelEdge",
        sourceUri: String = "content://media/external/images/media/900",
        presetId: String = "archival_high_quality",
        createdAt: Long = 1_700_000_500_000L + id
    ) = ExportHistoryRecord(
        id = id,
        batchId = "batch_$id",
        sourceUri = sourceUri,
        sourceDisplayName = "SRC_$id.dng",
        outputUri = outputUri,
        outputDisplayName = outputName,
        presetId = presetId,
        format = ExportFormat.PNG,
        metadataMode = ExportMetadataMode.PRESERVE_ESSENTIAL,
        outputWidth = 4000,
        outputHeight = 3000,
        fileSizeBytes = 5_000_000L,
        status = BatchExportItemStatus.SUCCEEDED,
        errorMessage = null,
        outputSubfolder = subfolder,
        createdAtMillis = createdAt
    )

    @Test
    fun folderPrefixBuilderIncludesPresetsAndCustomHistoryFoldersAndSkipsSaf() {
        val prefixes = ExportedPhotosEngine.buildExportFolderPrefixes(
            historyRecords = listOf(
                historyRecord(1, "content://1", "a.png", subfolder = "PixelEdge/ClientA"),
                historyRecord(2, "content://2", "b.png", subfolder = "SAF Document"),
                historyRecord(3, "content://3", "c.png", subfolder = "Pictures/PixelEdge/Print")
            )
        )

        assertTrue(prefixes.contains("Pictures/PixelEdge/"))
        assertTrue(prefixes.contains("Pictures/PixelEdge/Exports/"))
        assertTrue(prefixes.contains("Pictures/PixelEdge/Social/"))
        assertTrue(prefixes.contains("Pictures/PixelEdge/Archival/"))
        assertTrue(prefixes.contains("Pictures/PixelEdge/ClientA/"))
        assertTrue(prefixes.contains("Pictures/PixelEdge/Print/"))
        assertFalse(prefixes.any { it.contains("SAF", ignoreCase = true) })
    }

    @Test
    fun isInExportFoldersMatchesRelativeAndLegacyAbsolutePaths() {
        val prefixes = listOf("Pictures/PixelEdge/", "Pictures/PixelEdge/Social/")
        assertTrue(ExportedPhotosEngine.isInExportFolders("Pictures/PixelEdge/", prefixes))
        assertTrue(ExportedPhotosEngine.isInExportFolders("Pictures/PixelEdge/Social/", prefixes))
        assertTrue(ExportedPhotosEngine.isInExportFolders("Pictures/PixelEdge/Subfolder/", prefixes))
        assertTrue(
            ExportedPhotosEngine.isInExportFolders(
                "/storage/emulated/0/Pictures/PixelEdge/export_01.jpg",
                prefixes
            )
        )
        assertFalse(ExportedPhotosEngine.isInExportFolders("DCIM/Camera/", prefixes))
        assertFalse(ExportedPhotosEngine.isInExportFolders("Pictures/OtherApp/", prefixes))
    }

    @Test
    fun mergeWithHistoryAttachesMetadataAndStillListsMediaWithoutHistory() {
        val withHistory = photo(1, "PXE_001.png", "Pictures/PixelEdge/", dateAdded = 100L)
        val withoutHistory = photo(2, "PXE_002.jpg", "Pictures/PixelEdge/", dateAdded = 200L)
        val rec = historyRecord(
            id = 10,
            outputUri = withHistory.uriString,
            outputName = withHistory.displayName,
            sourceUri = "content://media/external/images/media/50",
            presetId = "social_share",
            createdAt = 500_000L
        )

        val merged = ExportedPhotosEngine.mergeMediaWithHistory(
            mediaPhotos = listOf(withHistory, withoutHistory),
            historyRecords = listOf(rec),
            existingDraftUris = setOf("content://media/external/images/media/50"),
            existingLibraryUris = emptySet(),
            includeMissingHistoryEntries = false
        )

        assertEquals(2, merged.size)
        val first = merged.first { it.uriString == withHistory.uriString }
        val second = merged.first { it.uriString == withoutHistory.uriString }

        assertTrue(first.hasHistoryMetadata)
        assertEquals("social_share", first.presetId)
        assertEquals("PNG", first.formatLabel)
        assertTrue(first.canReeditOriginal)
        assertFalse(first.isFileMissing)

        // Photo without history (e.g., after app data clear/reinstall) is still shown.
        assertFalse(second.hasHistoryMetadata)
        assertFalse(second.canReeditOriginal)
        assertEquals("JPEG", second.formatLabel)
        assertFalse(second.isFileMissing)
    }

    @Test
    fun missingHistoryEntriesMarkedMissingWhenEnabledAndHiddenByDefault() {
        val missingRec = historyRecord(
            id = 99,
            outputUri = "content://media/external/images/media/999",
            outputName = "DELETED.png",
            subfolder = "PixelEdge"
        )

        val hidden = ExportedPhotosEngine.mergeMediaWithHistory(
            mediaPhotos = emptyList(),
            historyRecords = listOf(missingRec),
            existingDraftUris = emptySet(),
            existingLibraryUris = emptySet(),
            includeMissingHistoryEntries = false
        )
        assertTrue(hidden.isEmpty())

        val shown = ExportedPhotosEngine.mergeMediaWithHistory(
            mediaPhotos = emptyList(),
            historyRecords = listOf(missingRec),
            existingDraftUris = emptySet(),
            existingLibraryUris = emptySet(),
            includeMissingHistoryEntries = true
        )
        assertEquals(1, shown.size)
        assertTrue(shown.first().isFileMissing)
    }
}
