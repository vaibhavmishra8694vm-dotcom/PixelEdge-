package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.R
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-Kotlin helper operations for editing a pinned tool list without Android dependencies.
 */
object ToolStripEditorLogic {
    fun togglePin(current: List<StudioToolId>, toolId: StudioToolId): List<StudioToolId> {
        val visibleIds = StudioToolCatalog.tools.map { it.id }.toSet()
        if (toolId !in visibleIds) return current
        return if (toolId in current) {
            if (current.size <= 1) current else current.filterNot { it == toolId }
        } else {
            current + toolId
        }
    }

    fun move(current: List<StudioToolId>, fromIndex: Int, toIndex: Int): List<StudioToolId> {
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) {
            return current
        }
        val copy = current.toMutableList()
        val item = copy.removeAt(fromIndex)
        copy.add(toIndex, item)
        return copy
    }
}

/**
 * Bottom sheet allowing the user to pin, unpin, reorder (via drag or move arrows), and reset
 * the quick-access tools shown in the bottom Tools horizontal strip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomizeToolStripSheet(
    visible: Boolean,
    pinnedToolIds: List<StudioToolId>,
    onSavePinnedToolIds: (List<StudioToolId>) -> Unit,
    onResetToDefault: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current

    var draftPinned by remember(pinnedToolIds) {
        mutableStateOf(
            StudioToolCatalog.resolveStripTools(pinnedToolIds).map { it.id }
        )
    }
    var selectedReorderId by remember { mutableStateOf<StudioToolId?>(null) }
    var draggingIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    val chipStepPx = remember(density) { with(density) { 86.dp.toPx() } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surfaceContainerLow,
        contentColor = colorScheme.onSurface,
        modifier = Modifier.testTag("customize_tool_strip_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 14.dp)
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.editor_customize_strip_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.editor_customize_strip_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = {
                        draftPinned = StudioToolCatalog.defaultPinnedToolIds
                        selectedReorderId = null
                        onResetToDefault()
                    },
                    modifier = Modifier.testTag("customize_strip_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.editor_customize_strip_reset),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }

            // Pinned tools horizontal row (drag-to-reorder + arrow controls)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.editor_customize_strip_pinned, draftPinned.size),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = colorScheme.surfaceContainerHigh
                    ) {
                        Text(
                            text = "${draftPinned.size}/${StudioToolCatalog.tools.size}",
                            style = MonoBadgeStyle,
                            color = colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                val selIdx = selectedReorderId?.let { draftPinned.indexOf(it) } ?: -1
                if (selIdx >= 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                val next = ToolStripEditorLogic.move(draftPinned, selIdx, selIdx - 1)
                                draftPinned = next
                                onSavePinnedToolIds(next)
                            },
                            enabled = selIdx > 0,
                            modifier = Modifier.testTag("customize_strip_move_left")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                contentDescription = stringResource(R.string.editor_customize_strip_move_left),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                val next = ToolStripEditorLogic.move(draftPinned, selIdx, selIdx + 1)
                                draftPinned = next
                                onSavePinnedToolIds(next)
                            },
                            enabled = selIdx < draftPinned.lastIndex,
                            modifier = Modifier.testTag("customize_strip_move_right")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = stringResource(R.string.editor_customize_strip_move_right),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, studioColors.overlayBorder.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("customize_strip_pinned_row")
                ) {
                    itemsIndexed(
                        items = draftPinned,
                        key = { _, id -> "pinned_${id.name}" }
                    ) { index, toolId ->
                        val descriptor = remember(toolId) { StudioToolCatalog.descriptorForId(toolId) }
                        if (descriptor != null) {
                            val label = stringResource(descriptor.labelRes)
                            val isSelected = selectedReorderId == toolId
                            val isDragging = draggingIndex == index
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected || isDragging) {
                                    colorScheme.primary.copy(alpha = 0.16f)
                                } else {
                                    colorScheme.surfaceContainerHigh
                                },
                                border = BorderStroke(
                                    width = if (isSelected || isDragging) 1.5.dp else 1.dp,
                                    color = if (isSelected || isDragging) colorScheme.primary else colorScheme.outlineVariant
                                ),
                                modifier = Modifier
                                    .widthIn(min = 76.dp, max = 92.dp)
                                    .zIndex(if (isDragging) 2f else 0f)
                                    .offset {
                                        if (isDragging) IntOffset(dragOffsetX.roundToInt(), 0)
                                        else IntOffset.Zero
                                    }
                                    .minimumInteractiveComponentSize()
                                    .pointerInput(draftPinned, toolId) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = {
                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                draggingIndex = draftPinned.indexOf(toolId)
                                                selectedReorderId = toolId
                                                dragOffsetX = 0f
                                            },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                dragOffsetX += dragAmount.x
                                                val currentIdx = draggingIndex
                                                if (currentIdx >= 0 && chipStepPx > 0f) {
                                                    if (dragOffsetX > chipStepPx * 0.65f && currentIdx < draftPinned.lastIndex) {
                                                        draftPinned = ToolStripEditorLogic.move(draftPinned, currentIdx, currentIdx + 1)
                                                        draggingIndex = currentIdx + 1
                                                        dragOffsetX -= chipStepPx
                                                    } else if (dragOffsetX < -chipStepPx * 0.65f && currentIdx > 0) {
                                                        draftPinned = ToolStripEditorLogic.move(draftPinned, currentIdx, currentIdx - 1)
                                                        draggingIndex = currentIdx - 1
                                                        dragOffsetX += chipStepPx
                                                    }
                                                }
                                            },
                                            onDragEnd = {
                                                draggingIndex = -1
                                                dragOffsetX = 0f
                                                onSavePinnedToolIds(draftPinned)
                                            },
                                            onDragCancel = {
                                                draggingIndex = -1
                                                dragOffsetX = 0f
                                            }
                                        )
                                    }
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        selectedReorderId = if (isSelected) null else toolId
                                    }
                                    .testTag("customize_pinned_${toolId.name.lowercase(Locale.US)}")
                            ) {
                                Box(modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)) {
                                    Icon(
                                        imageVector = Icons.Rounded.DragIndicator,
                                        contentDescription = null,
                                        tint = colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .size(12.dp)
                                    )
                                    if (draftPinned.size > 1) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .clip(CircleShape)
                                                .clickable {
                                                    val next = ToolStripEditorLogic.togglePin(draftPinned, toolId)
                                                    if (selectedReorderId == toolId) selectedReorderId = null
                                                    draftPinned = next
                                                    onSavePinnedToolIds(next)
                                                }
                                                .padding(2.dp)
                                                .testTag("customize_unpin_${toolId.name.lowercase(Locale.US)}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = stringResource(R.string.editor_customize_strip_remove, label),
                                                tint = colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Icon(
                                            imageVector = iconForToolId(toolId),
                                            contentDescription = label,
                                            tint = if (isSelected) colorScheme.primary else colorScheme.onSurface,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 10.sp,
                                                lineHeight = 12.sp,
                                                fontWeight = FontWeight.Medium
                                            ),
                                            color = colorScheme.onSurface,
                                            textAlign = TextAlign.Center,
                                            maxLines = 2
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (draftPinned.size == 1) {
                Text(
                    text = stringResource(R.string.editor_customize_strip_min_one),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(color = colorScheme.outlineVariant)

            Text(
                text = stringResource(R.string.editor_customize_strip_all_tools),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurface
            )

            // Full 33-tool grid to pin / unpin
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .testTag("customize_strip_all_grid")
            ) {
                items(StudioToolCatalog.tools, key = { it.id.name }) { tool ->
                    val isPinned = tool.id in draftPinned
                    val label = stringResource(tool.labelRes)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isPinned) {
                            colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isPinned) colorScheme.primary else colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                val next = ToolStripEditorLogic.togglePin(draftPinned, tool.id)
                                if (tool.id !in next && selectedReorderId == tool.id) {
                                    selectedReorderId = null
                                }
                                draftPinned = next
                                onSavePinnedToolIds(next)
                            }
                            .testTag("customize_grid_${tool.id.name.lowercase(Locale.US)}")
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 10.dp)
                        ) {
                            Icon(
                                imageVector = if (isPinned) Icons.Rounded.CheckCircle else Icons.Rounded.Add,
                                contentDescription = null,
                                tint = if (isPinned) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(14.dp)
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = iconForToolId(tool.id),
                                    contentDescription = label,
                                    tint = if (isPinned) colorScheme.primary else colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        lineHeight = 12.sp,
                                        fontWeight = if (isPinned) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    softWrap = true
                                )
                            }
                        }
                    }
                }
            }

            Button(
                onClick = {
                    onSavePinnedToolIds(draftPinned)
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("customize_strip_done_button")
            ) {
                Text(stringResource(R.string.editor_customize_strip_done))
            }
        }
    }
}
