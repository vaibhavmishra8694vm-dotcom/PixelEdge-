package com.example.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ImportExport
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.LookPreviewSwatch
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.core.imaging.StudioLookThumbnailEngine
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Floating darkroom filmstrip for Style Packs, Film Simulations, and user-created Custom Presets.
 * Supports 1-tap non-destructive application, continuous 0%–150% Look Strength scaling,
 * and quick preset saving/management while keeping the canvas visible.
 */
@Composable
fun EditorLooksStrip(
    activeLook: ActiveLookMetadata?,
    selectedCategory: LookPackCategory,
    customPresets: List<StudioLookPreset>,
    favoriteIds: Set<String> = emptySet(),
    recentIds: List<String> = emptyList(),
    photoBitmap: Bitmap? = null,
    canSaveCustomPreset: Boolean,
    onSelectCategory: (LookPackCategory) -> Unit,
    onApplyLook: (StudioLookPreset) -> Unit,
    onToggleFavorite: (String) -> Unit = {},
    onStrengthChange: (Float) -> Unit,
    onClearLook: () -> Unit,
    onOpenSavePreset: () -> Unit,
    onOpenPackManager: () -> Unit,
    onOpenImportLookCode: () -> Unit = {},
    onManageCustomPreset: (StudioLookPreset) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = colorScheme.primary
    val visibleLooks = remember(selectedCategory, customPresets, favoriteIds, recentIds) {
        StudioLookCatalog.filterLooks(
            customPresets = customPresets,
            category = selectedCategory,
            favoriteIds = favoriteIds,
            recentIds = recentIds
        )
    }

    Surface(
        color = colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_looks_strip")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Header: active look attribution + Save + Reset + Done
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = activeLook?.lookName ?: stringResource(R.string.editor_looks_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeLook != null) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = accent.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.55f))
                        ) {
                            Text(
                                text = StudioLookEngine.formatStrengthPercent(activeLook.strength),
                                style = MonoBadgeStyle,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = onOpenSavePreset,
                        enabled = canSaveCustomPreset,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("editor_looks_save_preset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = stringResource(R.string.editor_looks_save_current),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }

                    IconButton(
                        onClick = onOpenPackManager,
                        modifier = Modifier.testTag("editor_looks_pack_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ImportExport,
                            contentDescription = stringResource(R.string.editor_looks_pack_backup),
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    if (activeLook != null) {
                        IconButton(
                            onClick = onClearLook,
                            modifier = Modifier.testTag("editor_looks_reset_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestartAlt,
                                contentDescription = stringResource(R.string.editor_looks_reset),
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    Surface(
                        onClick = onDone,
                        shape = RoundedCornerShape(999.dp),
                        color = accent,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("editor_looks_done_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = colorScheme.onPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = stringResource(R.string.editor_looks_done),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = colorScheme.onPrimary
                            )
                        }
                    }
                }
            }

            // Style Pack category chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = false,
                    onClick = onOpenImportLookCode,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.editor_look_import_chip),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colorScheme.surfaceContainer,
                        labelColor = accent,
                        iconColor = accent
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = false,
                        borderColor = accent.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("editor_looks_import_code_button")
                )
                LookPackCategory.uiStripCategories.forEach { cat ->
                    val label = when {
                        cat == LookPackCategory.CUSTOM && customPresets.isNotEmpty() ->
                            "${cat.label} (${customPresets.size})"
                        cat == LookPackCategory.FAVORITES && favoriteIds.isNotEmpty() ->
                            "${cat.label} (${favoriteIds.size})"
                        cat == LookPackCategory.RECENT && recentIds.isNotEmpty() ->
                            "${cat.label} (${recentIds.size})"
                        else -> cat.label
                    }
                    val selected = selectedCategory == cat
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectCategory(cat) },
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent.copy(alpha = 0.18f),
                            selectedLabelColor = colorScheme.onSurface,
                            containerColor = colorScheme.surfaceContainer,
                            labelColor = colorScheme.onSurfaceVariant
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = colorScheme.outlineVariant,
                            selectedBorderColor = accent.copy(alpha = 0.7f)
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("look_pack_cat_${cat.name.lowercase(Locale.US)}")
                    )
                }
            }

            // Look Strength slider (0%..150%) when a look is active
            if (activeLook != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.editor_looks_strength),
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = activeLook.strength.coerceIn(
                            StudioLookEngine.MIN_LOOK_STRENGTH,
                            StudioLookEngine.MAX_LOOK_STRENGTH
                        ),
                        onValueChange = onStrengthChange,
                        valueRange = StudioLookEngine.MIN_LOOK_STRENGTH..StudioLookEngine.MAX_LOOK_STRENGTH,
                        colors = SliderDefaults.colors(
                            thumbColor = accent,
                            activeTrackColor = accent,
                            inactiveTrackColor = colorScheme.surfaceContainerHighest
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("editor_look_strength_slider")
                    )
                    Surface(
                        onClick = { onStrengthChange(StudioLookEngine.DEFAULT_LOOK_STRENGTH) },
                        shape = RoundedCornerShape(8.dp),
                        color = colorScheme.surfaceContainerHigh,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text(
                            text = StudioLookEngine.formatStrengthPercent(activeLook.strength),
                            style = MonoSpecStyle,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Filmstrip of looks & custom presets
            val emptyMessageRes = when {
                selectedCategory == LookPackCategory.CUSTOM && visibleLooks.isEmpty() ->
                    R.string.editor_looks_empty_custom
                selectedCategory == LookPackCategory.FAVORITES && visibleLooks.isEmpty() ->
                    R.string.editor_looks_empty_favorites
                selectedCategory == LookPackCategory.RECENT && visibleLooks.isEmpty() ->
                    R.string.editor_looks_empty_recent
                else -> null
            }
            if (emptyMessageRes != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(emptyMessageRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_looks_carousel")
                ) {
                    item(key = "look_neutral") {
                        LookNeutralCard(
                            isSelected = activeLook == null,
                            photoBitmap = photoBitmap,
                            onClick = onClearLook
                        )
                    }
                    items(visibleLooks, key = { it.id }) { look ->
                        LookPresetCard(
                            look = look,
                            isSelected = activeLook?.lookId == look.id,
                            isFavorite = favoriteIds.contains(look.id),
                            photoBitmap = photoBitmap,
                            onClick = { onApplyLook(look) },
                            onToggleFavorite = { onToggleFavorite(look.id) },
                            onManageCustom = if (!look.isBuiltIn) {
                                { onManageCustomPreset(look) }
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LookNeutralCard(
    isSelected: Boolean,
    photoBitmap: Bitmap? = null,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = colorScheme.primary
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) accent.copy(alpha = 0.16f) else colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, if (isSelected) accent else colorScheme.outlineVariant),
        modifier = Modifier
            .width(92.dp)
            .height(118.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("look_card_neutral")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                colorScheme.outline,
                                colorScheme.onSurfaceVariant,
                                colorScheme.surfaceContainerHighest
                            )
                        )
                    )
            ) {
                if (photoBitmap != null && !photoBitmap.isRecycled) {
                    Image(
                        bitmap = photoBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.editor_looks_none),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Text(
                text = stringResource(R.string.editor_looks_none),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    lineHeight = 13.sp
                ),
                color = if (isSelected) accent else colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(R.string.editor_look_raw_tag),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LookPresetCard(
    look: StudioLookPreset,
    isSelected: Boolean,
    isFavorite: Boolean,
    photoBitmap: Bitmap?,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onManageCustom: (() -> Unit)?
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val accent = colorScheme.primary
    val haptics = LocalHapticFeedback.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) accent.copy(alpha = 0.16f) else colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, if (isSelected) accent else colorScheme.outlineVariant),
        modifier = Modifier
            .width(108.dp)
            .height(118.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onToggleFavorite()
                }
            )
            .testTag("look_card_${look.id}")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    LookThumbnailPreview(
                        look = look,
                        photoBitmap = photoBitmap,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                    )
                    if (isFavorite && onManageCustom != null) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(4.dp)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(studioColors.photoScrim),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = stringResource(R.string.editor_looks_favorite_remove),
                                tint = Color(0xFFFFC857),
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
                Text(
                    text = look.name,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        lineHeight = 13.sp
                    ),
                    color = colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (look.isBuiltIn) {
                        look.category.label
                    } else {
                        stringResource(R.string.editor_look_custom_tag)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                    color = if (!look.isBuiltIn) studioColors.maskCyan else colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (onManageCustom != null) {
                IconButton(
                    onClick = onManageCustom,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .testTag("look_manage_${look.id}")
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(studioColors.photoScrim),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreHoriz,
                            contentDescription = stringResource(R.string.editor_looks_manage_desc),
                            tint = studioColors.photoOnScrim,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onToggleFavorite)
                        .padding(6.dp)
                        .testTag("look_fav_${look.id}"),
                    contentAlignment = Alignment.TopEnd
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(studioColors.photoScrim.copy(alpha = 0.65f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                            contentDescription = stringResource(
                                if (isFavorite) R.string.editor_looks_favorite_remove
                                else R.string.editor_looks_favorite_add
                            ),
                            tint = if (isFavorite) Color(0xFFFFC857) else studioColors.photoOnScrim,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LookThumbnailPreview(
    look: StudioLookPreset,
    photoBitmap: Bitmap?,
    modifier: Modifier = Modifier
) {
    var rendered by remember(photoBitmap, look.id) {
        mutableStateOf(photoBitmap?.let { StudioLookThumbnailEngine.getCachedThumbnail(it, look.id) })
    }
    LaunchedEffect(photoBitmap, look.id) {
        val src = photoBitmap ?: return@LaunchedEffect
        if (src.isRecycled || rendered != null) return@LaunchedEffect
        val bmp = withContext(Dispatchers.Default) {
            StudioLookThumbnailEngine.renderThumbnail(src, look)
        }
        rendered = bmp
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(look.swatch.shadowArgb),
                        Color(look.swatch.midtoneArgb),
                        Color(look.swatch.highlightArgb)
                    )
                )
            )
    ) {
        val bmp = rendered
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = look.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun LookSwatchStrip(
    swatch: LookPreviewSwatch,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(swatch.shadowArgb),
                        Color(swatch.midtoneArgb),
                        Color(swatch.highlightArgb)
                    )
                )
            )
    )
}
