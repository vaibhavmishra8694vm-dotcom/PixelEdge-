package com.example.data.repository

import com.example.core.common.AppConstants
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.PxeIntegrityEngine
import com.example.domain.model.AdvancedGalleryFilters
import com.example.domain.model.AlbumFolder
import com.example.domain.model.GalleryLibraryFilter
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PhotoColorLabel
import com.example.domain.model.PhotoFlag
import com.example.domain.model.PhotoLibraryLinkInfo
import com.example.domain.model.PhotoMetadata
import com.example.domain.model.ProjectDraft
import com.example.domain.model.PxeProjectSummary
import com.example.domain.model.UserAlbum
import com.example.domain.model.UserAlbumSummary
import java.util.Locale

data class GalleryLibraryCounts(
    val allCount: Int = 0,
    val favoritesCount: Int = 0,
    val editedCount: Int = 0,
    val projectsCount: Int = 0
)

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
        cameraModelCache: Map<String, String> = emptyMap(),
        libraryFilter: GalleryLibraryFilter = GalleryLibraryFilter.ALL,
        favoriteUris: Set<String> = emptySet(),
        projectLinkedUris: Set<String> = emptySet(),
        metadataByUri: Map<String, PhotoMetadata> = emptyMap(),
        advancedFilters: AdvancedGalleryFilters = AdvancedGalleryFilters(),
        albumPhotoUrisById: Map<String, Set<String>> = emptyMap(),
        hideRejectedInAll: Boolean = false
    ): List<PhotoAsset> {
        val trimmedQuery = searchQuery.trim()
        val hasQuery = trimmedQuery.isNotEmpty()
        val filtered = ArrayList<PhotoAsset>(photos.size)
        val requiredAlbumUris = advancedFilters.userAlbumId?.let { albumPhotoUrisById[it] ?: emptySet() }

        for (i in 0 until photos.size) {
            val photo = photos[i]
            val matchesAlbum = when (selectedAlbumId) {
                AppConstants.ALBUM_ALL_ID -> true
                AppConstants.ALBUM_CAMERA_ID -> isCameraPhoto(photo)
                AppConstants.ALBUM_RAW_ID -> photo.isRaw
                else -> photo.bucketId == selectedAlbumId
            }
            if (!matchesAlbum) continue

            val matchesLibraryFilter = when (libraryFilter) {
                GalleryLibraryFilter.ALL -> true
                GalleryLibraryFilter.FAVORITES -> photo.uriString in favoriteUris
                GalleryLibraryFilter.EDITED_PXE -> photo.uriString in projectLinkedUris
            }
            if (!matchesLibraryFilter) continue

            val meta = metadataByUri[photo.uriString]
            val starRating = meta?.starRating ?: 0
            val flag = meta?.flag ?: PhotoFlag.NONE
            val color = meta?.colorLabel ?: PhotoColorLabel.NONE

            // Hide rejected photos from main "All" view only when setting is ON and not explicitly filtering Rejects
            if (hideRejectedInAll &&
                selectedAlbumId == AppConstants.ALBUM_ALL_ID &&
                libraryFilter == GalleryLibraryFilter.ALL &&
                advancedFilters.flagFilter != PhotoFlag.REJECT &&
                advancedFilters.userAlbumId == null &&
                flag == PhotoFlag.REJECT
            ) continue

            val minRating = advancedFilters.minRating
            if (minRating != null && starRating < minRating) continue

            val reqFlag = advancedFilters.flagFilter
            if (reqFlag != null && reqFlag != PhotoFlag.NONE && flag != reqFlag) continue

            val reqColor = advancedFilters.colorLabelFilter
            if (reqColor != null && reqColor != PhotoColorLabel.NONE && color != reqColor) continue

            if (requiredAlbumUris != null && photo.uriString !in requiredAlbumUris) continue

            if (hasQuery) {
                val resolvedModel = photo.cameraModel ?: cameraModelCache[photo.uriString]
                val matchesQuery = photo.displayName.contains(trimmedQuery, ignoreCase = true) ||
                    photo.format.displayLabel.contains(trimmedQuery, ignoreCase = true) ||
                    (photo.format.badgeLabel?.contains(trimmedQuery, ignoreCase = true) == true) ||
                    (resolvedModel?.contains(trimmedQuery, ignoreCase = true) == true)
                if (!matchesQuery) continue
            }

            filtered.add(photo)
        }

        return sortPhotos(filtered, sortOrder, metadataByUri)
    }

    fun buildUserAlbumSummaries(
        albums: List<UserAlbum>,
        albumPhotoUrisById: Map<String, Set<String>>,
        libraryUris: Set<String>
    ): List<UserAlbumSummary> = albums.map { album ->
        val memberUris = albumPhotoUrisById[album.albumId]
            ?.filter { it in libraryUris }
            ?.toCollection(LinkedHashSet())
            ?: linkedSetOf()
        UserAlbumSummary(
            album = album,
            photoCount = memberUris.size,
            coverPhotoUri = memberUris.firstOrNull(),
            photoUris = memberUris
        )
    }

    fun buildLibraryLinksByUri(
        drafts: List<ProjectDraft>,
        snapshotCountsByUri: Map<String, Int>,
        favoriteUris: Set<String>
    ): Map<String, PhotoLibraryLinkInfo> {
        val draftMap = drafts.associateBy { it.photoUri }
        val allUris = LinkedHashSet<String>(drafts.size + snapshotCountsByUri.size + favoriteUris.size).apply {
            addAll(draftMap.keys)
            addAll(snapshotCountsByUri.keys)
            addAll(favoriteUris)
        }
        val result = LinkedHashMap<String, PhotoLibraryLinkInfo>(allUris.size)
        for (uri in allUris) {
            val draft = draftMap[uri]
            val decoded = draft?.graphJson?.let { raw ->
                PxeIntegrityEngine.decodeWithIntegrityRecovery(raw, uri).document?.graph
            }
            val editedNodes = decoded?.nodes?.count { it.isEnabled && hasNodeEdits(it) } ?: 0
            val activeNodes = decoded?.nodes?.count { it.isEnabled } ?: 0
            val snapCount = snapshotCountsByUri[uri] ?: 0
            result[uri] = PhotoLibraryLinkInfo(
                photoUri = uri,
                isFavorite = uri in favoriteUris,
                hasPxeDraft = draft != null,
                draftUpdatedAtMillis = draft?.updatedAtMillis ?: 0L,
                activeNodeCount = activeNodes,
                editedNodeCount = editedNodes,
                activeLookName = decoded?.activeLook?.lookName,
                snapshotCount = snapCount
            )
        }
        return result
    }

    fun buildPxeProjectSummaries(
        drafts: List<ProjectDraft>,
        linksByUri: Map<String, PhotoLibraryLinkInfo>,
        deviceLibraryUris: Set<String>,
        searchQuery: String = "",
        onlyFavorites: Boolean = false
    ): List<PxeProjectSummary> {
        val trimmed = searchQuery.trim()
        val hasQuery = trimmed.isNotEmpty()
        val summaries = ArrayList<PxeProjectSummary>(drafts.size)
        for (i in 0 until drafts.size) {
            val draft = drafts[i]
            val link = linksByUri[draft.photoUri]
            val isFav = link?.isFavorite == true
            if (onlyFavorites && !isFav) continue
            val activeLookName = link?.activeLookName
            if (hasQuery) {
                val matches = draft.displayName.contains(trimmed, ignoreCase = true) ||
                    draft.formatName.contains(trimmed, ignoreCase = true) ||
                    (activeLookName?.contains(trimmed, ignoreCase = true) == true)
                if (!matches) continue
            }
            summaries.add(
                PxeProjectSummary(
                    draft = draft,
                    snapshotCount = link?.snapshotCount ?: 0,
                    isFavorite = isFav,
                    activeNodeCount = link?.activeNodeCount ?: 0,
                    editedNodeCount = link?.editedNodeCount ?: 0,
                    activeLookName = activeLookName,
                    isInDeviceLibrary = draft.photoUri in deviceLibraryUris
                )
            )
        }
        summaries.sortByDescending { it.draft.updatedAtMillis }
        return summaries
    }

    fun computeLibraryCounts(
        photos: List<PhotoAsset>,
        favoriteUris: Set<String>,
        projectLinkedUris: Set<String>,
        totalProjectsCount: Int
    ): GalleryLibraryCounts {
        val favCount = photos.count { it.uriString in favoriteUris }
        val editedCount = photos.count { it.uriString in projectLinkedUris }
        return GalleryLibraryCounts(
            allCount = photos.size,
            favoritesCount = favCount,
            editedCount = editedCount,
            projectsCount = totalProjectsCount
        )
    }

    fun sortPhotos(
        photos: List<PhotoAsset>,
        sortOrder: GallerySortOrder,
        metadataByUri: Map<String, PhotoMetadata> = emptyMap()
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
            compareBy<PhotoAsset, String>(String.CASE_INSENSITIVE_ORDER) { it.displayName }
                .thenByDescending { it.dateModifiedSeconds }
        )
        GallerySortOrder.NAME_DESC -> photos.sortedWith(
            compareByDescending<PhotoAsset, String>(String.CASE_INSENSITIVE_ORDER) { it.displayName }
                .thenByDescending { it.dateModifiedSeconds }
        )
        GallerySortOrder.RATING_DESC -> photos.sortedWith(
            compareByDescending<PhotoAsset> { metadataByUri[it.uriString]?.starRating ?: 0 }
                .thenByDescending { it.dateModifiedSeconds }
        )
        GallerySortOrder.RATING_ASC -> photos.sortedWith(
            compareBy<PhotoAsset> { metadataByUri[it.uriString]?.starRating ?: 0 }
                .thenByDescending { it.dateModifiedSeconds }
        )
    }

    fun isCameraPhoto(photo: PhotoAsset): Boolean {
        val bucketMatch = photo.bucketDisplayName.equals("Camera", ignoreCase = true)
        val pathMatch = photo.relativePath?.contains("DCIM/Camera", ignoreCase = true) == true
        return bucketMatch || pathMatch
    }

    private val baselineNodesByKind: Map<com.example.core.graph.EditNodeKind, EditNode> by lazy {
        com.example.core.graph.EditNodeKind.entries.associateWith { kind ->
            EditGraph.defaultNodeForKind(kind, com.example.core.graph.EditNodeId("baseline_${kind.name}"))
        }
    }

    private fun hasNodeEdits(node: EditNode): Boolean {
        val baseline = baselineNodesByKind[node.kind]
            ?: EditGraph.defaultNodeForKind(node.kind, node.id)
        return node.parameters != baseline.parameters ||
            node.blendMode != baseline.blendMode ||
            kotlin.math.abs(node.clampedOpacity - 1f) > 0.001f ||
            node.hasActiveMask
    }
}
