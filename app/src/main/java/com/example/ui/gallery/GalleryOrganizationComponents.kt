package com.example.ui.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.domain.model.AdvancedGalleryFilters
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PhotoColorLabel
import com.example.domain.model.PhotoFlag
import com.example.domain.model.PhotoMetadata
import com.example.domain.model.UserAlbumSummary
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.StudioSemanticColors

/**
 * Maps app-only color labels onto semantic theme tokens so Light and Dark themes remain coherent.
 */
fun PhotoColorLabel.studioColor(studioColors: StudioSemanticColors): Color? = when (this) {
    PhotoColorLabel.NONE -> null
    PhotoColorLabel.RED -> studioColors.maskRuby
    PhotoColorLabel.YELLOW -> studioColors.warning
    PhotoColorLabel.GREEN -> studioColors.success
    PhotoColorLabel.BLUE -> studioColors.maskSky
    PhotoColorLabel.PURPLE -> studioColors.maskViolet
}

fun PhotoColorLabel.labelResId(): Int = when (this) {
    PhotoColorLabel.NONE -> R.string.gallery_color_none
    PhotoColorLabel.RED -> R.string.gallery_color_red
    PhotoColorLabel.YELLOW -> R.string.gallery_color_yellow
    PhotoColorLabel.GREEN -> R.string.gallery_color_green
    PhotoColorLabel.BLUE -> R.string.gallery_color_blue
    PhotoColorLabel.PURPLE -> R.string.gallery_color_purple
}

/**
 * Compact overlay badges rendered on grid tiles and list rows when `showGridBadges` is enabled.
 */
@Composable
fun PhotoMetadataBadges(
    metadata: PhotoMetadata?,
    modifier: Modifier = Modifier
) {
    if (metadata == null || metadata.isEmpty) return
    val studioColors = LocalStudioColors.current
    val dotColor = metadata.colorLabel.studioColor(studioColors)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(1.dp, studioColors.photoOnScrim, CircleShape)
            )
        }
        if (metadata.starRating > 0) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(studioColors.photoScrim)
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = studioColors.warning,
                        modifier = Modifier.size(10.dp)
                    )
                    Text(
                        text = metadata.starRating.toString(),
                        style = MonoBadgeStyle,
                        color = studioColors.photoOnScrim
                    )
                }
            }
        }
        if (metadata.flag == PhotoFlag.PICK) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(studioColors.photoScrim),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Flag,
                    contentDescription = stringResource(R.string.gallery_filters_flag_pick),
                    tint = studioColors.success,
                    modifier = Modifier.size(11.dp)
                )
            }
        } else if (metadata.flag == PhotoFlag.REJECT) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(studioColors.photoScrim),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.ThumbDown,
                    contentDescription = stringResource(R.string.gallery_filters_flag_reject),
                    tint = studioColors.maskRuby,
                    modifier = Modifier.size(10.dp)
                )
            }
        }
    }
}

/**
 * Reusable quick-curation control row (1–5 stars, Pick, Reject, Color dots, Add to album).
 */
