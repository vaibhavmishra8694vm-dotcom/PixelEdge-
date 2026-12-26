package com.example.ui.home

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RawOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.core.common.AppResult
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.graph.PresetImportPreview
import com.example.core.storage.MediaPermissionHelper
import com.example.core.storage.PresetDocumentStorage
import com.example.data.repository.CustomPresetRepository
import com.example.domain.model.MediaPermissionState
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PxeProjectSummary
import com.example.ui.editor.ExportHistoryDiagnosticsSheet
import com.example.ui.gallery.GalleryEffect
import com.example.ui.gallery.GalleryPxeProjectsBottomSheet
import com.example.ui.gallery.GalleryViewModel
import com.example.ui.gallery.PartialAccessBanner
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    galleryViewModel: GalleryViewModel,
    customPresetRepository: CustomPresetRepository,
    presetDocumentStorage: PresetDocumentStorage,
    onOpenEditor: (String) -> Unit,
    onOpenGalleryTab: () -> Unit,
    onOpenRawInGallery: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val spacing = LocalStudioSpacing.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiState by galleryViewModel.uiState.collectAsStateWithLifecycle()

    var overflowExpanded by remember { mutableStateOf(false) }
    var pendingImportJson by remember { mutableStateOf<String?>(null) }
    var pendingImportPreview by remember { mutableStateOf<PresetImportPreview?>(null) }

    val requiredPermissions = remember { MediaPermissionHelper.requiredPermissionsForApi() }

    val evaluatePermissions = {
        val rationale = activity?.let { act ->
            requiredPermissions.any { perm ->
                ActivityCompat.shouldShowRequestPermissionRationale(act, perm)
            }
        } ?: false
        val evaluated = MediaPermissionHelper.checkCurrentPermissionState(
            context = context,
            hasRequestedBefore = galleryViewModel.hasRequestedPermission,
            shouldShowRationale = rationale
        )
        galleryViewModel.onPermissionStateEvaluated(evaluated)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        galleryViewModel.hasRequestedPermission = true
        evaluatePermissions()
    }

    val safDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        galleryViewModel.onSafDocumentPicked(uri)
    }

    val relinkDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        galleryViewModel.completeRelinkWithPickedUri(uri)
    }

    val importPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            when (val readRes = presetDocumentStorage.readUtf8Text(uri)) {
                is AppResult.Success -> {
                    val json = readRes.data
                    when (val previewRes = customPresetRepository.previewIncomingJson(json)) {
                        is AppResult.Success -> {
                            pendingImportJson = json
                            pendingImportPreview = previewRes.data
                        }
                        is AppResult.Error -> snackbarHostState.showSnackbar(previewRes.message)
                        AppResult.Loading -> Unit
                    }
                }
                is AppResult.Error -> snackbarHostState.showSnackbar(readRes.message)
                AppResult.Loading -> Unit
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        evaluatePermissions()
    }

    LaunchedEffect(Unit) {
        evaluatePermissions()
    }

    LaunchedEffect(galleryViewModel) {
        galleryViewModel.effects.collectLatest { effect ->
            when (effect) {
                is GalleryEffect.OpenEditor -> onOpenEditor(effect.uriString)
                is GalleryEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
            }
        }
    }

    val hasMediaAccess = uiState.permissionState == MediaPermissionState.GRANTED_FULL ||
        uiState.permissionState == MediaPermissionState.GRANTED_PARTIAL

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.statusBars,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                title = {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("home_app_title")
                    )
                },
                actions = {
                    Box {
                        IconButton(
                            onClick = { overflowExpanded = true },
                            modifier = Modifier.testTag("home_overflow_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = stringResource(R.string.home_menu_more)
                            )
                        }
                        DropdownMenu(
                            expanded = overflowExpanded,
                            onDismissRequest = { overflowExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.home_menu_settings)) },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Settings, contentDescription = null)
                                },
                                onClick = {
                                    overflowExpanded = false
                                    onOpenSettings()
                                },
                                modifier = Modifier.testTag("home_menu_settings")
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.home_menu_open_files)) },
                                leadingIcon = {
                                    Icon(Icons.Outlined.FolderOpen, contentDescription = null)
                                },
                                onClick = {
                                    overflowExpanded = false
                                    safDocumentLauncher.launch(arrayOf("image/*"))
                                },
                                modifier = Modifier.testTag("home_menu_open_files")
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.home_menu_export_history)) },
                                leadingIcon = {
                                    Icon(Icons.Outlined.History, contentDescription = null)
                                },
                                onClick = {
                                    overflowExpanded = false
                                    galleryViewModel.openExportHistorySheet()
                                },
                                modifier = Modifier.testTag("home_menu_export_history")
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = spacing.xl)
                    .testTag("home_scroll_content"),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
            if (uiState.permissionState == MediaPermissionState.GRANTED_PARTIAL) {
                PartialAccessBanner(
                    onSelectMore = { permissionLauncher.launch(requiredPermissions) },
                    onOpenSettings = {
                        context.startActivity(MediaPermissionHelper.buildAppSettingsIntent(context))
                    }
                )
            }

            // Section 1: Your edits
            HomeSectionHeader(
                title = stringResource(R.string.home_section_your_edits),
                actionLabel = if (uiState.recentDrafts.isNotEmpty()) {
                    stringResource(R.string.home_see_all)
                } else null,
                onActionClick = galleryViewModel::openProjectsSheet
            )

            if (uiState.recentDrafts.isEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.screenEdge)
                        .testTag("home_edits_empty"),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Text(
                        text = stringResource(R.string.home_empty_edits_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_your_edits_row"),
                    contentPadding = PaddingValues(horizontal = spacing.screenEdge),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(
                        items = uiState.recentDrafts,
                        key = { it.draft.photoUri }
                    ) { summary ->
                        HomeDraftCard(
                            summary = summary,
                            onClick = { onOpenEditor(summary.draft.photoUri) }
                        )
                    }
                    item(key = "see_all_edits") {
                        HomeTrailingTile(
                            label = stringResource(R.string.home_see_all),
                            onClick = galleryViewModel::openProjectsSheet,
                            modifier = Modifier.testTag("home_see_all_edits_tile")
                        )
                    }
                }
            }

            // Section 2: Recent photos
            HomeSectionHeader(
                title = stringResource(R.string.home_section_recent_photos),
                actionLabel = if (hasMediaAccess) stringResource(R.string.home_see_gallery) else null,
                onActionClick = onOpenGalleryTab
            )

            when {
                !hasMediaAccess -> {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = spacing.screenEdge)
                            .testTag("home_photos_permission_card"),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.home_empty_photos_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { permissionLauncher.launch(requiredPermissions) },
                                modifier = Modifier.testTag("home_allow_photos_button")
                            ) {
                                Text(stringResource(R.string.exports_permission_action))
                            }
                        }
                    }
                }
                uiState.isLoading && uiState.recentPhotos.isEmpty() -> {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_recent_photos_skeleton"),
                        contentPadding = PaddingValues(horizontal = spacing.screenEdge),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(6) {
                            Box(
                                modifier = Modifier
                                    .size(width = 112.dp, height = 132.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            )
                        }
                    }
                }
                uiState.recentPhotos.isEmpty() -> {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = spacing.screenEdge)
                            .testTag("home_recent_photos_empty"),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Text(
                            text = stringResource(R.string.home_empty_photos_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
                else -> {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_recent_photos_row"),
                        contentPadding = PaddingValues(horizontal = spacing.screenEdge),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(
                            items = uiState.recentPhotos,
                            key = { it.id }
                        ) { photo ->
                            HomeRecentPhotoTile(
                                photo = photo,
                                onClick = { onOpenEditor(photo.uriString) }
                            )
                        }
                        item(key = "see_gallery") {
                            HomeTrailingTile(
                                label = stringResource(R.string.home_see_gallery),
                                onClick = onOpenGalleryTab,
                                modifier = Modifier.testTag("home_see_gallery_tile")
                            )
                        }
                    }
                }
            }

            // Section 3: Get started
            HomeSectionHeader(
                title = stringResource(R.string.home_section_get_started),
                actionLabel = null,
                onActionClick = {}
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacing.screenEdge),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HomeShortcutCard(
                    icon = Icons.Outlined.FolderOpen,
                    title = stringResource(R.string.home_shortcut_open_photo),
                    subtitle = stringResource(R.string.home_shortcut_open_photo_sub),
                    onClick = { safDocumentLauncher.launch(arrayOf("image/*")) },
                    modifier = Modifier.testTag("home_shortcut_open_photo")
                )
                HomeShortcutCard(
                    icon = Icons.Rounded.RawOn,
                    title = stringResource(R.string.home_shortcut_edit_raw),
                    subtitle = stringResource(R.string.home_shortcut_edit_raw_sub),
                    onClick = onOpenRawInGallery,
                    modifier = Modifier.testTag("home_shortcut_edit_raw")
                )
                HomeShortcutCard(
                    icon = Icons.Outlined.FileUpload,
                    title = stringResource(R.string.home_shortcut_import_pack),
                    subtitle = stringResource(R.string.home_shortcut_import_pack_sub),
                    onClick = {
                        importPackLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
                    },
                    modifier = Modifier.testTag("home_shortcut_import_pack")
                )
            }
        }
    }
    }

    ExportHistoryDiagnosticsSheet(
        visible = uiState.isHistorySheetVisible,
        history = uiState.exportHistory,
        selectedFilter = uiState.historyFilter,
        onSelectFilter = galleryViewModel::selectHistoryFilter,
        onDeleteEntry = galleryViewModel::deleteExportHistoryEntry,
        onClearAll = galleryViewModel::clearExportHistory,
        onDismiss = galleryViewModel::dismissExportHistorySheet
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
        onSearchQueryChanged = galleryViewModel::updateProjectSearchQuery,
        onToggleOnlyFavorites = galleryViewModel::toggleProjectOnlyFavorites,
        onVerifyIntegrity = { galleryViewModel.verifyAndRepairProjects(silent = false) },
        onCleanTempCache = galleryViewModel::cleanTempCacheFromProjectsSheet,
        onOpenProject = galleryViewModel::openPxeProject,
        onToggleFavorite = galleryViewModel::toggleFavorite,
        onRelinkPickedFile = { oldUri ->
            galleryViewModel.startRelinkProject(oldUri)
            relinkDocumentLauncher.launch(arrayOf("image/*"))
        },
        onRelinkSuggested = galleryViewModel::relinkProjectToCandidate,
        onDeleteProject = galleryViewModel::deletePxeProject,
        onDismiss = galleryViewModel::dismissProjectsSheet
    )

    val preview = pendingImportPreview
    val importJson = pendingImportJson
    if (preview != null && importJson != null) {
        AlertDialog(
            onDismissRequest = {
                pendingImportPreview = null
                pendingImportJson = null
            },
            title = { Text(stringResource(R.string.preset_import_review_title, preview.totalInFile)) },
            text = {
                Text(
                    text = stringResource(
                        R.string.preset_import_breakdown,
                        preview.newCount,
                        preview.conflictCount,
                        preview.exactDuplicateCount
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingImportPreview = null
                        pendingImportJson = null
                        scope.launch {
                            when (val res = customPresetRepository.importFromJson(
                                json = importJson,
                                strategy = PresetImportConflictStrategy.KEEP_BOTH_RENAME
                            )) {
                                is AppResult.Success -> {
                                    snackbarHostState.showSnackbar("Imported ${res.data.toUpsert.size} look(s)")
                                }
                                is AppResult.Error -> {
                                    snackbarHostState.showSnackbar(res.message)
                                }
                                AppResult.Loading -> Unit
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.preset_import_confirm_cta))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingImportPreview = null
                        pendingImportJson = null
                    }
                ) {
                    Text(stringResource(R.string.exports_delete_cancel))
                }
            }
        )
    }
}

