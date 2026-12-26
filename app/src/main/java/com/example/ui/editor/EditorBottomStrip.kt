package com.example.ui.editor

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoSpecStyle
import java.util.Locale

/**
 * Snapseed-style single-row horizontal strip (~96dp tall) sliding smoothly above the 3-tab
 * bottom bar so the photo stays large and visible at all times.
 */
@Composable
fun EditorBottomStrip(
    activeStrip: EditorBottomStripTab,
    graph: EditGraph,
    selectedNode: EditNode?,
    activeLook: ActiveLookMetadata?,
    customPresets: List<StudioLookPreset>,
    favoriteIds: Set<String> = emptySet(),
    recentIds: List<String> = emptyList(),
    selectedLookCategory: LookPackCategory = LookPackCategory.ALL,
    hasAiModel: Boolean,
    activeLayerId: String? = null,
    activeToolId: StudioToolId? = null,
    pinnedToolIds: List<StudioToolId> = StudioToolCatalog.defaultPinnedToolIds,
    photoBitmap: Bitmap? = null,
    onSelectLayer: (String?) -> Unit = {},
    onNewLayerClick: () -> Unit = {},
    onRenameLayer: (String) -> Unit = {},
    onToggleLayerInvert: (String) -> Unit = {},
    onToggleLayerVisibility: (String) -> Unit = {},
    onOpenLayerOpacity: (String) -> Unit = {},
    onEditLayerMask: (String) -> Unit = {},
    onDuplicateLayer: (String) -> Unit = {},
    onRequestDeleteLayer: (String) -> Unit = {},
    onReorderLayers: (Int, Int) -> Unit = { _, _ -> },
    onGlobalOnlyBlocked: () -> Unit = {},
    onSelectTool: (EditNodeKind) -> Unit,
    onSelectToolById: (StudioToolId) -> Unit = { onSelectTool(it.defaultNodeKind) },
    onExpandToolGrid: () -> Unit,
    onCustomizeStrip: () -> Unit = {},
    onSelectLookCategory: (LookPackCategory) -> Unit = {},
    onApplyLook: (StudioLookPreset) -> Unit,
    onToggleFavoriteLook: (String) -> Unit = {},
    onLookStrengthChange: (Float) -> Unit = {},
    onSaveCurrentLook: () -> Unit = {},
    onClearLook: () -> Unit,
    onOpenFullStyles: () -> Unit,
    onExportFullRes: () -> Unit,
    onShare: () -> Unit,
    onSaveCopy: () -> Unit,
    onBatchExport: () -> Unit,
    onExportPxe: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current

    AnimatedVisibility(
        visible = activeStrip != EditorBottomStripTab.NONE,
        enter = slideInVertically(animationSpec = tween(200)) { it } + fadeIn(animationSpec = tween(200)),
        exit = slideOutVertically(animationSpec = tween(200)) { it } + fadeOut(animationSpec = tween(200)),
        modifier = modifier.fillMaxWidth()
    ) {
        Surface(
            color = colorScheme.surfaceContainerLow,
            contentColor = colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("editor_bottom_strip_${activeStrip.name.lowercase(Locale.US)}")
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(color = studioColors.overlayBorder.copy(alpha = 0.7f))
                when (activeStrip) {
                    EditorBottomStripTab.TOOLS -> {
                        ToolsHorizontalStrip(
                            graph = graph,
                            selectedNode = selectedNode,
                            activeToolId = activeToolId,
                            pinnedToolIds = pinnedToolIds,
                            hasAiModel = hasAiModel,
                            activeLayerId = activeLayerId,
                            onSelectToolById = onSelectToolById,
                            onGlobalOnlyBlocked = onGlobalOnlyBlocked,
                            onExpandToolGrid = onExpandToolGrid,
                            onCustomizeStrip = onCustomizeStrip
                        )
                    }
                    EditorBottomStripTab.LAYERS -> {
                        LayersHorizontalStrip(
                            layers = graph.layers,
                            activeLayerId = activeLayerId,
                            photoBitmap = photoBitmap,
                            onSelectLayer = onSelectLayer,
                            onNewLayerClick = onNewLayerClick,
                            onRenameLayer = onRenameLayer,
                            onToggleInvert = onToggleLayerInvert,
                            onToggleVisibility = onToggleLayerVisibility,
                            onOpenOpacity = onOpenLayerOpacity,
                            onEditMask = onEditLayerMask,
                            onDuplicateLayer = onDuplicateLayer,
                            onRequestDelete = onRequestDeleteLayer,
                            onReorderLayers = onReorderLayers
                        )
                    }
                    EditorBottomStripTab.STYLES -> {
                        StylesHorizontalStrip(
                            activeLook = activeLook,
                            selectedCategory = selectedLookCategory,
                            customPresets = customPresets,
                            favoriteIds = favoriteIds,
                            recentIds = recentIds,
                            photoBitmap = photoBitmap,
                            onSelectCategory = onSelectLookCategory,
                            onApplyLook = onApplyLook,
                            onToggleFavorite = onToggleFavoriteLook,
                            onStrengthChange = onLookStrengthChange,
                            onSaveCurrentLook = onSaveCurrentLook,
                            onClearLook = onClearLook,
                            onOpenFullStyles = onOpenFullStyles
                        )
                    }
                    EditorBottomStripTab.EXPORT -> {
                        ExportHorizontalStrip(
                            onExportFullRes = onExportFullRes,
                            onShare = onShare,
                            onSaveCopy = onSaveCopy,
                            onBatchExport = onBatchExport,
                            onExportPxe = onExportPxe
                        )
                    }
                    EditorBottomStripTab.NONE -> Unit
                }
            }
        }
    }
}

