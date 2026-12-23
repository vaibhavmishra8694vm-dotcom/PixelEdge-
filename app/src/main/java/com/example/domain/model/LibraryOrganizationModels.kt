package com.example.domain.model

/**
 * App-only pick/reject curation flag stored inside PixelEdge's Room database.
 * Never written back to MediaStore or original photo files.
 */
enum class PhotoFlag(val key: String) {
    NONE("none"),
    PICK("pick"),
    REJECT("reject");

    companion object {
        fun fromKey(key: String?): PhotoFlag =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: NONE
    }
}

/**
 * App-only color label tag stored inside PixelEdge's Room database.
 */
enum class PhotoColorLabel(val key: String) {
    NONE("none"),
    RED("red"),
    YELLOW("yellow"),
    GREEN("green"),
    BLUE("blue"),
    PURPLE("purple");

    companion object {
        fun fromKey(key: String?): PhotoColorLabel =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: NONE
    }
}

/**
 * Per-photo curation metadata keyed by the same `photoUri` string used by `favorite_photos`.
 */
data class PhotoMetadata(
    val photoUri: String,
    val starRating: Int = 0,
    val flag: PhotoFlag = PhotoFlag.NONE,
    val colorLabel: PhotoColorLabel = PhotoColorLabel.NONE,
    val updatedAtMillis: Long = 0L
) {
    val isEmpty: Boolean
        get() = starRating <= 0 && flag == PhotoFlag.NONE && colorLabel == PhotoColorLabel.NONE

    fun sanitized(): PhotoMetadata = copy(
        starRating = starRating.coerceIn(0, 5)
    )
}

/**
 * User-created app-only album collection (does not create or modify folders on disk).
 */
data class UserAlbum(
    val albumId: String,
    val name: String,
    val createdAtMillis: Long,
    val sortOrder: Int = 0
)

/**
 * Summary of a [UserAlbum] including photo count and cover thumbnail URI for the Albums screen.
 */
data class UserAlbumSummary(
    val album: UserAlbum,
    val photoCount: Int,
    val coverPhotoUri: String?,
    val photoUris: Set<String>
)

/**
 * Advanced filter state controlled by the Gallery Filters bottom sheet.
 */
data class AdvancedGalleryFilters(
    val minRating: Int? = null,
    val flagFilter: PhotoFlag? = null,
    val colorLabelFilter: PhotoColorLabel? = null,
    val userAlbumId: String? = null
) {
    val isEmpty: Boolean
        get() = minRating == null && flagFilter == null && colorLabelFilter == null && userAlbumId == null

    val activeCount: Int
        get() = (if (minRating != null) 1 else 0) +
            (if (flagFilter != null && flagFilter != PhotoFlag.NONE) 1 else 0) +
            (if (colorLabelFilter != null && colorLabelFilter != PhotoColorLabel.NONE) 1 else 0) +
            (if (userAlbumId != null) 1 else 0)
}