@Composable
private fun HomeSectionHeader(
    title: String,
    actionLabel: String?,
    onActionClick: () -> Unit
) {
    val spacing = LocalStudioSpacing.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.screenEdge),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            softWrap = false
        )
        if (actionLabel != null) {
            TextButton(onClick = onActionClick) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
private fun HomeDraftCard(
    summary: PxeProjectSummary,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val request = remember(summary.draft.photoUri, summary.draft.updatedAtMillis) {
        ImageRequest.Builder(context)
            .data(summary.draft.photoUri)
            .size(320)
            .crossfade(false)
            .build()
    }
    val timeLabel = rememberRelativeTimeLabel(summary.draft.updatedAtMillis)

    Surface(
        modifier = Modifier
            .width(128.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .testTag("home_draft_card_${summary.draft.id}"),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            ) {
                AsyncImage(
                    model = request,
                    contentDescription = summary.draft.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.92f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.home_badge_edited),
                        style = MonoBadgeStyle,
                        color = MaterialTheme.colorScheme.onPrimary,
                        maxLines = 1
                    )
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = summary.draft.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = timeLabel,
                    style = MonoBadgeStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun HomeRecentPhotoTile(
    photo: PhotoAsset,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val request = remember(photo.uriString, photo.dateModifiedSeconds) {
        ImageRequest.Builder(context)
            .data(photo.uriString)
            .size(320)
            .crossfade(false)
            .build()
    }
    val studioColors = LocalStudioColors.current

    Box(
        modifier = Modifier
            .size(width = 112.dp, height = 132.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .testTag("home_recent_photo_${photo.id}")
    ) {
        AsyncImage(
            model = request,
            contentDescription = photo.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        photo.format.badgeLabel?.let { badge ->
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(studioColors.photoScrim)
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = badge,
                    style = MonoBadgeStyle,
                    color = studioColors.photoOnScrim,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun HomeTrailingTile(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .size(width = 96.dp, height = 132.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun HomeShortcutCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun rememberRelativeTimeLabel(timestampMillis: Long): String {
    val diffMs = (System.currentTimeMillis() - timestampMillis).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        minutes < 1L -> stringResource(R.string.home_time_just_now)
        minutes < 60L -> stringResource(R.string.home_time_minutes_ago, minutes.toInt())
        hours < 24L -> stringResource(R.string.home_time_hours_ago, hours.toInt())
        else -> stringResource(R.string.home_time_days_ago, days.toInt())
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
