package com.example.ui.gallery

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.storage.MediaPermissionHelper
import com.example.domain.model.MediaPermissionState
import com.example.ui.editor.BatchExportBottomSheet
import com.example.ui.editor.BulkApplyEditsDialog
import com.example.ui.editor.BulkApplyProgressDialog
import com.example.ui.editor.ExportHistoryDiagnosticsSheet
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    viewModel: GalleryViewModel,
    onOpenEditor: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val snackbarHostState = remember { SnackbarHostState() }
    var showSortSheet by rememberSaveable { mutableStateOf(false) }

    val requiredPermissions = remember { MediaPermissionHelper.requiredPermissionsForApi() }

    fun evaluatePermissions() {
        val rationale = requiredPermissions.any { perm ->
            activity?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, perm) } ?: false
        }
        val state = MediaPermissionHelper.checkCurrentPermissionState(
            context = context,
            hasRequestedBefore = viewModel.hasRequestedPermission,
            shouldShowRationale = rationale
        )
        viewModel.onPermissionStateEvaluated(state)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.hasRequestedPermission = true
        evaluatePermissions()
    }

    val safDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.onSafDocumentPicked(uri)
    }

    val pxeRecipeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importPxeRecipeForBatch(uri)
        }
    }

    val relinkDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.completeRelinkWithPickedUri(uri)
    }

    BackHandler(enabled = uiState.viewerPhotoUri != null) {
        viewModel.dismissQuickViewer()
    }

    BackHandler(enabled = uiState.isAlbumsSheetVisible && uiState.viewerPhotoUri == null) {
        viewModel.dismissAlbumsSheet()
    }

    BackHandler(enabled = uiState.isFiltersSheetVisible && !uiState.isAlbumsSheetVisible && uiState.viewerPhotoUri == null) {
        viewModel.dismissFiltersSheet()
    }

    BackHandler(enabled = uiState.isProjectsSheetVisible && !uiState.isFiltersSheetVisible && !uiState.isAlbumsSheetVisible && uiState.viewerPhotoUri == null) {
        viewModel.dismissProjectsSheet()
    }

    BackHandler(enabled = uiState.isHistorySheetVisible && !uiState.isProjectsSheetVisible) {
        viewModel.dismissExportHistorySheet()
    }

    BackHandler(
        enabled = uiState.isSelectionMode &&
            !uiState.batchExportState.isRunning &&
            !uiState.isHistorySheetVisible &&
            !uiState.isProjectsSheetVisible &&
            !uiState.isFiltersSheetVisible &&
            !uiState.isAlbumsSheetVisible &&
            uiState.viewerPhotoUri == null
    ) {
        viewModel.exitSelectionMode()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        evaluatePermissions()
    }

    LaunchedEffect(Unit) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                is GalleryEffect.OpenEditor -> onOpenEditor(effect.uriString)
                is GalleryEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
            }
        }
    }

    val spacing = LocalStudioSpacing.current
    var overflowExpanded by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets.statusBars,
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                            titleContentColor = MaterialTheme.colorScheme.onBackground
                        ),
                        navigationIcon = {
                            if (uiState.isSelectionMode) {
                                IconButton(
                                    onClick = viewModel::exitSelectionMode,
                                    enabled = !uiState.batchExportState.isRunning,
                                    modifier = Modifier.testTag("gallery_exit_select_mode_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.action_close)
                                    )
                                }
                            }
                        },
                        title = {
                            Text(
                                text = if (uiState.isSelectionMode) {
                                    stringResource(R.string.gallery_selected_count, uiState.selectedPhotoUris.size)
                                } else {
                                    stringResource(R.string.gallery_tab_title)
                                },
                                style = MaterialTheme.typography.headlineSmall,
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        actions = {
                            val hasMediaAccess = uiState.permissionState == MediaPermissionState.GRANTED_FULL ||
                                uiState.permissionState == MediaPermissionState.GRANTED_PARTIAL

                            if (uiState.isSelectionMode) {
                                IconButton(
                                    onClick = viewModel::selectAllDisplayed,
                                    enabled = !uiState.batchExportState.isRunning,
                                    modifier = Modifier.testTag("gallery_select_all_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SelectAll,
                                        contentDescription = stringResource(R.string.gallery_select_all)
                                    )
                                }
                                if (uiState.selectedPhotoUris.isNotEmpty()) {
                                    androidx.compose.material3.TextButton(
                                        onClick = viewModel::clearSelection,
                                        enabled = !uiState.batchExportState.isRunning,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("gallery_clear_selection_button")
                                    ) {
                                        Text(stringResource(R.string.editor_export_history_clear))
                                    }
                                }
                            } else {
                                if (hasMediaAccess) {
                                    IconButton(
                                        onClick = viewModel::toggleSelectionMode,
                                        modifier = Modifier.testTag("gallery_select_mode_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Checklist,
                                            contentDescription = stringResource(R.string.gallery_select_mode)
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.setSearchActive(!uiState.isSearchActive) },
                                        modifier = Modifier.testTag("gallery_search_toggle_button")
                                    ) {
                                        Icon(
                                            imageVector = if (uiState.isSearchActive) Icons.Rounded.Close else Icons.Rounded.Search,
                                            contentDescription = stringResource(R.string.action_search)
                                        )
                                    }
                                    IconButton(
                                        onClick = { showSortSheet = true },
                                        modifier = Modifier.testTag("gallery_sort_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.Sort,
                                            contentDescription = stringResource(R.string.action_sort)
                                        )
                                    }
                                }

                                Box {
                                    IconButton(
                                        onClick = { overflowExpanded = true },
                                        modifier = Modifier.testTag("gallery_overflow_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreVert,
                                            contentDescription = stringResource(R.string.gallery_menu_more)
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = overflowExpanded,
                                        onDismissRequest = { overflowExpanded = false }
                                    ) {
                                        if (hasMediaAccess) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        stringResource(
                                                            if (uiState.viewMode == GalleryViewMode.GRID) {
                                                                R.string.gallery_menu_view_list
                                                            } else {
                                                                R.string.gallery_menu_view_grid
                                                            }
                                                        )
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = if (uiState.viewMode == GalleryViewMode.GRID) {
                                                            Icons.AutoMirrored.Rounded.ViewList
                                                        } else {
                                                            Icons.Rounded.GridView
                                                        },
                                                        contentDescription = null
                                                    )
                                                },
                                                onClick = {
                                                    overflowExpanded = false
                                                    viewModel.toggleViewMode()
                                                },
                                                modifier = Modifier.testTag("gallery_view_mode_button")
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.gallery_menu_export_history)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.History,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                overflowExpanded = false
                                                viewModel.openExportHistorySheet()
                                            },
                                            modifier = Modifier.testTag("gallery_export_history_button")
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.gallery_menu_open_files)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.FolderOpen,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                overflowExpanded = false
                                                safDocumentLauncher.launch(arrayOf("image/*"))
                                            },
                                            modifier = Modifier.testTag("gallery_open_file_button")
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.gallery_menu_settings)) },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Outlined.Settings,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                overflowExpanded = false
                                                onOpenSettings()
                                            },
                                            modifier = Modifier.testTag("gallery_settings_button")
                                        )
                                    }
                                }
                            }
                        }
                    )
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        val hasAccess = uiState.permissionState == MediaPermissionState.GRANTED_FULL ||
                            uiState.permissionState == MediaPermissionState.GRANTED_PARTIAL

                        if (!hasAccess) {
                            PermissionEmptyState(
                                permissionState = uiState.permissionState,
                                onRequestPermission = { permissionLauncher.launch(requiredPermissions) },
                                onOpenAppSettings = {
                                    context.startActivity(MediaPermissionHelper.buildAppSettingsIntent(context))
                                },
                                onOpenSingleFile = { safDocumentLauncher.launch(arrayOf("image/*")) }
                            )
                            return@Box
                        }

            if (uiState.permissionState == MediaPermissionState.GRANTED_PARTIAL) {
                PartialAccessBanner(
                    onSelectMore = { permissionLauncher.launch(requiredPermissions) },
                    onOpenSettings = {
                        context.startActivity(MediaPermissionHelper.buildAppSettingsIntent(context))
                    }
                )
            }

            AnimatedVisibility(visible = uiState.isSearchActive) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = { viewModel.updateSearchQuery(it) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.screenEdge, vertical = spacing.xs)
                        .testTag("gallery_search_input"),
                    placeholder = {
                        Text(
                            text = stringResource(R.string.gallery_search_placeholder),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    singleLine = true,
                    leadingIcon = {
                        Icon(imageVector = Icons.Rounded.Search, contentDescription = null)
                    },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { viewModel.updateSearchQuery("") },
                                modifier = Modifier.testTag("gallery_clear_search_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.action_clear_search)
                                )
                            }
                        }
                    },
                    shape = MaterialTheme.shapes.medium,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    )
                )
            }

            if (uiState.albums.isNotEmpty()) {
                AlbumFilterRow(
                    albums = uiState.albums,
                    selectedAlbumId = uiState.selectedAlbumId,
                    onSelectAlbum = viewModel::selectAlbum
                )
            }

            GalleryLibraryFilterBar(
                selectedFilter = uiState.libraryFilter,
                counts = uiState.libraryCounts,
                onSelectFilter = viewModel::selectLibraryFilter,
                onOpenProjectsSheet = viewModel::openProjectsSheet,
                activeFilterCount = uiState.advancedFilters.activeCount,
                userAlbumsCount = uiState.userAlbums.size,
                onOpenFiltersSheet = viewModel::openFiltersSheet,
                onResetFilters = viewModel::resetAdvancedFilters,
                onOpenAlbumsSheet = viewModel::openAlbumsSheet,
                hasCopiedEdits = uiState.editClipboard != null,
                onCopiedEditsChipClick = {
                    if (uiState.isSelectionMode && uiState.selectedPhotoUris.isNotEmpty()) {
                        viewModel.openBulkApplyDialog()
                    } else if (!uiState.isSelectionMode) {
                        viewModel.toggleSelectionMode()
                    }
                }
            )

            when {
                uiState.isLoading && uiState.displayedPhotos.isEmpty() -> {
                    GallerySkeletonGrid(columns = uiState.gridColumns)
                }
                uiState.storageUnavailable -> {
                    GalleryMessageState(
                        title = stringResource(R.string.gallery_storage_unmounted),
                        subtitle = uiState.errorMessage ?: stringResource(R.string.gallery_empty_subtitle),
                        onRetry = viewModel::refreshLibrary,
                        onOpenSingleFile = { safDocumentLauncher.launch(arrayOf("image/*")) }
                    )
                }
                uiState.displayedPhotos.isEmpty() -> {
                    val isSearching = uiState.searchQuery.isNotBlank()
                    GalleryMessageState(
                        title = stringResource(
                            if (isSearching) R.string.gallery_search_empty_title
                            else R.string.gallery_empty_title
                        ),
                        subtitle = stringResource(
                            if (isSearching) R.string.gallery_search_empty_subtitle
                            else R.string.gallery_empty_subtitle
                        ),
                        onRetry = viewModel::refreshLibrary,
                        onOpenSingleFile = { safDocumentLauncher.launch(arrayOf("image/*")) }
                    )
                }
                else -> {
                    GalleryPhotoContent(
                        uiState = uiState,
                        onPhotoClick = viewModel::onPhotoClicked,
                        onPhotoLongClick = viewModel::inspectPhotoExif,
                        onToggleFavorite = viewModel::toggleFavorite,
                        onScrollChanged = viewModel::saveScrollPosition
                    )
                }
            }
        }

        if (uiState.isSelectionMode) {
            val singleSelectedMeta = if (uiState.selectedPhotoUris.size == 1) {
                uiState.metadataByUri[uiState.selectedPhotoUris.first()]
            } else {
                null
            }
            GalleryBatchSelectionBar(
                selectedCount = uiState.selectedPhotoUris.size,
                recipeLabel = uiState.batchRecipeLabel,
                onImportPxe = {
                    pxeRecipeLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
                },
                onClearRecipe = viewModel::clearBatchRecipeOverride,
                onBatchExport = viewModel::openBatchExportSheet,
                selectionRating = singleSelectedMeta?.starRating ?: 0,
                selectionFlag = singleSelectedMeta?.flag ?: com.example.domain.model.PhotoFlag.NONE,
                selectionColor = singleSelectedMeta?.colorLabel ?: com.example.domain.model.PhotoColorLabel.NONE,
                onRateSelected = { star ->
                    if (uiState.selectedPhotoUris.size == 1) {
                        viewModel.toggleStarRating(uiState.selectedPhotoUris.first(), star)
                    } else {
                        viewModel.applyRatingToSelected(star)
                    }
                },
                onFlagSelected = { flag ->
                    if (uiState.selectedPhotoUris.size == 1) {
                        viewModel.toggleFlag(uiState.selectedPhotoUris.first(), flag)
                    } else {
                        viewModel.applyFlagToSelected(flag)
                    }
                },
                onColorSelected = viewModel::applyColorLabelToSelected,
                onAddSelectedToAlbum = {
                    viewModel.openAddToAlbumSheet(uiState.selectedPhotoUris)
                },
                onBulkApply = viewModel::openBulkApplyDialog,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
    }

    if (showSortSheet) {
        SortOrderBottomSheet(
            currentSortOrder = uiState.sortOrder,
            onSelect = viewModel::updateSortOrder,
            onDismiss = { showSortSheet = false }
        )
    }

    ExifInspectorBottomSheet(
        state = uiState.exifInspector,
        onOpenInEditor = viewModel::onPhotoClicked,
        onOpenQuickViewer = { photo -> viewModel.openQuickViewer(photo.uriString) },
        onDismiss = viewModel::dismissExifInspector
    )

    GalleryFiltersBottomSheet(
        visible = uiState.isFiltersSheetVisible,
        filters = uiState.advancedFilters,
        sortOrder = uiState.sortOrder,
        userAlbums = uiState.userAlbums,
        onUpdateFilters = viewModel::updateAdvancedFilters,
        onResetFilters = viewModel::resetAdvancedFilters,
        onSelectSortOrder = viewModel::updateSortOrder,
        onOpenAlbumsSheet = viewModel::openAlbumsSheet,
        onDismiss = viewModel::dismissFiltersSheet
    )

    GalleryAlbumsSheet(
        visible = uiState.isAlbumsSheetVisible,
        albums = uiState.userAlbums,
        onCreateAlbum = { name -> viewModel.createAlbum(name) },
        onRenameAlbum = viewModel::renameAlbum,
        onDeleteAlbum = viewModel::deleteAlbum,
        onOpenAlbum = viewModel::openAlbumFilter,
        onDismiss = viewModel::dismissAlbumsSheet
    )

    AddToAlbumDialog(
        visible = uiState.isAddToAlbumSheetVisible,
        targetPhotoUris = uiState.albumTargetPhotoUris,
        albums = uiState.userAlbums,
        onCreateAlbumWithPhotos = { name, uris -> viewModel.createAlbum(name, uris) },
        onAddPhotos = viewModel::addPhotosToAlbum,
        onRemovePhotos = viewModel::removePhotosFromAlbum,
        onDismiss = viewModel::dismissAddToAlbumSheet
    )

    val viewerPhoto = uiState.viewerPhotoUri?.let { uri ->
        uiState.displayedPhotos.firstOrNull { it.uriString == uri }
            ?: uiState.recentPhotos.firstOrNull { it.uriString == uri }
    }
    GalleryQuickViewerOverlay(
        photo = viewerPhoto,
        metadata = viewerPhoto?.let { uiState.metadataByUri[it.uriString] },
        onTapStar = { star -> viewerPhoto?.let { viewModel.toggleStarRating(it.uriString, star) } },
        onTapFlag = { flag -> viewerPhoto?.let { viewModel.toggleFlag(it.uriString, flag) } },
        onTapColor = { color -> viewerPhoto?.let { viewModel.setColorLabel(listOf(it.uriString), color) } },
        onAddToAlbum = { viewerPhoto?.let { viewModel.openAddToAlbumSheet(listOf(it.uriString)) } },
        onOpenEditor = { photo -> onOpenEditor(photo.uriString) },
        onDismiss = viewModel::dismissQuickViewer
    )

    val queuedBatchItems = remember(uiState.isBatchSheetVisible, uiState.selectedPhotoUris, uiState.batchRecipeMode, uiState.batchRecipeLabel) {
        if (uiState.isBatchSheetVisible) viewModel.resolvedQueuedBatchItems() else emptyList()
    }
    BatchExportBottomSheet(
        visible = uiState.isBatchSheetVisible,
        queuedItems = queuedBatchItems,
        hardwareSupports16Bit = uiState.hardwareSupports16Bit,
        activePreset = uiState.activePreset,
        options = uiState.exportOptions,
        batchState = uiState.batchExportState,
        exportHistory = uiState.exportHistory,
        showRecipeSourceControls = true,
        batchRecipeMode = uiState.batchRecipeMode,
        batchRecipeLabel = uiState.batchRecipeLabel,
        onSelectPreset = viewModel::selectExportPreset,
        onUpdateOptions = viewModel::updateExportOptions,
        onSelectRecipeMode = viewModel::setBatchRecipeMode,
        onPickPxeRecipe = {
            pxeRecipeLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
        },
        onStartBatch = viewModel::startBatchExport,
        onCancelBatch = viewModel::cancelBatchExport,
        onClearHistory = viewModel::clearExportHistory,
        onOpenDiagnostics = viewModel::openExportHistorySheet,
        onDismiss = viewModel::dismissBatchExportSheet
    )

    ExportHistoryDiagnosticsSheet(
        visible = uiState.isHistorySheetVisible,
        history = uiState.exportHistory,
        selectedFilter = uiState.historyFilter,
        onSelectFilter = viewModel::selectHistoryFilter,
        onDeleteEntry = viewModel::deleteExportHistoryEntry,
        onClearAll = viewModel::clearExportHistory,
        onDismiss = viewModel::dismissExportHistorySheet
    )

    GalleryPxeProjectsBottomSheet(
        visible = uiState.isProjectsSheetVisible,
        projects = uiState.projectSummaries,
        projectHealthByUri = uiState.projectHealthByUri,
        relinkCandidateByUri = uiState.relinkCandidateByUri,
        integrityAuditReport = uiState.integrityAuditReport,
        isAuditingProjects = uiState.isAuditingProjects,
        searchQuery = uiState.projectSearchQuery,
        onlyFavorites = uiState.projectOnlyFavorites,
        reclaimableCacheBytes = uiState.reclaimableCacheBytes,
        isCleaningCache = uiState.isCleaningCache,
        onSearchQueryChanged = viewModel::updateProjectSearchQuery,
        onToggleOnlyFavorites = viewModel::toggleProjectOnlyFavorites,
        onVerifyIntegrity = { viewModel.verifyAndRepairProjects(silent = false) },
        onCleanTempCache = viewModel::cleanTempCacheFromProjectsSheet,
        onOpenProject = viewModel::openPxeProject,
        onToggleFavorite = viewModel::toggleFavorite,
        onRelinkPickedFile = { oldUri ->
            viewModel.startRelinkProject(oldUri)
            relinkDocumentLauncher.launch(arrayOf("image/*"))
        },
        onRelinkSuggested = viewModel::relinkProjectToCandidate,
        onDeleteProject = viewModel::deletePxeProject,
        onDismiss = viewModel::dismissProjectsSheet
    )

    BulkApplyEditsDialog(
        visible = uiState.isBulkApplyDialogVisible,
        selectedCount = uiState.selectedPhotoUris.size,
        clipboard = uiState.editClipboard,
        customPresets = uiState.customPresets,
        onApplyClipboard = viewModel::startBulkApplyClipboard,
        onApplyPreset = viewModel::startBulkApplyPreset,
        onDismiss = viewModel::dismissBulkApplyDialog
    )

    BulkApplyProgressDialog(
        state = uiState.bulkApplyProgress,
        onCancel = viewModel::cancelBulkApply,
        onDismiss = viewModel::dismissBulkApplyProgress
    )
}