@Composable
fun QuickCurationRow(
    currentRating: Int,
    currentFlag: PhotoFlag,
    currentColor: PhotoColorLabel,
    onTapStar: (Int) -> Unit,
    onTapFlag: (PhotoFlag) -> Unit,
    onTapColor: (PhotoColorLabel) -> Unit,
    onAddToAlbum: () -> Unit,
    modifier: Modifier = Modifier,
    darkSurface: Boolean = false
) {
    val studioColors = LocalStudioColors.current
    val iconTint = if (darkSurface) studioColors.photoOnScrim else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (star in 1..5) {
                    val active = star <= currentRating
                    IconButton(
                        onClick = { onTapStar(star) },
                        modifier = Modifier.testTag("curation_star_$star")
                    ) {
                        Icon(
                            imageVector = if (active) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                            contentDescription = stringResource(R.string.gallery_rate_star_cd, star),
                            tint = if (active) studioColors.warning else iconTint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { onTapFlag(PhotoFlag.PICK) },
                    modifier = Modifier.testTag("curation_flag_pick")
                ) {
                    Icon(
                        imageVector = if (currentFlag == PhotoFlag.PICK) Icons.Rounded.Flag else Icons.Outlined.Flag,
                        contentDescription = stringResource(R.string.gallery_flag_pick_cd),
                        tint = if (currentFlag == PhotoFlag.PICK) studioColors.success else iconTint,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = { onTapFlag(PhotoFlag.REJECT) },
                    modifier = Modifier.testTag("curation_flag_reject")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ThumbDown,
                        contentDescription = stringResource(R.string.gallery_flag_reject_cd),
                        tint = if (currentFlag == PhotoFlag.REJECT) studioColors.maskRuby else iconTint,
                        modifier = Modifier.size(19.dp)
                    )
                }
                IconButton(
                    onClick = onAddToAlbum,
                    modifier = Modifier.testTag("curation_add_to_album")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CreateNewFolder,
                        contentDescription = stringResource(R.string.gallery_add_to_album),
                        tint = if (darkSurface) studioColors.photoOnScrim else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            PhotoColorLabel.entries.forEach { label ->
                val dotColor = label.studioColor(studioColors)
                val selected = currentColor == label
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable { onTapColor(label) }
                        .testTag("curation_color_${label.key}"),
                    contentAlignment = Alignment.Center
                ) {
                    if (dotColor == null) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .border(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else iconTint,
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(label.labelResId()),
                                tint = iconTint,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) {
                                        if (darkSurface) studioColors.photoOnScrim else MaterialTheme.colorScheme.onSurface
                                    } else {
                                        Color.Transparent
                                    },
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = stringResource(label.labelResId()),
                                    tint = studioColors.photoOnScrim,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryFiltersBottomSheet(
    visible: Boolean,
    filters: AdvancedGalleryFilters,
    sortOrder: GallerySortOrder,
    userAlbums: List<UserAlbumSummary>,
    onUpdateFilters: ((AdvancedGalleryFilters) -> AdvancedGalleryFilters) -> Unit,
    onResetFilters: () -> Unit,
    onSelectSortOrder: (GallerySortOrder) -> Unit,
    onOpenAlbumsSheet: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return
    val spacing = LocalStudioSpacing.current
    val studioColors = LocalStudioColors.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.screenEdge)
                .padding(bottom = spacing.xl)
                .testTag("gallery_filters_sheet"),
            verticalArrangement = Arrangement.spacedBy(spacing.md)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.gallery_filters_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (filters.activeCount > 0) {
                    TextButton(
                        onClick = onResetFilters,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("gallery_filters_reset_button")
                    ) {
                        Text(stringResource(R.string.gallery_filters_reset_count, filters.activeCount))
                    }
                }
            }

            // Rating
            Text(
                text = stringResource(R.string.gallery_filters_rating_label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = filters.minRating == null,
                    onClick = { onUpdateFilters { it.copy(minRating = null) } },
                    label = { Text(stringResource(R.string.gallery_filters_rating_any)) },
                    modifier = Modifier.testTag("filter_rating_any")
                )
                for (minStars in 1..5) {
                    FilterChip(
                        selected = filters.minRating == minStars,
                        onClick = {
                            onUpdateFilters {
                                it.copy(minRating = if (it.minRating == minStars) null else minStars)
                            }
                        },
                        label = { Text(stringResource(R.string.gallery_filters_rating_stars, minStars)) },
                        modifier = Modifier.testTag("filter_rating_$minStars")
                    )
                }
            }

            // Flag
            Text(
                text = stringResource(R.string.gallery_filters_flag_label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = filters.flagFilter == null,
                    onClick = { onUpdateFilters { it.copy(flagFilter = null) } },
                    label = { Text(stringResource(R.string.gallery_filters_rating_any)) },
                    modifier = Modifier.testTag("filter_flag_any")
                )
                FilterChip(
                    selected = filters.flagFilter == PhotoFlag.PICK,
                    onClick = {
                        onUpdateFilters {
                            it.copy(flagFilter = if (it.flagFilter == PhotoFlag.PICK) null else PhotoFlag.PICK)
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Flag,
                            contentDescription = null,
                            tint = studioColors.success,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text(stringResource(R.string.gallery_filters_flag_pick)) },
                    modifier = Modifier.testTag("filter_flag_pick")
                )
                FilterChip(
                    selected = filters.flagFilter == PhotoFlag.REJECT,
                    onClick = {
                        onUpdateFilters {
                            it.copy(flagFilter = if (it.flagFilter == PhotoFlag.REJECT) null else PhotoFlag.REJECT)
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.ThumbDown,
                            contentDescription = null,
                            tint = studioColors.maskRuby,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text(stringResource(R.string.gallery_filters_flag_reject)) },
                    modifier = Modifier.testTag("filter_flag_reject")
                )
            }

            // Color label
            Text(
                text = stringResource(R.string.gallery_filters_color_label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = filters.colorLabelFilter == null,
                    onClick = { onUpdateFilters { it.copy(colorLabelFilter = null) } },
                    label = { Text(stringResource(R.string.gallery_filters_rating_any)) },
                    modifier = Modifier.testTag("filter_color_any")
                )
                PhotoColorLabel.entries.filter { it != PhotoColorLabel.NONE }.forEach { colorLabel ->
                    val swatch = colorLabel.studioColor(studioColors) ?: MaterialTheme.colorScheme.primary
                    FilterChip(
                        selected = filters.colorLabelFilter == colorLabel,
                        onClick = {
                            onUpdateFilters {
                                it.copy(colorLabelFilter = if (it.colorLabelFilter == colorLabel) null else colorLabel)
                            }
                        },
                        leadingIcon = {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                            )
                        },
                        label = { Text(stringResource(colorLabel.labelResId())) },
                        modifier = Modifier.testTag("filter_color_${colorLabel.key}")
                    )
                }
            }

            // User Albums
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.gallery_filters_album_label),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                TextButton(
                    onClick = {
                        onDismiss()
                        onOpenAlbumsSheet()
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(stringResource(R.string.gallery_albums_title))
                }
            }
            if (userAlbums.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = filters.userAlbumId == null,
                        onClick = { onUpdateFilters { it.copy(userAlbumId = null) } },
                        label = { Text(stringResource(R.string.gallery_filters_rating_any)) }
                    )
                    userAlbums.forEach { summary ->
                        FilterChip(
                            selected = filters.userAlbumId == summary.album.albumId,
                            onClick = {
                                onUpdateFilters {
                                    it.copy(
                                        userAlbumId = if (it.userAlbumId == summary.album.albumId) null
                                        else summary.album.albumId
                                    )
                                }
                            },
                            label = { Text("${summary.album.name} (${summary.photoCount})") }
                        )
                    }
                }
            }

            // Quick sort by rating
            Text(
                text = stringResource(R.string.gallery_filters_sort_label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = sortOrder == GallerySortOrder.RATING_DESC,
                    onClick = { onSelectSortOrder(GallerySortOrder.RATING_DESC) },
                    label = { Text(stringResource(R.string.sort_rating_desc)) },
                    modifier = Modifier.testTag("filter_sort_rating_desc")
                )
                FilterChip(
                    selected = sortOrder == GallerySortOrder.RATING_ASC,
                    onClick = { onSelectSortOrder(GallerySortOrder.RATING_ASC) },
                    label = { Text(stringResource(R.string.sort_rating_asc)) },
                    modifier = Modifier.testTag("filter_sort_rating_asc")
                )
            }

            Text(
                text = stringResource(R.string.gallery_app_only_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("gallery_filters_done_button")
            ) {
                Text(stringResource(R.string.gallery_filters_done))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryAlbumsSheet(
    visible: Boolean,
    albums: List<UserAlbumSummary>,
    onCreateAlbum: (String) -> Unit,
    onRenameAlbum: (String, String) -> Unit,
    onDeleteAlbum: (String) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return
    val spacing = LocalStudioSpacing.current
    val context = LocalContext.current
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<UserAlbumSummary?>(null) }
    var deleteTarget by remember { mutableStateOf<UserAlbumSummary?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = spacing.screenEdge)
                .padding(bottom = spacing.xl)
                .testTag("gallery_albums_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.gallery_albums_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.gallery_albums_subtitle, albums.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(
                    onClick = { showCreateDialog = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gallery_albums_new_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.gallery_albums_new))
                }
            }

            Spacer(modifier = Modifier.height(spacing.md))

            if (albums.isEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(spacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Album,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.height(spacing.sm))
                        Text(
                            text = stringResource(R.string.gallery_albums_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp)
                ) {
                    items(items = albums, key = { it.album.albumId }) { summary ->
                        Surface(
                            onClick = { onOpenAlbum(summary.album.albumId) },
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("album_row_${summary.album.albumId}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(54.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (summary.coverPhotoUri != null) {
                                        AsyncImage(
                                            model = ImageRequest.Builder(context)
                                                .data(summary.coverPhotoUri)
                                                .size(160)
                                                .crossfade(false)
                                                .build(),
                                            contentDescription = summary.album.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Folder,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = summary.album.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = stringResource(R.string.gallery_albums_photo_count, summary.photoCount),
                                        style = MonoBadgeStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { renameTarget = summary },
                                    modifier = Modifier.testTag("album_rename_${summary.album.albumId}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Edit,
                                        contentDescription = stringResource(R.string.gallery_albums_rename),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { deleteTarget = summary },
                                    modifier = Modifier.testTag("album_delete_${summary.album.albumId}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = stringResource(R.string.gallery_albums_delete),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        AlbumNameDialog(
            title = stringResource(R.string.gallery_albums_new),
            initialName = "",
            confirmLabel = stringResource(R.string.gallery_albums_create),
            onConfirm = { name ->
                onCreateAlbum(name)
                showCreateDialog = false
            },
            onDismiss = { showCreateDialog = false }
        )
    }

    renameTarget?.let { target ->
        AlbumNameDialog(
            title = stringResource(R.string.gallery_albums_rename),
            initialName = target.album.name,
            confirmLabel = stringResource(R.string.gallery_albums_rename_action),
            onConfirm = { newName ->
                onRenameAlbum(target.album.albumId, newName)
                renameTarget = null
            },
            onDismiss = { renameTarget = null }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.gallery_albums_delete_title)) },
            text = { Text(stringResource(R.string.gallery_albums_delete_message, target.album.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteAlbum(target.album.albumId)
                        deleteTarget = null
                    },
                    modifier = Modifier.testTag("album_delete_confirm_button")
                ) {
                    Text(
                        text = stringResource(R.string.gallery_albums_delete_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.gallery_albums_cancel))
                }
            }
        )
    }
}

@Composable
fun AddToAlbumDialog(
    visible: Boolean,
    targetPhotoUris: Set<String>,
    albums: List<UserAlbumSummary>,
    onCreateAlbumWithPhotos: (String, Collection<String>) -> Unit,
    onAddPhotos: (String, Collection<String>) -> Unit,
    onRemovePhotos: (String, Collection<String>) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible || targetPhotoUris.isEmpty()) return
    var newAlbumName by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(stringResource(R.string.gallery_add_to_album_title))
                Text(
                    text = stringResource(R.string.gallery_add_to_album_count, targetPhotoUris.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newAlbumName,
                        onValueChange = { newAlbumName = it },
                        placeholder = { Text(stringResource(R.string.gallery_albums_name_hint)) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_to_album_new_input")
                    )
                    OutlinedButton(
                        onClick = {
                            val trimmed = newAlbumName.trim()
                            if (trimmed.isNotEmpty()) {
                                onCreateAlbumWithPhotos(trimmed, targetPhotoUris)
                                newAlbumName = ""
                            }
                        },
                        enabled = newAlbumName.isNotBlank(),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("add_to_album_create_button")
                    ) {
                        Text(stringResource(R.string.gallery_albums_create))
                    }
                }
                if (albums.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                albums.forEach { summary ->
                    val allInAlbum = targetPhotoUris.all { it in summary.photoUris }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                if (allInAlbum) {
                                    onRemovePhotos(summary.album.albumId, targetPhotoUris)
                                } else {
                                    onAddPhotos(summary.album.albumId, targetPhotoUris)
                                }
                            }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = allInAlbum,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    onAddPhotos(summary.album.albumId, targetPhotoUris)
                                } else {
                                    onRemovePhotos(summary.album.albumId, targetPhotoUris)
                                }
                            }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = summary.album.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.gallery_albums_photo_count, summary.photoCount),
                                style = MonoBadgeStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("add_to_album_done_button")
            ) {
                Text(stringResource(R.string.gallery_filters_done))
            }
        }
    )
}