@Composable
private fun ToolsHorizontalStrip(
    graph: EditGraph,
    selectedNode: EditNode?,
    activeToolId: StudioToolId?,
    pinnedToolIds: List<StudioToolId>,
    hasAiModel: Boolean,
    activeLayerId: String?,
    onSelectToolById: (StudioToolId) -> Unit,
    onGlobalOnlyBlocked: () -> Unit,
    onExpandToolGrid: () -> Unit,
    onCustomizeStrip: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val studioColors = LocalStudioColors.current
    val stripTools = remember(pinnedToolIds) { StudioToolCatalog.resolveStripTools(pinnedToolIds) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(96.dp)
            .pointerInput(Unit) {
                var accumDy = 0f
                var triggered = false
                detectVerticalDragGestures(
                    onDragStart = {
                        accumDy = 0f
                        triggered = false
                    },
                    onVerticalDrag = { _, dragAmount ->
                        if (!triggered) {
                            accumDy += dragAmount
                            if (accumDy < -56f) {
                                triggered = true
                                onExpandToolGrid()
                            }
                        }
                    }
                )
            }
            .testTag("editor_tools_strip"),
        contentAlignment = Alignment.Center
    ) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            items(stripTools, key = { it.id.name }) { tool ->
                val isGlobalBlocked = activeLayerId != null && EditLayer.isGlobalOnly(tool.kind)
                val existingNode = if (isGlobalBlocked) null else graph.findNodeOnLayer(tool.kind, activeLayerId)
                val isActive = !isGlobalBlocked && (
                    if (activeToolId != null) {
                        activeToolId == tool.id && selectedNode?.layerId == activeLayerId
                    } else {
                        selectedNode?.kind == tool.kind && selectedNode.layerId == activeLayerId
                    }
                    )
                val isEdited = existingNode != null && EditorGestureEngine.isNodeEdited(existingNode)
                val hasMask = existingNode?.hasAnyMask == true
                val label = stringResource(tool.labelRes)

                Box(
                    modifier = Modifier
                        .widthIn(min = 68.dp, max = 88.dp)
                        .alpha(if (isGlobalBlocked) 0.42f else 1f)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isActive) accent.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable {
                            if (isGlobalBlocked) onGlobalOnlyBlocked() else onSelectToolById(tool.id)
                        }
                        .padding(horizontal = 4.dp, vertical = 8.dp)
                        .testTag("strip_tool_${tool.id.name.lowercase(Locale.US)}"),
                    contentAlignment = Alignment.Center
                ) {
                    if (isEdited || hasMask) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 0.dp, end = 6.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (hasMask) studioColors.maskCyan else accent)
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = iconForToolId(tool.id),
                            contentDescription = label,
                            tint = if (isActive) accent else onSurface,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                lineHeight = 12.5.sp,
                                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (isActive) accent else onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            softWrap = true
                        )
                        if (isGlobalBlocked) {
                            Text(
                                text = stringResource(R.string.editor_common_layer_photo),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    lineHeight = 10.sp
                                ),
                                color = onSurfaceVariant.copy(alpha = 0.85f),
                                textAlign = TextAlign.Center,
                                maxLines = 1
                            )
                        } else if (tool.kind == EditNodeKind.AI_RESTORE && !hasAiModel) {
                            Text(
                                text = stringResource(R.string.editor_ai_restore_classic_short),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    lineHeight = 10.sp
                                ),
                                color = onSurfaceVariant.copy(alpha = 0.8f),
                                textAlign = TextAlign.Center,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
            item(key = "strip_tool_customize") {
                val customizeLabel = stringResource(R.string.editor_customize_strip_button)
                Box(
                    modifier = Modifier
                        .widthIn(min = 68.dp, max = 88.dp)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f))
                        .clickable(onClick = onCustomizeStrip)
                        .padding(horizontal = 4.dp, vertical = 8.dp)
                        .testTag("strip_tool_customize"),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = customizeLabel,
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = customizeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                lineHeight = 12.5.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = accent,
                            textAlign = TextAlign.Center,
                            softWrap = true
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StylesHorizontalStrip(
    activeLook: ActiveLookMetadata?,
    selectedCategory: LookPackCategory,
    customPresets: List<StudioLookPreset>,
    favoriteIds: Set<String>,
    recentIds: List<String>,
    photoBitmap: Bitmap?,
    onSelectCategory: (LookPackCategory) -> Unit,
    onApplyLook: (StudioLookPreset) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onStrengthChange: (Float) -> Unit,
    onSaveCurrentLook: () -> Unit,
    onClearLook: () -> Unit,
    onOpenFullStyles: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val haptics = LocalHapticFeedback.current
    val visibleLooks = remember(selectedCategory, customPresets, favoriteIds, recentIds) {
        StudioLookCatalog.filterLooks(
            customPresets = customPresets,
            category = selectedCategory,
            favoriteIds = favoriteIds,
            recentIds = recentIds
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("editor_styles_strip"),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        // Strength slider directly above strip when a look is active
        if (activeLook != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = activeLook.lookName,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 96.dp)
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
                        .testTag("strip_look_strength_slider")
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
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }
        }

        // Category chips row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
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
                        .testTag("strip_look_cat_${cat.name.lowercase(Locale.US)}")
                )
            }
        }

        // Lazy horizontal filmstrip of photo-preview thumbnails
        val emptyMsgRes = when {
            selectedCategory == LookPackCategory.FAVORITES && visibleLooks.isEmpty() ->
                R.string.editor_looks_empty_favorites
            selectedCategory == LookPackCategory.RECENT && visibleLooks.isEmpty() ->
                R.string.editor_looks_empty_recent
            selectedCategory == LookPackCategory.CUSTOM && visibleLooks.isEmpty() ->
                R.string.editor_looks_empty_custom
            else -> null
        }

        if (emptyMsgRes != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(emptyMsgRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
            ) {
                item(key = "strip_look_original") {
                    val isSelected = activeLook == null
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) accent.copy(alpha = 0.16f) else colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, if (isSelected) accent else colorScheme.outlineVariant),
                        modifier = Modifier
                            .width(80.dp)
                            .height(104.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onClearLook)
                            .testTag("strip_look_original")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(64.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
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
                                    lineHeight = 12.5.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (isSelected) accent else colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                items(visibleLooks, key = { it.id }) { look ->
                    val isSelected = activeLook?.lookId == look.id
                    val isFavorite = favoriteIds.contains(look.id)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) accent.copy(alpha = 0.16f) else colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, if (isSelected) accent else colorScheme.outlineVariant),
                        modifier = Modifier
                            .width(88.dp)
                            .height(104.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .combinedClickable(
                                onClick = { onApplyLook(look) },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleFavorite(look.id)
                                }
                            )
                            .testTag("strip_look_${look.id}")
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(5.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                LookThumbnailPreview(
                                    look = look,
                                    photoBitmap = photoBitmap,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(64.dp)
                                )
                                Text(
                                    text = look.name,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        lineHeight = 12.5.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (isSelected) accent else colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isFavorite) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .background(studioColors.photoScrim.copy(alpha = 0.72f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Star,
                                        contentDescription = stringResource(R.string.editor_looks_favorite_remove),
                                        tint = Color(0xFFFFC857),
                                        modifier = Modifier.size(10.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "strip_look_save_current") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, colorScheme.outlineVariant),
                        modifier = Modifier
                            .width(80.dp)
                            .height(104.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onSaveCurrentLook)
                            .testTag("strip_look_save_current")
                    ) {
                        Column(
                            modifier = Modifier.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(R.string.editor_looks_save_current),
                                tint = accent,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.editor_looks_save_current),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    lineHeight = 12.5.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                item(key = "strip_look_more_packs") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, colorScheme.outlineVariant),
                        modifier = Modifier
                            .width(78.dp)
                            .height(104.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenFullStyles)
                            .testTag("strip_look_more_packs")
                    ) {
                        Column(
                            modifier = Modifier.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = stringResource(R.string.editor_strip_styles_more),
                                tint = accent,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.editor_strip_styles_more),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    lineHeight = 12.5.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportHorizontalStrip(
    onExportFullRes: () -> Unit,
    onShare: () -> Unit,
    onSaveCopy: () -> Unit,
    onBatchExport: () -> Unit,
    onExportPxe: () -> Unit
) {
    val actions = listOf(
        Triple(Icons.Outlined.Download, R.string.editor_strip_export_full, "strip_export_full" to onExportFullRes),
        Triple(Icons.Rounded.Share, R.string.editor_strip_export_share, "strip_export_share" to onShare),
        Triple(Icons.Outlined.FileCopy, R.string.editor_strip_export_copy, "strip_export_copy" to onSaveCopy),
        Triple(Icons.Outlined.Collections, R.string.editor_strip_export_batch, "strip_export_batch" to onBatchExport),
        Triple(Icons.Outlined.Description, R.string.editor_strip_export_pxe, "strip_export_pxe" to onExportPxe)
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(96.dp)
            .testTag("editor_export_strip"),
        contentAlignment = Alignment.Center
    ) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            items(actions, key = { it.third.first }) { (icon, labelRes, tagAndAction) ->
                ExportStripActionItem(
                    icon = icon,
                    label = stringResource(labelRes),
                    onClick = tagAndAction.second,
                    modifier = Modifier.testTag(tagAndAction.first)
                )
            }
        }
    }
}

@Composable
private fun ExportStripActionItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .widthIn(min = 72.dp, max = 86.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = colorScheme.onSurface,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Medium
            ),
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            softWrap = true
        )
    }
}