@Composable
private fun GalleryPhotoContent(
    uiState: GalleryUiState,
    onPhotoClick: (com.example.domain.model.PhotoAsset) -> Unit,
    onPhotoLongClick: (com.example.domain.model.PhotoAsset) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onScrollChanged: (Int, Int) -> Unit
) {
    val spacing = LocalStudioSpacing.current

    if (uiState.viewMode == GalleryViewMode.GRID) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val adaptiveColumns = when {
                maxWidth >= 840.dp -> (uiState.gridColumns + 2).coerceAtMost(7)
                maxWidth >= 600.dp -> (uiState.gridColumns + 1).coerceAtMost(6)
                else -> uiState.gridColumns
            }

            val gridState = rememberLazyGridState(
                initialFirstVisibleItemIndex = uiState.savedScrollIndex,
                initialFirstVisibleItemScrollOffset = uiState.savedScrollOffset
            )

            LaunchedEffect(gridState) {
                snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
                    .distinctUntilChanged()
                    .collectLatest { (idx, off) -> onScrollChanged(idx, off) }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(adaptiveColumns),
                state = gridState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("gallery_photo_grid"),
                contentPadding = PaddingValues(
                    start = spacing.gridGap,
                    end = spacing.gridGap,
                    top = spacing.xs,
                    bottom = if (uiState.isSelectionMode) 96.dp else spacing.lg
                ),
                horizontalArrangement = Arrangement.spacedBy(spacing.gridGap),
                verticalArrangement = Arrangement.spacedBy(spacing.gridGap)
            ) {
                items(
                    items = uiState.displayedPhotos,
                    key = { it.id },
                    contentType = { "photo_tile" }
                ) { photo ->
                    PhotoGridTile(
                        photo = photo,
                        onClick = { onPhotoClick(photo) },
                        onLongClick = { onPhotoLongClick(photo) },
                        isSelectionMode = uiState.isSelectionMode,
                        isSelected = photo.uriString in uiState.selectedPhotoUris,
                        isFavorite = photo.uriString in uiState.favoriteUris,
                        linkInfo = uiState.projectLinksByUri[photo.uriString],
                        metadata = uiState.metadataByUri[photo.uriString],
                        showBadges = uiState.showGridBadges,
                        onToggleFavorite = { onToggleFavorite(photo.uriString) }
                    )
                }
            }
        }
    } else {
        val listState = rememberLazyListState(
            initialFirstVisibleItemIndex = uiState.savedScrollIndex,
            initialFirstVisibleItemScrollOffset = uiState.savedScrollOffset
        )

        LaunchedEffect(listState) {
            snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                .distinctUntilChanged()
                .collectLatest { (idx, off) -> onScrollChanged(idx, off) }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("gallery_photo_list"),
            contentPadding = PaddingValues(
                top = spacing.xs,
                bottom = if (uiState.isSelectionMode) 96.dp else spacing.lg
            )
        ) {
            items(
                items = uiState.displayedPhotos,
                key = { it.id },
                contentType = { "photo_row" }
            ) { photo ->
                PhotoListRow(
                    photo = photo,
                    onClick = { onPhotoClick(photo) },
                    onLongClick = { onPhotoLongClick(photo) },
                    isSelectionMode = uiState.isSelectionMode,
                    isSelected = photo.uriString in uiState.selectedPhotoUris,
                    isFavorite = photo.uriString in uiState.favoriteUris,
                    linkInfo = uiState.projectLinksByUri[photo.uriString],
                    metadata = uiState.metadataByUri[photo.uriString],
                    showBadges = uiState.showGridBadges,
                    onToggleFavorite = { onToggleFavorite(photo.uriString) }
                )
            }
        }
    }
}

@Composable
private fun GalleryMessageState(
    title: String,
    subtitle: String,
    onRetry: () -> Unit,
    onOpenSingleFile: () -> Unit
) {
    val spacing = LocalStudioSpacing.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.lg),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.testTag("gallery_empty_state")
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Icon(
                    imageVector = Icons.Outlined.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(18.dp)
                        .size(32.dp)
                )
            }
            Spacer(modifier = Modifier.height(spacing.md))
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(spacing.xs))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(spacing.lg))
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gallery_retry_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_refresh))
                }
                OutlinedButton(
                    onClick = onOpenSingleFile,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gallery_empty_open_file_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_open_file))
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