@Composable
private fun AlbumNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text(stringResource(R.string.gallery_albums_name_hint)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("album_name_dialog_input")
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.trim()) },
                enabled = name.isNotBlank(),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("album_name_dialog_confirm")
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.gallery_albums_cancel))
            }
        }
    )
}

@Composable
fun GalleryQuickViewerOverlay(
    photo: PhotoAsset?,
    metadata: PhotoMetadata?,
    onTapStar: (Int) -> Unit,
    onTapFlag: (PhotoFlag) -> Unit,
    onTapColor: (PhotoColorLabel) -> Unit,
    onAddToAlbum: () -> Unit,
    onOpenEditor: (PhotoAsset) -> Unit,
    onDismiss: () -> Unit
) {
    if (photo == null) return
    val context = LocalContext.current
    val studioColors = LocalStudioColors.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(studioColors.canvasBg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .testTag("gallery_quick_viewer")
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(photo.uriString)
                    .crossfade(true)
                    .build(),
                contentDescription = photo.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 72.dp)
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(studioColors.overlayScrim)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("quick_viewer_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = studioColors.photoOnScrim
                    )
                }
                Text(
                    text = photo.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = studioColors.photoOnScrim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        onDismiss()
                        onOpenEditor(photo)
                    },
                    modifier = Modifier.testTag("quick_viewer_edit_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = stringResource(R.string.exif_open_editor),
                        tint = studioColors.photoOnScrim
                    )
                }
            }

            Surface(
                color = studioColors.overlayScrim,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    QuickCurationRow(
                        currentRating = metadata?.starRating ?: 0,
                        currentFlag = metadata?.flag ?: PhotoFlag.NONE,
                        currentColor = metadata?.colorLabel ?: PhotoColorLabel.NONE,
                        onTapStar = onTapStar,
                        onTapFlag = onTapFlag,
                        onTapColor = onTapColor,
                        onAddToAlbum = onAddToAlbum,
                        darkSurface = true
                    )
                    Text(
                        text = stringResource(R.string.gallery_quick_viewer_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = studioColors.photoOnScrim.copy(alpha = 0.78f),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}
