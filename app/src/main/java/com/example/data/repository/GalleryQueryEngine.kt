package com.example.data.repository

import com.example.core.common.AppConstants
import com.example.domain.model.AlbumFolder
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.PhotoAsset
import java.util.Locale

object GalleryQueryEngine {

    fun buildAlbumFolders(
        photos: List<PhotoAsset>,
        allLabel: String = "All Photos",
        cameraLabel: String = "Camera",
        rawLabel: String = "RAW / DNG"
    ): List<AlbumFolder> {
        val cameraCount = photos.count { isCameraPhoto(it) }
        val rawCount = photos.count { it.isRaw }

        val dynamicFolders = photos
            .groupBy { it.bucketId }
            .map { (bucketId, items) ->
                AlbumFolder(
                    id = bucketId,
                    name = items.first().bucketDisplayName,
                    count = items.size,
                    isVirtual = false
                )
            }
            .filterNot { it.name.equals(cameraLabel, ignoreCase = true) }
            .sortedWith(
                compareByDescending<AlbumFolder> { it.count }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )

        return buildList {
            add(AlbumFolder(AppConstants.ALBUM_ALL_ID, allLabel, photos.size, isVirtual = true))
            add(AlbumFolder(AppConstants.ALBUM_CAMERA_ID, cameraLabel, cameraCount, isVirtual = true))
            add(AlbumFolder(AppConstants.ALBUM_RAW_ID, rawLabel, rawCount, isVirtual = true))
            addAll(dynamicFolders)
        }
    }

    fun filterAndSort(
        photos: List<PhotoAsset>,
        selectedAlbumId: String,
        searchQuery: String,
        sortOrder: GallerySortOrder,
        cameraModelCache: Map<String, String> = emptyMap()
    ): List<PhotoAsset> {
        val albumFiltered = when (selectedAlbumId) {
            AppConstants.ALBUM_ALL_ID -> photos
            AppConstants.ALBUM_CAMERA_ID -> photos.filter { isCameraPhoto(it) }
            AppConstants.ALBUM_RAW_ID -> photos.filter { it.isRaw }
            else -> photos.filter { it.bucketId == selectedAlbumId }
        }

        val trimmedQuery = searchQuery.trim()
        val searchFiltered = if (trimmedQuery.isEmpty()) {
            albumFiltered
        } else {
            val needle = trimmedQuery.lowercase(Locale.ROOT)
            albumFiltered.filter { photo ->
                val resolvedModel = photo.cameraModel ?: cameraModelCache[photo.uriString]
                photo.displayName.lowercase(Locale.ROOT).contains(needle) ||
                    photo.format.displayLabel.lowercase(Locale.ROOT).contains(needle) ||
                    (photo.format.badgeLabel?.lowercase(Locale.ROOT)?.contains(needle) == true) ||
                    (resolvedModel?.lowercase(Locale.ROOT)?.contains(needle) == true)
            }
        }

        return sortPhotos(searchFiltered, sortOrder)
    }

    fun sortPhotos(
        photos: List<PhotoAsset>,
        sortOrder: GallerySortOrder
    ): List<PhotoAsset> = when (sortOrder) {
        GallerySortOrder.DATE_MODIFIED_DESC -> photos.sortedWith(
            compareByDescending<PhotoAsset> { it.dateModifiedSeconds }
                .thenByDescending { it.id }
        )
        GallerySortOrder.DATE_MODIFIED_ASC -> photos.sortedWith(
            compareBy<PhotoAsset> { it.dateModifiedSeconds }
                .thenBy { it.id }
        )
        GallerySortOrder.SIZE_DESC -> photos.sortedWith(
            compareByDescending<PhotoAsset> { it.sizeBytes }
                .thenByDescending { it.dateModifiedSeconds }
        )
        GallerySortOrder.SIZE_ASC -> photos.sortedWith(
            compareBy<PhotoAsset> { it.sizeBytes }
                .thenByDescending { it.dateModifiedSeconds }
        )
        GallerySortOrder.NAME_ASC -> photos.sortedWith(
            compareBy<PhotoAsset> { it.displayName.lowercase(Locale.ROOT) }
                .thenByDescending { it.dateModifiedSeconds }
        )
        GallerySortOrder.NAME_DESC -> photos.sortedWith(
            compareByDescending<PhotoAsset> { it.displayName.lowercase(Locale.ROOT) }
                .thenByDescending { it.dateModifiedSeconds }
        )
    }

    fun isCameraPhoto(photo: PhotoAsset): Boolean {
        val bucketMatch = photo.bucketDisplayName.equals("Camera", ignoreCase = true)
        val pathMatch = photo.relativePath?.contains("DCIM/Camera", ignoreCase = true) == true
        return bucketMatch || pathMatch
    }
}
