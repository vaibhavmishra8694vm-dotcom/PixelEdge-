package com.example.ui.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesomeMotion
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FolderSpecial
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.common.UriFileHelper
import com.example.core.graph.PxeIntegrityAuditReport
import com.example.core.graph.PxeProjectHealth
import com.example.data.repository.GalleryLibraryCounts
import com.example.domain.model.GalleryLibraryFilter
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PxeProjectSummary
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import java.text.DateFormat
import java.util.Date

@Composable
fun GalleryLibraryFilterBar(
    selectedFilter: GalleryLibraryFilter,
    counts: GalleryLibraryCounts,
    onSelectFilter: (GalleryLibraryFilter) -> Unit,
    onOpenProjectsSheet: () -> Unit,
    modifier: Modifier = Modifier,
    activeFilterCount: Int = 0,
    userAlbumsCount: Int = 0,
    onOpenFiltersSheet: (() -> Unit)? = null,
    onResetFilters: (() -> Unit)? = null,
    onOpenAlbumsSheet: (() -> Unit)? = null,
    hasCopiedEdits: Boolean = false,
    onCopiedEditsChipClick: (() -> Unit)? = null
) {
    val spacing = LocalStudioSpacing.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = spacing.screenEdge, vertical = 2.dp)
            .testTag("gallery_library_filter_bar"),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LibraryFilterChip(
            label = stringResource(R.string.gallery_filter_all),
            count = counts.allCount,
            selected = selectedFilter == GalleryLibraryFilter.ALL,
            icon = Icons.Rounded.Collections,
            tag = "library_filter_all",
            onClick = { onSelectFilter(GalleryLibraryFilter.ALL) }
        )
        LibraryFilterChip(
            label = stringResource(R.string.gallery_filter_favorites),
            count = counts.favoritesCount,
            selected = selectedFilter == GalleryLibraryFilter.FAVORITES,
            icon = Icons.Rounded.Favorite,
            tag = "library_filter_favorites",
            onClick = { onSelectFilter(GalleryLibraryFilter.FAVORITES) }
        )
        LibraryFilterChip(
            label = stringResource(R.string.gallery_filter_edited_pxe),
            count = counts.editedCount,
            selected = selectedFilter == GalleryLibraryFilter.EDITED_PXE,
            icon = Icons.Outlined.AutoAwesomeMotion,
            tag = "library_filter_edited",
            onClick = { onSelectFilter(GalleryLibraryFilter.EDITED_PXE) }
        )
        if (onOpenFiltersSheet != null) {
            FilterChip(
                selected = activeFilterCount > 0,
                onClick = onOpenFiltersSheet,
                modifier = Modifier.testTag("gallery_open_filters_chip"),
                label = {
                    Text(
                        text = if (activeFilterCount > 0) {
                            stringResource(R.string.gallery_filters_chip_count, activeFilterCount)
                        } else {
                            stringResource(R.string.gallery_filters_chip)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    labelColor = MaterialTheme.colorScheme.onSurface
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = activeFilterCount > 0,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    selectedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                )
            )
        }
        if (activeFilterCount > 0 && onResetFilters != null) {
            FilterChip(
                selected = false,
                onClick = onResetFilters,
                modifier = Modifier.testTag("gallery_reset_filters_chip"),
                label = {
                    Text(
                        text = stringResource(R.string.gallery_filters_reset_count, activeFilterCount),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                    labelColor = MaterialTheme.colorScheme.onErrorContainer
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = false,
                    borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
                )
            )
        }
        if (onOpenAlbumsSheet != null) {
            FilterChip(
                selected = false,
                onClick = onOpenAlbumsSheet,
                modifier = Modifier.testTag("gallery_open_albums_chip"),
                label = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.gallery_albums_chip),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (userAlbumsCount > 0) {
                            Text(
                                text = userAlbumsCount.toString(),
                                style = MonoBadgeStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    labelColor = MaterialTheme.colorScheme.onSurface
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = false,
                    borderColor = MaterialTheme.colorScheme.outlineVariant
                )
            )
        }
        if (hasCopiedEdits && onCopiedEditsChipClick != null) {
            FilterChip(
                selected = true,
                onClick = onCopiedEditsChipClick,
                modifier = Modifier.testTag("gallery_edits_copied_chip"),
                label = {
                    Text(
                        text = stringResource(R.string.copy_edits_copied_chip),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = true,
                    selectedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                    borderColor = MaterialTheme.colorScheme.outlineVariant
                )
            )
        }
        FilterChip(
            selected = false,
            onClick = onOpenProjectsSheet,
            modifier = Modifier.testTag("gallery_open_projects_chip"),
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.FolderSpecial,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            },
            label = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.gallery_projects_button),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = counts.projectsCount.toString(),
                        style = MonoBadgeStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                labelColor = MaterialTheme.colorScheme.onSurface
            ),
            border = FilterChipDefaults.filterChipBorder(
                enabled = true,
                selected = false,
                borderColor = MaterialTheme.colorScheme.outlineVariant
            )
        )
    }
}

