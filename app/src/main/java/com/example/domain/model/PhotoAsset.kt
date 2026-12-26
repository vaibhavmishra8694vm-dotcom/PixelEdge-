package com.example.domain.model

import com.example.core.common.AppConstants

data class PhotoAsset(
    val id: Long,
    val uriString: String,
    val displayName: String,
    val mimeType: String,
    val format: ImageFormat,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val dateModifiedSeconds: Long,
    val dateTakenMillis: Long?,
    val bucketId: String,
    val bucketDisplayName: String,
    val relativePath: String?,
    val cameraModel: String? = null,
    val dateAddedSeconds: Long = dateModifiedSeconds
) {
    val isRaw: Boolean get() = format.isRaw
    val megapixels: Double
        get() = if (width > 0 && height > 0) (width.toLong() * height.toLong()) / 1_000_000.0 else 0.0
}

data class AlbumFolder(
    val id: String,
    val name: String,
    val count: Int,
    val isVirtual: Boolean = false
)

enum class GallerySortOrder(val key: String) {
    DATE_MODIFIED_DESC("date_desc"),
    DATE_MODIFIED_ASC("date_asc"),
    SIZE_DESC("size_desc"),
    SIZE_ASC("size_asc"),
    NAME_ASC("name_asc"),
    NAME_DESC("name_desc"),
    RATING_DESC("rating_desc"),
    RATING_ASC("rating_asc");

    companion object {
        fun fromKey(key: String?): GallerySortOrder =
            entries.firstOrNull { it.key == key } ?: DATE_MODIFIED_DESC
    }
}

data class ExifSummary(
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val format: ImageFormat,
    val colorSpaceName: String?,
    val cameraMake: String?,
    val cameraModel: String?,
    val iso: String?,
    val shutterSpeed: String?,
    val aperture: String?,
    val focalLength: String?,
    val dateTimeOriginal: String?,
    val filePath: String?,
    val orientationDegrees: Int = 0,
    val lensModel: String? = null,
    val bitDepthLabel: String? = null,
    val rawPipelineLabel: String? = null
) {
    val cameraFullName: String?
        get() = listOfNotNull(
            cameraMake?.trim()?.takeIf { it.isNotEmpty() },
            cameraModel?.trim()?.takeIf { it.isNotEmpty() }
        ).distinct().joinToString(" ").ifEmpty { null }
}

enum class AppThemeMode(val key: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromKey(key: String?): AppThemeMode =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

data class AppSettings(
    val defaultSortOrder: GallerySortOrder = GallerySortOrder.DATE_MODIFIED_DESC,
    val gridColumns: Int = AppConstants.DEFAULT_GRID_COLUMNS,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val gestureHintUseCount: Int = 0,
    val showGridBadges: Boolean = true,
    val hideRejectedPhotos: Boolean = false,
    val languageTag: String = "",
    val welcomeSeen: Boolean = false
)

enum class MediaPermissionState {
    GRANTED_FULL,
    GRANTED_PARTIAL,
    DENIED,
    PERMANENTLY_DENIED
}

data class ProjectDraft(
    val id: Long = 0L,
    val photoUri: String,
    val displayName: String,
    val formatName: String,
    val width: Int,
    val height: Int,
    val graphJson: String,
    val updatedAtMillis: Long
)

enum class GalleryLibraryFilter(val key: String) {
    ALL("all"),
    FAVORITES("favorites"),
    EDITED_PXE("edited_pxe");

    companion object {
        fun fromKey(key: String?): GalleryLibraryFilter =
            entries.firstOrNull { it.key == key } ?: ALL
    }
}

data class PhotoLibraryLinkInfo(
    val photoUri: String,
    val isFavorite: Boolean = false,
    val hasPxeDraft: Boolean = false,
    val draftUpdatedAtMillis: Long = 0L,
    val activeNodeCount: Int = 0,
    val editedNodeCount: Int = 0,
    val activeLookName: String? = null,
    val snapshotCount: Int = 0
) {
    val hasProjectLink: Boolean
        get() = hasPxeDraft || snapshotCount > 0
}

data class PxeProjectSummary(
    val draft: ProjectDraft,
    val snapshotCount: Int,
    val isFavorite: Boolean,
    val activeNodeCount: Int,
    val editedNodeCount: Int,
    val activeLookName: String?,
    val isInDeviceLibrary: Boolean
)
