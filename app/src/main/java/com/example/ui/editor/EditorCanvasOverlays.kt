package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.FilterTiltShift
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.graph.DraftRecoverySource
import com.example.core.graph.EditHistoryState
import com.example.core.graph.EditNode
import com.example.core.imaging.CurveChannel
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Minimal photo-first top bar: Back, Undo, Redo, Compare, Help (?), and More overflow menu.
 * Secondary utilities (Layers, Mask, Auto-Tone, Snapshots, Pin Draft, Photo Info, view toggles)
 * live inside the labeled overflow menu so the photo stays unobstructed.
 */
@Composable
fun EditorFloatingTopBar(
    historyState: EditHistoryState,
    hasReadyImage: Boolean,
    isDraftPinned: Boolean,
    draftSaveStatus: DraftAutoSaveStatus = DraftAutoSaveStatus.IDLE,
    activeLayerCount: Int = 0,
    showGridOverlay: Boolean = false,
    showTelemetryHud: Boolean = false,
    interactionMode: EditorInteractionMode = EditorInteractionMode.TUNE,
    isCurveNodeSelected: Boolean = false,
    showCurveMiniGraph: Boolean = false,
    isZoomed: Boolean = false,
    hasCopiedEdits: Boolean = false,
    activeContextTitle: String? = null,
    showToolLayersButton: Boolean = false,
    toolMaskCount: Int = 0,
    onOpenToolLayers: () -> Unit = {},
    onNavigateBack: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onHoldCompareChanged: (Boolean) -> Unit,
    onToggleCompare: () -> Unit,
    onOpenHelp: () -> Unit = {},
    onOpenLayers: () -> Unit = {},
    onOpenMask: () -> Unit = {},
    onApplyAutoTone: () -> Unit = {},
    onCopyEdits: () -> Unit = {},
    onPasteEdits: () -> Unit = {},
    onSyncEdits: () -> Unit = {},
    onOpenSnapshots: () -> Unit,
    onTogglePinDraft: () -> Unit,
    onOpenExif: () -> Unit,
    onToggleGrid: () -> Unit = {},
    onToggleHud: () -> Unit = {},
    onToggleInteractionMode: () -> Unit = {},
    onToggleCurveMiniGraph: () -> Unit = {},
    onResetViewport: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val compareContentDesc = stringResource(R.string.editor_hold_compare)
    val latestHoldCompareChanged = rememberUpdatedState(onHoldCompareChanged)
    val latestToggleCompare = rememberUpdatedState(onToggleCompare)
    var moreMenuExpanded by remember { mutableStateOf(false) }
    val colorScheme = MaterialTheme.colorScheme
    val onSurface = colorScheme.onSurface
    val onSurfaceVariant = colorScheme.onSurfaceVariant
    val disabledTint = colorScheme.onSurface.copy(alpha = 0.38f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(colorScheme.surfaceContainerLowest)
            .statusBarsPadding()
            .displayCutoutPadding()
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .testTag("editor_floating_top_bar")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false)
            ) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.testTag("editor_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = onSurface
                    )
                }
                if (hasReadyImage) {
                    IconButton(
                        onClick = onUndo,
                        enabled = historyState.canUndo,
                        modifier = Modifier.testTag("editor_undo_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = stringResource(R.string.editor_undo),
                            tint = if (historyState.canUndo) onSurface else disabledTint
                        )
                    }
                    IconButton(
                        onClick = onRedo,
                        enabled = historyState.canRedo,
                        modifier = Modifier.testTag("editor_redo_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Redo,
                            contentDescription = stringResource(R.string.editor_redo),
                            tint = if (historyState.canRedo) onSurface else disabledTint
                        )
                    }
                    if (!activeContextTitle.isNullOrBlank()) {
                        Text(
                            text = activeContextTitle,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(start = 4.dp, end = 6.dp)
                                .weight(1f, fill = false)
                                .testTag("editor_active_context_title")
                        )
                    } else if (draftSaveStatus == DraftAutoSaveStatus.PENDING ||
                        draftSaveStatus == DraftAutoSaveStatus.SAVED
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, colorScheme.outlineVariant),
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .weight(1f, fill = false)
                                .testTag("editor_draft_status_pill")
                        ) {
                            Text(
                                text = stringResource(
                                    if (draftSaveStatus == DraftAutoSaveStatus.PENDING) {
                                        R.string.editor_draft_status_saving
                                    } else {
                                        R.string.editor_draft_status_saved
                                    }
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (draftSaveStatus == DraftAutoSaveStatus.PENDING) {
                                    colorScheme.secondary
                                } else {
                                    onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    if (showToolLayersButton) {
                        val toolLayersDesc = if (toolMaskCount > 0) {
                            stringResource(R.string.editor_top_tool_layers_count_desc, toolMaskCount)
                        } else {
                            stringResource(R.string.editor_top_tool_layers_desc)
                        }
                        IconButton(
                            onClick = onOpenToolLayers,
                            modifier = Modifier.testTag("editor_top_tool_layers_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.Layers,
                                    contentDescription = toolLayersDesc,
                                    tint = if (toolMaskCount > 0) colorScheme.primary else onSurface,
                                    modifier = Modifier.size(22.dp)
                                )
                                if (toolMaskCount > 0) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .offset(x = 6.dp, y = (-5).dp)
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(colorScheme.primary)
                                            .testTag("editor_top_tool_layers_badge"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (toolMaskCount > 9) "9+" else toolMaskCount.toString(),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 9.sp,
                                                lineHeight = 9.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = colorScheme.onPrimary,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (hasReadyImage) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasCopiedEdits) {
                        Surface(
                            onClick = onPasteEdits,
                            shape = RoundedCornerShape(999.dp),
                            color = colorScheme.primaryContainer,
                            border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .padding(end = 2.dp)
                                .testTag("editor_edits_copied_chip")
                        ) {
                            Text(
                                text = stringResource(R.string.copy_edits_copied_chip),
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    // Hold-to-Compare button (press & hold for Original; accessible click fallback)
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .semantics {
                                contentDescription = compareContentDesc
                                role = Role.Button
                                onClick {
                                    latestToggleCompare.value()
                                    true
                                }
                            }
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    latestHoldCompareChanged.value(true)
                                    waitForUpOrCancellation()
                                    latestHoldCompareChanged.value(false)
                                }
                            }
                            .testTag("editor_hold_compare_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Compare,
                            contentDescription = null,
                            tint = if (historyState.showBeforeOriginal) {
                                colorScheme.primary
                            } else {
                                onSurface
                            }
                        )
                    }

                    IconButton(
                        onClick = onOpenHelp,
                        modifier = Modifier.testTag("editor_help_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                            contentDescription = stringResource(R.string.editor_top_help),
                            tint = onSurface
                        )
                    }

                    Box {
                        IconButton(
                            onClick = { moreMenuExpanded = true },
                            modifier = Modifier.testTag("editor_more_menu_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = stringResource(R.string.editor_top_more),
                                tint = onSurface
                            )
                        }
                        DropdownMenu(
                            expanded = moreMenuExpanded,
                            onDismissRequest = { moreMenuExpanded = false },
                            containerColor = colorScheme.surfaceContainerHigh
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.editor_more_layers_count, activeLayerCount),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Layers, contentDescription = null, tint = onSurfaceVariant)
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onOpenLayers()
                                },
                                modifier = Modifier.testTag("editor_more_layers_item")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.editor_more_mask),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Outlined.FilterTiltShift, contentDescription = null, tint = onSurfaceVariant)
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onOpenMask()
                                },
                                modifier = Modifier.testTag("editor_more_mask_item")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.editor_more_auto_tone),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, tint = onSurfaceVariant)
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onApplyAutoTone()
                                },
                                modifier = Modifier.testTag("editor_more_auto_tone_item")
                            )
                            HorizontalDivider(color = colorScheme.outlineVariant)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.editor_more_snapshots),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.BookmarkAdd,
                                        contentDescription = null,
                                        tint = if (historyState.snapshots.isNotEmpty()) {
                                            MaterialTheme.colorScheme.secondary
                                        } else {
                                            onSurfaceVariant
                                        }
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onOpenSnapshots()
                                },
                                modifier = Modifier.testTag("editor_snapshots_button")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(
                                            if (isDraftPinned) R.string.editor_more_unpin_draft
                                            else R.string.editor_more_pin_draft
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (isDraftPinned) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                                        contentDescription = null,
                                        tint = if (isDraftPinned) MaterialTheme.colorScheme.primary else onSurfaceVariant
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onTogglePinDraft()
                                },
                                modifier = Modifier.testTag("editor_pin_draft_button")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.editor_more_photo_info),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Info, contentDescription = null, tint = onSurfaceVariant)
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onOpenExif()
                                },
                                modifier = Modifier.testTag("editor_info_button")
                            )
                            HorizontalDivider(color = colorScheme.outlineVariant)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(
                                            if (interactionMode == EditorInteractionMode.TUNE) {
                                                R.string.editor_more_pan_mode
                                            } else {
                                                R.string.editor_more_tune_mode
                                            }
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (interactionMode == EditorInteractionMode.TUNE) {
                                            Icons.Outlined.OpenWith
                                        } else {
                                            Icons.Outlined.Tune
                                        },
                                        contentDescription = null,
                                        tint = onSurfaceVariant
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onToggleInteractionMode()
                                },
                                modifier = Modifier.testTag("editor_interaction_mode_button")
                            )
                            if (isCurveNodeSelected) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(R.string.editor_more_curve_graph),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = onSurface
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.ShowChart,
                                            contentDescription = null,
                                            tint = if (showCurveMiniGraph) MaterialTheme.colorScheme.primary else onSurfaceVariant
                                        )
                                    },
                                    trailingIcon = if (showCurveMiniGraph) {
                                        { Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                                    } else null,
                                    onClick = {
                                        moreMenuExpanded = false
                                        onToggleCurveMiniGraph()
                                    },
                                    modifier = Modifier.testTag("editor_curve_graph_toggle_button")
                                )
                            }
                            if (isZoomed) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(R.string.editor_more_reset_zoom),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = onSurface
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.CenterFocusStrong,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    onClick = {
                                        moreMenuExpanded = false
                                        onResetViewport()
                                    },
                                    modifier = Modifier.testTag("editor_reset_zoom_button")
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.editor_more_grid),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.GridOn,
                                        contentDescription = null,
                                        tint = if (showGridOverlay) MaterialTheme.colorScheme.primary else onSurfaceVariant
                                    )
                                },
                                trailingIcon = if (showGridOverlay) {
                                    { Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                                } else null,
                                onClick = {
                                    moreMenuExpanded = false
                                    onToggleGrid()
                                },
                                modifier = Modifier.testTag("editor_grid_toggle_button")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.editor_more_hud),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.Speed,
                                        contentDescription = null,
                                        tint = if (showTelemetryHud) MaterialTheme.colorScheme.primary else onSurfaceVariant
                                    )
                                },
                                trailingIcon = if (showTelemetryHud) {
                                    { Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                                } else null,
                                onClick = {
                                    moreMenuExpanded = false
                                    onToggleHud()
                                },
                                modifier = Modifier.testTag("editor_hud_toggle_button")
                            )
                            HorizontalDivider(color = colorScheme.outlineVariant)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.copy_edits_menu_item),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.ContentCopy,
                                        contentDescription = null,
                                        tint = onSurfaceVariant
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onCopyEdits()
                                },
                                modifier = Modifier.testTag("editor_copy_edits_menu_item")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.paste_edits_menu_item),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (hasCopiedEdits) onSurface else disabledTint
                                    )
                                },
                                enabled = hasCopiedEdits,
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.ContentPaste,
                                        contentDescription = null,
                                        tint = if (hasCopiedEdits) colorScheme.primary else disabledTint
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onPasteEdits()
                                },
                                modifier = Modifier.testTag("editor_paste_edits_menu_item")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.sync_edits_menu_item),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = onSurface
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.Sync,
                                        contentDescription = null,
                                        tint = onSurfaceVariant
                                    )
                                },
                                onClick = {
                                    moreMenuExpanded = false
                                    onSyncEdits()
                                },
                                modifier = Modifier.testTag("editor_sync_edits_menu_item")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EditorHelpDialog(
    visible: Boolean,
    onDismiss: () -> Unit
) {
    if (!visible) return
    val colorScheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colorScheme.surfaceContainerHigh,
        titleContentColor = colorScheme.onSurface,
        textContentColor = colorScheme.onSurfaceVariant,
        title = {
            Text(
                text = stringResource(R.string.editor_help_title),
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Text(
                text = stringResource(R.string.editor_help_body),
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("editor_help_got_it_button")
            ) {
                Text(
                    text = stringResource(R.string.editor_help_got_it),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    )
}

/**
 * Compact dismissible banner surfacing restored .pxe draft or recovered unsaved session state
 * with 1-tap undoable Revert and Dismiss controls.
 */
@Composable
fun EditorDraftRecoveryPill(
    recoveryBanner: DraftRecoveryBannerState,
    onRevertOriginal: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val labelRes = when (recoveryBanner.source) {
        DraftRecoverySource.PROCESS_DEATH_SESSION,
        DraftRecoverySource.CONFLICT_NEWEST_SESSION -> R.string.editor_session_recovered_banner
        DraftRecoverySource.SAVED_ROOM_DRAFT,
        DraftRecoverySource.NONE -> R.string.editor_draft_restored_banner
    }
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(1.dp, studioColors.overlayBorder),
        modifier = modifier
            .widthIn(max = 360.dp)
            .testTag("editor_draft_recovery_banner")
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = stringResource(labelRes, recoveryBanner.editedNodeCount.coerceAtLeast(1)),
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            TextButton(
                onClick = onRevertOriginal,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("editor_revert_draft_button")
            ) {
                Text(
                    text = stringResource(R.string.editor_draft_revert_original),
                    style = MaterialTheme.typography.labelMedium,
                    color = colorScheme.onSurface
                )
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("editor_dismiss_recovery_button")
            ) {
                Text(
                    text = stringResource(R.string.editor_draft_dismiss),
                    style = MaterialTheme.typography.labelMedium,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Compact floating on-canvas HUD pill showing active parameter, signed readout, bipolar bar,
 * and quick 1-tap reset for the active parameter.
 */
@Composable
fun EditorFloatingParamPill(
    node: EditNode,
    spec: AdjustableParamSpec,
    value: Float,
    isDragging: Boolean,
    onResetParam: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val accent = colorScheme.primary
    val formatted = EditorGestureEngine.formatParamValue(spec, value)
    val normValue = EditorGestureEngine.normalizedPosition(spec, value)
    val normDefault = EditorGestureEngine.normalizedDefaultPosition(spec)
    val isModified = !EditorGestureEngine.isNearDefault(spec, value)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isDragging) studioColors.overlaySurfaceElevated else studioColors.overlaySurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isDragging) accent.copy(alpha = 0.72f) else studioColors.overlayBorder
        ),
        modifier = modifier
            .widthIn(min = 210.dp, max = 320.dp)
            .testTag("editor_active_param_pill")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = spec.label.uppercase(Locale.US),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!node.isEnabled) {
                        Text(
                            text = stringResource(R.string.editor_node_disabled_tag),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.error
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatted,
                        style = MonoSpecStyle.copy(fontWeight = FontWeight.Bold),
                        color = if (isModified) accent else colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("editor_active_param_value")
                    )
                    if (isModified && !isDragging) {
                        Spacer(modifier = Modifier.width(2.dp))
                        IconButton(
                            onClick = onResetParam,
                            modifier = Modifier.testTag("editor_reset_active_param_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestartAlt,
                                contentDescription = stringResource(R.string.editor_reset_param),
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
            ) {
                val trackH = 3.dp.toPx().coerceAtLeast(2f)
                val trackTop = (size.height - trackH) / 2f
                val centerY = size.height / 2f
                val dotRadius = 4.2.dp.toPx().coerceAtMost(size.height / 2f)
                val usableW = (size.width - dotRadius * 2f).coerceAtLeast(1f)
                val trackRadius = CornerRadius(trackH / 2f, trackH / 2f)
                drawRoundRect(
                    color = colorScheme.surfaceContainerHighest,
                    topLeft = Offset(dotRadius, trackTop),
                    size = Size(usableW, trackH),
                    cornerRadius = trackRadius
                )
                val anchorX = dotRadius + normDefault * usableW
                val valueX = dotRadius + normValue * usableW
                val startX = min(anchorX, valueX)
                val endX = max(anchorX, valueX)
                if (endX - startX > 1f) {
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(startX, trackTop),
                        size = Size(endX - startX, trackH),
                        cornerRadius = trackRadius
                    )
                }
                drawCircle(
                    color = colorScheme.onSurface.copy(alpha = 0.65f),
                    radius = 2.dp.toPx(),
                    center = Offset(anchorX, centerY)
                )
                drawCircle(
                    color = studioColors.overlaySurfaceElevated,
                    radius = dotRadius,
                    center = Offset(valueX, centerY)
                )
                drawCircle(
                    color = if (isModified) accent else colorScheme.onSurface,
                    radius = (dotRadius - 1.2.dp.toPx()).coerceAtLeast(1.5f),
                    center = Offset(valueX, centerY)
                )
            }
        }
    }
}

/**
 * Snapseed-style floating vertical parameter selector overlay displayed ONLY during active
 * vertical swipe gestures on the canvas.
 */
@Composable
fun EditorVerticalParamSelectorOverlay(
    node: EditNode,
    params: List<AdjustableParamSpec>,
    selectedParamIndex: Int,
    selectedCurveChannel: CurveChannel,
    selectedSelectivePointIndex: Int = -1,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val accent = colorScheme.primary
    // Keep vertical menu compact when nodes have many parameters (e.g. Curves + Levels)
    val visibleWindow = if (params.size <= 7) {
        params.indices.toList()
    } else {
        val half = 3
        val start = (selectedParamIndex - half).coerceIn(0, (params.size - 7).coerceAtLeast(0))
        val end = (start + 6).coerceAtMost(params.lastIndex)
        (start..end).toList()
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(1.dp, studioColors.overlayBorder),
        modifier = modifier
            .widthIn(min = 224.dp, max = 280.dp)
            .heightIn(max = 320.dp)
            .testTag("editor_vertical_param_menu")
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp, horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = node.label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
            visibleWindow.forEach { idx ->
                val spec = params[idx]
                val isSelected = idx == selectedParamIndex
                val value = EditorGestureEngine.readParamValue(
                    node = node,
                    spec = spec,
                    curveChannel = selectedCurveChannel,
                    selectivePointIndex = selectedSelectivePointIndex
                )
                val formatted = EditorGestureEngine.formatParamValue(spec, value)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) accent.copy(alpha = 0.18f) else Color.Transparent,
                    border = if (isSelected) BorderStroke(1.dp, accent.copy(alpha = 0.75f)) else null
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = spec.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (isSelected) colorScheme.onSurface else colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = formatted,
                            style = MonoSpecStyle.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            ),
                            color = if (isSelected) accent else colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Floating top-center Look Strength HUD pill displayed when scrubbing Look intensity (0%–150%)
 * over the full-screen canvas.
 */
@Composable
fun EditorFloatingLookPill(
    lookName: String,
    strength: Float,
    isDragging: Boolean,
    onResetStrength: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val accent = colorScheme.primary
    val clamped = com.example.core.imaging.StudioLookEngine.clampLookStrength(strength)
    val normPos = (clamped / com.example.core.imaging.StudioLookEngine.MAX_LOOK_STRENGTH).coerceIn(0f, 1f)
    val normDefault = (1.0f / com.example.core.imaging.StudioLookEngine.MAX_LOOK_STRENGTH).coerceIn(0f, 1f)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isDragging) studioColors.overlaySurfaceElevated else studioColors.overlaySurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isDragging) accent.copy(alpha = 0.72f) else studioColors.overlayBorder
        ),
        modifier = modifier
            .widthIn(min = 216.dp, max = 320.dp)
            .testTag("editor_active_look_pill")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = lookName.uppercase(Locale.US),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = com.example.core.imaging.StudioLookEngine.formatStrengthPercent(clamped),
                        style = MonoSpecStyle.copy(fontWeight = FontWeight.Bold),
                        color = accent,
                        modifier = Modifier.testTag("editor_active_look_strength_value")
                    )
                    if (kotlin.math.abs(clamped - 1.0f) > 0.02f && !isDragging) {
                        Spacer(modifier = Modifier.width(2.dp))
                        IconButton(
                            onClick = onResetStrength,
                            modifier = Modifier.testTag("editor_reset_look_strength_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestartAlt,
                                contentDescription = stringResource(R.string.editor_looks_reset),
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
            ) {
                val trackH = 3.dp.toPx().coerceAtLeast(2f)
                val trackTop = (size.height - trackH) / 2f
                val centerY = size.height / 2f
                val dotRadius = 4.2.dp.toPx().coerceAtMost(size.height / 2f)
                val usableW = (size.width - dotRadius * 2f).coerceAtLeast(1f)
                val trackRadius = CornerRadius(trackH / 2f, trackH / 2f)
                drawRoundRect(
                    color = colorScheme.surfaceContainerHighest,
                    topLeft = Offset(dotRadius, trackTop),
                    size = Size(usableW, trackH),
                    cornerRadius = trackRadius
                )
                val valueX = dotRadius + normPos * usableW
                val fillW = (valueX - dotRadius).coerceAtLeast(1f)
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(dotRadius, trackTop),
                    size = Size(fillW, trackH),
                    cornerRadius = trackRadius
                )
                val anchorX = dotRadius + normDefault * usableW
                drawCircle(
                    color = colorScheme.onSurface.copy(alpha = 0.65f),
                    radius = 2.dp.toPx(),
                    center = Offset(anchorX, centerY)
                )
                drawCircle(
                    color = studioColors.overlaySurfaceElevated,
                    radius = dotRadius,
                    center = Offset(valueX, centerY)
                )
                drawCircle(
                    color = accent,
                    radius = (dotRadius - 1.2.dp.toPx()).coerceAtLeast(1.5f),
                    center = Offset(valueX, centerY)
                )
            }
        }
    }
}