@Composable
private fun LibraryFilterChip(
    label: String,
    count: Int,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tag: String,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.testTag(tag),
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        },
        label = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = count.toString(),
                    style = MonoBadgeStyle,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            labelColor = MaterialTheme.colorScheme.onSurface
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = MaterialTheme.colorScheme.outlineVariant,
            selectedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryPxeProjectsBottomSheet(
    visible: Boolean,
    projects: List<PxeProjectSummary>,
    projectHealthByUri: Map<String, PxeProjectHealth> = emptyMap(),
    relinkCandidateByUri: Map<String, PhotoAsset> = emptyMap(),
    integrityAuditReport: PxeIntegrityAuditReport = PxeIntegrityAuditReport(),
    isAuditingProjects: Boolean = false,
    searchQuery: String,
    onlyFavorites: Boolean,
    reclaimableCacheBytes: Long = 0L,
    isCleaningCache: Boolean = false,
    onSearchQueryChanged: (String) -> Unit,
    onToggleOnlyFavorites: () -> Unit,
    onVerifyIntegrity: () -> Unit = {},
    onCleanTempCache: () -> Unit = {},
    onOpenProject: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onRelinkPickedFile: (String) -> Unit = {},
    onRelinkSuggested: (String, PhotoAsset) -> Unit = { _, _ -> },
    onDeleteProject: (String) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val timeFormatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp)
                .testTag("gallery_projects_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.gallery_projects_sheet_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = stringResource(R.string.gallery_projects_sheet_subtitle, projects.size),
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilterChip(
                    selected = onlyFavorites,
                    onClick = onToggleOnlyFavorites,
                    modifier = Modifier.testTag("projects_filter_favorites"),
                    leadingIcon = {
                        Icon(
                            imageVector = if (onlyFavorites) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text(stringResource(R.string.gallery_filter_favorites)) }
                )
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChanged,
                placeholder = { Text(stringResource(R.string.gallery_projects_search_hint)) },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChanged("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_clear_search))
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("projects_search_input")
            )

            val totalSnapshots = remember(projects) { projects.sumOf { it.snapshotCount } }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("projects_storage_summary_bar")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(
                            R.string.gallery_projects_storage_summary,
                            projects.size,
                            totalSnapshots,
                            UriFileHelper.formatFileSize(reclaimableCacheBytes)
                        ),
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onCleanTempCache,
                        enabled = !isCleaningCache,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("projects_clean_temp_button")
                    ) {
                        Text(
                            text = stringResource(R.string.gallery_projects_clean_temp),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            ProjectsIntegritySummaryBar(
                projectCount = projects.size,
                report = integrityAuditReport,
                isAuditing = isAuditingProjects,
                onVerifyAndRepair = onVerifyIntegrity
            )

            if (projects.isEmpty()) {
                Text(
                    text = stringResource(R.string.gallery_projects_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp)
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 360.dp)
                ) {
                    items(
                        count = projects.size,
                        key = { index -> projects[index].draft.photoUri }
                    ) { index ->
                        val project = projects[index]
                        val uri = project.draft.photoUri
                        PxeProjectSummaryCard(
                            summary = project,
                            health = projectHealthByUri[uri] ?: PxeProjectHealth.HEALTHY,
                            suggestedCandidate = relinkCandidateByUri[uri],
                            isMostRecentDraft = index == 0,
                            formattedDate = timeFormatter.format(Date(project.draft.updatedAtMillis)),
                            onOpen = {
                                onDismiss()
                                onOpenProject(uri)
                            },
                            onToggleFavorite = { onToggleFavorite(uri) },
                            onRelinkPickedFile = { onRelinkPickedFile(uri) },
                            onRelinkSuggested = { candidate -> onRelinkSuggested(uri, candidate) },
                            onDelete = { onDeleteProject(uri) }
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}
