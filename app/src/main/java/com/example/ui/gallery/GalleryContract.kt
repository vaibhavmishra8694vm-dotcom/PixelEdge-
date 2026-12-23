package com.example.ui.gallery

import com.example.core.common.AppConstants
import com.example.core.graph.EditClipboardPayload
import com.example.core.graph.PxeIntegrityAuditReport
import com.example.core.graph.PxeProjectHealth
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.BatchExportRecipeMode
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.StudioLookPreset
import com.example.data.repository.GalleryLibraryCounts
import com.example.ui.editor.BulkApplyProgressState
import com.example.domain.model.AdvancedGalleryFilters
import com.example.domain.model.AlbumFolder
import com.example.domain.model.ExifSummary
import com.example.domain.model.GalleryLibraryFilter
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.MediaPermissionState
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PhotoLibraryLinkInfo
import com.example.domain.model.PhotoMetadata
import com.example.domain.model.PxeProjectSummary
import com.example.domain.model.UserAlbumSummary

enum class GalleryViewMode {
    GRID,
    LIST
}

sealed interface ExifInspectorState {
    data object Hidden : ExifInspectorState
    data class Loading(val photo: PhotoAsset) : ExifInspectorState
    data class Loaded(val photo: PhotoAsset, val summary: ExifSummary) : ExifInspectorState
    data class Error(val photo: PhotoAsset, val message: String) : ExifInspectorState
}

data class GalleryUiState(
    val permissionState: MediaPermissionState = MediaPermissionState.DENIED,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val storageUnavailable: Boolean = false,
    val albums: List<AlbumFolder> = emptyList(),
    val selectedAlbumId: String = AppConstants.ALBUM_ALL_ID,
    val libraryFilter: GalleryLibraryFilter = GalleryLibraryFilter.ALL,
    val libraryCounts: GalleryLibraryCounts = GalleryLibraryCounts(),
    val favoriteUris: Set<String> = emptySet(),
    val metadataByUri: Map<String, PhotoMetadata> = emptyMap(),
    val userAlbums: List<UserAlbumSummary> = emptyList(),
    val albumPhotoUrisById: Map<String, Set<String>> = emptyMap(),
    val advancedFilters: AdvancedGalleryFilters = AdvancedGalleryFilters(),
    val showGridBadges: Boolean = true,
    val hideRejectedPhotos: Boolean = false,
    val isFiltersSheetVisible: Boolean = false,
    val isAlbumsSheetVisible: Boolean = false,
    val isAddToAlbumSheetVisible: Boolean = false,
    val albumTargetPhotoUris: Set<String> = emptySet(),
    val viewerPhotoUri: String? = null,
    val projectLinksByUri: Map<String, PhotoLibraryLinkInfo> = emptyMap(),
    val projectSummaries: List<PxeProjectSummary> = emptyList(),
    val projectHealthByUri: Map<String, PxeProjectHealth> = emptyMap(),
    val relinkCandidateByUri: Map<String, PhotoAsset> = emptyMap(),
    val integrityAuditReport: PxeIntegrityAuditReport = PxeIntegrityAuditReport(),
    val isAuditingProjects: Boolean = false,
    val isProjectsSheetVisible: Boolean = false,
    val projectSearchQuery: String = "",
    val projectOnlyFavorites: Boolean = false,
    val reclaimableCacheBytes: Long = 0L,
    val isCleaningCache: Boolean = false,
    val displayedPhotos: List<PhotoAsset> = emptyList(),
    val recentPhotos: List<PhotoAsset> = emptyList(),
    val recentDrafts: List<PxeProjectSummary> = emptyList(),
    val totalLibraryCount: Int = 0,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val sortOrder: GallerySortOrder = GallerySortOrder.DATE_MODIFIED_DESC,
    val gridColumns: Int = AppConstants.DEFAULT_GRID_COLUMNS,
    val viewMode: GalleryViewMode = GalleryViewMode.GRID,
    val savedScrollIndex: Int = 0,
    val savedScrollOffset: Int = 0,
    val exifInspector: ExifInspectorState = ExifInspectorState.Hidden,
    val isSelectionMode: Boolean = false,
    val selectedPhotoUris: Set<String> = emptySet(),
    val isBatchSheetVisible: Boolean = false,
    val isHistorySheetVisible: Boolean = false,
    val historyFilter: ExportHistoryFilter = ExportHistoryFilter.ALL,
    val hardwareSupports16Bit: Boolean = true,
    val batchRecipeMode: BatchExportRecipeMode = BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT,
    val batchRecipeLabel: String? = null,
    val activePreset: ExportPresetProfile? = ExportPresetProfile.ARCHIVAL_HIGH_QUALITY,
    val exportOptions: ExportOptions = ExportPresetProfile.ARCHIVAL_HIGH_QUALITY.toExportOptions(),
    val batchExportState: BatchExportProgressState = BatchExportProgressState(),
    val exportHistory: List<ExportHistoryRecord> = emptyList(),
    val editClipboard: EditClipboardPayload? = null,
    val customPresets: List<StudioLookPreset> = emptyList(),
    val isBulkApplyDialogVisible: Boolean = false,
    val bulkApplyProgress: BulkApplyProgressState = BulkApplyProgressState()
)

sealed interface GalleryEffect {
    data class OpenEditor(val uriString: String) : GalleryEffect
    data class ShowMessage(val message: String) : GalleryEffect
}