/**
 * Centered floating vertical Look switcher displayed during vertical swipe gestures in Looks mode.
 */
@Composable
fun EditorVerticalLookSelectorOverlay(
    packTitle: String,
    looks: List<com.example.core.imaging.StudioLookPreset>,
    selectedLookId: String?,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val accent = colorScheme.primary
    val totalItems = looks.size + 1 // Index 0 = Original / Neutral
    val activeIdx = if (selectedLookId == null) {
        0
    } else {
        (looks.indexOfFirst { it.id == selectedLookId }.takeIf { it >= 0 }?.plus(1)) ?: 0
    }
    val visibleIndices = if (totalItems <= 7) {
        (0 until totalItems).toList()
    } else {
        val start = (activeIdx - 3).coerceIn(0, (totalItems - 7).coerceAtLeast(0))
        val end = (start + 6).coerceAtMost(totalItems - 1)
        (start..end).toList()
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(1.dp, studioColors.overlayBorder),
        modifier = modifier
            .widthIn(min = 232.dp, max = 290.dp)
            .heightIn(max = 320.dp)
            .testTag("editor_vertical_look_menu")
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp, horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = packTitle,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
            visibleIndices.forEach { idx ->
                val isSelected = idx == activeIdx
                val itemName = if (idx == 0) {
                    stringResource(R.string.editor_looks_none)
                } else {
                    looks[idx - 1].name
                }
                val itemTag = if (idx == 0) {
                    stringResource(R.string.editor_look_neutral_tag)
                } else {
                    val look = looks[idx - 1]
                    if (look.isBuiltIn) {
                        look.category.label.uppercase()
                    } else {
                        stringResource(R.string.editor_look_custom_tag)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) accent.copy(alpha = 0.18f) else Color.Transparent,
                    border = if (isSelected) BorderStroke(1.dp, accent.copy(alpha = 0.75f)) else null
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = itemName,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (isSelected) colorScheme.onSurface else colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = itemTag,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) accent else colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                        )
                    }
                }
            }
        }
    }
}

