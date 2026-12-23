package com.example.ui.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.RawOn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.core.common.AppConstants
import com.example.core.common.UriFileHelper
import com.example.domain.model.AlbumFolder
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.ImageFormat
import com.example.domain.model.MediaPermissionState
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PhotoLibraryLinkInfo
import com.example.domain.model.PhotoMetadata
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle

@Composable
fun PartialAccessBanner(
    onSelectMore: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val spacing = LocalStudioSpacing.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.screenEdge, vertical = spacing.xs)
            .testTag("partial_access_banner"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.PhotoLibrary,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.gallery_partial_access_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.gallery_partial_access_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(
                onClick = onSelectMore,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("partial_select_more_button"),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = stringResource(R.string.gallery_action_select_more),
                    style = MaterialTheme.typography.labelLarge
                )
            }
            TextButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("partial_open_settings_button"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = stringResource(R.string.gallery_action_open_settings),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun AlbumFilterRow(
    albums: List<AlbumFolder>,
    selectedAlbumId: String,
    onSelectAlbum: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val spacing = LocalStudioSpacing.current
    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("album_filter_row"),
        contentPadding = PaddingValues(horizontal = spacing.screenEdge, vertical = spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm)
    ) {
        items(items = albums, key = { it.id }) { album ->
            val selected = album.id == selectedAlbumId
            val leadingIcon = when (album.id) {
                AppConstants.ALBUM_ALL_ID -> Icons.Rounded.Collections
                AppConstants.ALBUM_CAMERA_ID -> Icons.Rounded.PhotoCamera
                AppConstants.ALBUM_RAW_ID -> Icons.Rounded.RawOn
                else -> null
            }

            FilterChip(
                selected = selected,
                onClick = { onSelectAlbum(album.id) },
                modifier = Modifier.testTag("album_chip_${album.id}"),
                leadingIcon = leadingIcon?.let { icon ->
                    {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                },
                label = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = album.name,
                            maxLines = 1,
                            softWrap = false,
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            text = album.count.toString(),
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
                    selectedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                )
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoGridTile(
    photo: PhotoAsset,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    isFavorite: Boolean = false,
    linkInfo: PhotoLibraryLinkInfo? = null,
    metadata: PhotoMetadata? = null,
    showBadges: Boolean = true,
    onToggleFavorite: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val studioColors = LocalStudioColors.current
    val imageRequest = remember(photo.uriString, photo.dateModifiedSeconds) {
        ImageRequest.Builder(context)
            .data(photo.uriString)
            .size(360)
            .crossfade(false)
            .build()
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .then(
                if (isSelected) {
                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp))
                } else {
                    Modifier
                }
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .testTag("photo_tile_${photo.id}")
    ) {
        AsyncImage(
            model = imageRequest,
            contentDescription = photo.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        if (isSelectionMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primary
                        else studioColors.photoScrim
                    )
                    .border(
                        1.5.dp,
                        if (isSelected) MaterialTheme.colorScheme.primary else studioColors.photoOnScrim,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = stringResource(R.string.gallery_item_selected),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        if (showBadges && metadata != null && !metadata.isEmpty) {
            PhotoMetadataBadges(
                metadata = metadata,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = if (isSelectionMode) 30.dp else 5.dp, top = 5.dp)
            )
        }

        val badge = photo.format.badgeLabel
        if (badge != null) {
            FormatBadge(
                format = photo.format,
                label = badge,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
            )
        }

        if (linkInfo?.hasProjectLink == true) {
            val label = if (linkInfo.snapshotCount > 0) {
                "${stringResource(R.string.gallery_badge_pxe)} ${linkInfo.snapshotCount}S"
            } else {
                stringResource(R.string.gallery_badge_pxe)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.90f))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
                    .testTag("photo_pxe_badge_${photo.id}"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MonoBadgeStyle,
                    color = MaterialTheme.colorScheme.onPrimary,
                    maxLines = 1
                )
            }
        }

        if (!isSelectionMode && onToggleFavorite != null) {
            IconButton(
                onClick = onToggleFavorite,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .testTag("photo_favorite_${photo.id}")
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(studioColors.photoScrim),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = stringResource(
                            if (isFavorite) R.string.gallery_favorite_remove else R.string.gallery_favorite_add
                        ),
                        tint = if (isFavorite) studioColors.maskRuby else studioColors.photoOnScrim,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoListRow(
    photo: PhotoAsset,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    isFavorite: Boolean = false,
    linkInfo: PhotoLibraryLinkInfo? = null,
    metadata: PhotoMetadata? = null,
    showBadges: Boolean = true,
    onToggleFavorite: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val spacing = LocalStudioSpacing.current
    val studioColors = LocalStudioColors.current
    val imageRequest = remember(photo.uriString, photo.dateModifiedSeconds) {
        ImageRequest.Builder(context)
            .data(photo.uriString)
            .size(180)
            .crossfade(false)
            .build()
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.screenEdge, vertical = 4.dp)
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("photo_list_row_${photo.id}"),
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isSelectionMode) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.primary
                            else Color.Transparent
                        )
                        .border(
                            1.5.dp,
                            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = stringResource(R.string.gallery_item_selected),
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
            AsyncImage(
                model = imageRequest,
                contentDescription = photo.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = photo.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                val dims = if (photo.width > 0 && photo.height > 0) {
                    "${photo.width}×${photo.height} • "
                } else {
                    ""
                }
                val pxeSuffix = if (linkInfo?.hasProjectLink == true) {
                    val snaps = if (linkInfo.snapshotCount > 0) " (${linkInfo.snapshotCount}S)" else ""
                    " • ${stringResource(R.string.gallery_badge_pxe)}$snaps"
                } else {
                    ""
                }
                Text(
                    text = "$dims${UriFileHelper.formatFileSize(photo.sizeBytes)} • ${photo.bucketDisplayName}$pxeSuffix",
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (showBadges && metadata != null && !metadata.isEmpty) {
                    Spacer(modifier = Modifier.height(3.dp))
                    PhotoMetadataBadges(metadata = metadata)
                }
            }
            if (!isSelectionMode && onToggleFavorite != null) {
                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.testTag("photo_list_favorite_${photo.id}")
                ) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = stringResource(
                            if (isFavorite) R.string.gallery_favorite_remove else R.string.gallery_favorite_add
                        ),
                        tint = if (isFavorite) studioColors.maskRuby else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            val badge = photo.format.badgeLabel ?: photo.format.displayLabel
            FormatBadge(format = photo.format, label = badge)
        }
    }
}

@Composable
fun FormatBadge(
    format: ImageFormat,
    label: String,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val bgColor = when {
        format == ImageFormat.DNG -> MaterialTheme.colorScheme.primary.copy(alpha = 0.92f)
        format.isRaw -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.92f)
        format == ImageFormat.HEIC -> studioColors.photoScrim
        else -> studioColors.photoScrim
    }
    val fgColor = when {
        format == ImageFormat.DNG -> MaterialTheme.colorScheme.onPrimary
        format.isRaw -> MaterialTheme.colorScheme.onSecondary
        else -> studioColors.photoOnScrim
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bgColor)
            .padding(horizontal = 5.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MonoBadgeStyle,
            color = fgColor,
            maxLines = 1
        )
    }
}

@Composable
fun PermissionEmptyState(
    permissionState: MediaPermissionState,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenSingleFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isPermanent = permissionState == MediaPermissionState.PERMANENTLY_DENIED
    val spacing = LocalStudioSpacing.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.lg),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .testTag("permission_gate_card"),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                                Color.Transparent
                            )
                        )
                    )
                    .padding(spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Spacer(modifier = Modifier.height(spacing.md))

                Text(
                    text = stringResource(R.string.permission_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(spacing.sm))

                Text(
                    text = stringResource(
                        if (isPermanent) R.string.permission_denied_permanent_body
                        else R.string.permission_body
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(spacing.md))

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = stringResource(R.string.gallery_subtitle_offline),
                            style = MonoBadgeStyle,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }

                Spacer(modifier = Modifier.height(spacing.lg))

                if (!isPermanent) {
                    Button(
                        onClick = onRequestPermission,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("grant_permission_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Text(stringResource(R.string.permission_grant_button))
                    }
                } else {
                    Button(
                        onClick = onOpenAppSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("open_system_settings_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.permission_settings_button))
                    }
                }

                Spacer(modifier = Modifier.height(spacing.sm))

                OutlinedButton(
                    onClick = onOpenSingleFile,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("open_single_file_saf_button"),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.permission_pick_file_button))
                }

                if (!isPermanent) {
                    Spacer(modifier = Modifier.height(spacing.xs))
                    TextButton(
                        onClick = onOpenAppSettings,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("secondary_open_settings_button")
                    ) {
                        Text(
                            text = stringResource(R.string.permission_settings_button),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SortOrderBottomSheet(
    currentSortOrder: GallerySortOrder,
    onSelect: (GallerySortOrder) -> Unit,
    onDismiss: () -> Unit
) {
    val spacing = LocalStudioSpacing.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.screenEdge)
                .padding(bottom = spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.sort_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(spacing.md))

            GallerySortOrder.entries.forEach { order ->
                val selected = order == currentSortOrder
                Surface(
                    onClick = {
                        onSelect(order)
                        onDismiss()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .testTag("sort_option_${order.key}"),
                    shape = MaterialTheme.shapes.small,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                    } else {
                        Color.Transparent
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(order.labelResId()),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }
}

fun GallerySortOrder.labelResId(): Int = when (this) {
    GallerySortOrder.DATE_MODIFIED_DESC -> R.string.sort_date_desc
    GallerySortOrder.DATE_MODIFIED_ASC -> R.string.sort_date_asc
    GallerySortOrder.SIZE_DESC -> R.string.sort_size_desc
    GallerySortOrder.SIZE_ASC -> R.string.sort_size_asc
    GallerySortOrder.NAME_ASC -> R.string.sort_name_asc
    GallerySortOrder.NAME_DESC -> R.string.sort_name_desc
    GallerySortOrder.RATING_DESC -> R.string.sort_rating_desc
    GallerySortOrder.RATING_ASC -> R.string.sort_rating_asc
}

@Composable
fun GallerySkeletonGrid(
    columns: Int,
    modifier: Modifier = Modifier,
    tileCount: Int = 18
) {
    val safeColumns = columns.coerceIn(2, 6)
    val rows = (tileCount + safeColumns - 1) / safeColumns
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(2.dp)
            .testTag("gallery_skeleton_grid"),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        repeat(rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                repeat(safeColumns) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    )
                }
            }
        }
    }
}

