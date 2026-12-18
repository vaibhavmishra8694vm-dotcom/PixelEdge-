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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.example.R
import com.example.core.graph.DraftRecoverySource
import com.example.core.graph.EditHistoryState
import com.example.core.graph.EditNode
import com.example.core.imaging.CurveChannel
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import kotlin.math.max
import kotlin.math.min

/**
 * Translucent full-bleed top control bar overlaid cleanly over the edge-to-edge photo canvas.
 */
@Composable
fun EditorFloatingTopBar(
    historyState: EditHistoryState,
    hasReadyImage: Boolean,
    isDraftPinned: Boolean,
    draftSaveStatus: DraftAutoSaveStatus = DraftAutoSaveStatus.IDLE,
    onNavigateBack: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onHoldCompareChanged: (Boolean) -> Unit,
    onToggleCompare: () -> Unit,
    onOpenSnapshots: () -> Unit,
    onTogglePinDraft: () -> Unit,
    onOpenExif: () -> Unit,
    modifier: Modifier = Modifier
) {
    val compareContentDesc = stringResource(R.string.editor_hold_compare)
    val latestHoldCompareChanged = rememberUpdatedState(onHoldCompareChanged)
    val latestToggleCompare = rememberUpdatedState(onToggleCompare)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xCC07080A), Color(0x6607080A), Color.Transparent)
                )
            )
            .statusBarsPadding()
            .displayCutoutPadding()
            .padding(horizontal = 8.dp, vertical = 4.dp)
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
                        tint = Color(0xFFF3F4F6)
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
                            tint = if (historyState.canUndo) Color(0xFFF3F4F6) else Color(0xFF525A69)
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
                            tint = if (historyState.canRedo) Color(0xFFF3F4F6) else Color(0xFF525A69)
                        )
                    }
                    if (draftSaveStatus == DraftAutoSaveStatus.PENDING ||
                        draftSaveStatus == DraftAutoSaveStatus.SAVED
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0x6611141A),
                            border = BorderStroke(1.dp, Color(0xFF282E3B)),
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
                                style = MonoBadgeStyle,
                                color = if (draftSaveStatus == DraftAutoSaveStatus.PENDING) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    Color(0xFF9AA2B1)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            if (hasReadyImage) {
                Row(verticalAlignment = Alignment.CenterVertically) {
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
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color(0xFFF3F4F6)
                            }
                        )
                    }

                    IconButton(
                        onClick = onOpenSnapshots,
                        modifier = Modifier.testTag("editor_snapshots_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.BookmarkAdd,
                            contentDescription = stringResource(R.string.editor_snapshots),
                            tint = if (historyState.snapshots.isNotEmpty()) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                Color(0xFFF3F4F6)
                            }
                        )
                    }

                    IconButton(
                        onClick = onTogglePinDraft,
                        modifier = Modifier.testTag("editor_pin_draft_button")
                    ) {
                        Icon(
                            imageVector = if (isDraftPinned) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = stringResource(R.string.editor_save_draft),
                            tint = if (isDraftPinned) MaterialTheme.colorScheme.primary else Color(0xFFF3F4F6)
                        )
                    }

                    IconButton(
                        onClick = onOpenExif,
                        modifier = Modifier.testTag("editor_info_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = stringResource(R.string.action_info),
                            tint = Color(0xFFF3F4F6)
                        )
                    }
                }
            }
        }
    }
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
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = Color(0xD911141A),
        border = BorderStroke(1.dp, Color(0xFF2D3443)),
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
                style = MonoBadgeStyle,
                color = MaterialTheme.colorScheme.primary,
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
                    color = Color(0xFFF3F4F6)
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
                    color = Color(0xFF9AA2B1)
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
    val accent = MaterialTheme.colorScheme.primary
    val formatted = EditorGestureEngine.formatParamValue(spec, value)
    val normValue = EditorGestureEngine.normalizedPosition(spec, value)
    val normDefault = EditorGestureEngine.normalizedDefaultPosition(spec)
    val isModified = !EditorGestureEngine.isNearDefault(spec, value)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isDragging) Color(0xE011141A) else Color(0xCC11141A),
        border = BorderStroke(
            width = 1.dp,
            color = if (isDragging) accent.copy(alpha = 0.72f) else Color(0xFF2D3443)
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
                        text = spec.label.uppercase(),
                        style = MonoBadgeStyle.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFFF3F4F6),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!node.isEnabled) {
                        Text(
                            text = stringResource(R.string.editor_node_disabled_tag),
                            style = MonoBadgeStyle,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatted,
                        style = MonoSpecStyle.copy(fontWeight = FontWeight.Bold),
                        color = if (isModified) accent else Color(0xFFCBD2DF),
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
                                tint = Color(0xFF9AA2B1),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
            ) {
                val trackRadius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(
                    color = Color(0xFF2B3240),
                    topLeft = Offset.Zero,
                    size = size,
                    cornerRadius = trackRadius
                )
                val startX = min(normDefault, normValue) * size.width
                val endX = max(normDefault, normValue) * size.width
                if (endX - startX > 1f) {
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(startX, 0f),
                        size = Size(endX - startX, size.height),
                        cornerRadius = trackRadius
                    )
                }
                val anchorX = normDefault * size.width
                drawCircle(
                    color = Color(0xFFE5E7EB),
                    radius = size.height * 0.72f,
                    center = Offset(anchorX, size.height / 2f)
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
    val accent = MaterialTheme.colorScheme.primary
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
        color = Color(0xDC0E1117),
        border = BorderStroke(1.dp, Color(0xFF333B4D)),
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
                text = node.label.uppercase(),
                style = MonoBadgeStyle,
                color = Color(0xFF8B95A8),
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
                    color = if (isSelected) accent.copy(alpha = 0.22f) else Color.Transparent,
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
                            color = if (isSelected) Color(0xFFF9FAFB) else Color(0xFF9AA2B1)
                        )
                        Text(
                            text = formatted,
                            style = MonoSpecStyle.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            ),
                            color = if (isSelected) accent else Color(0xFF7D8596)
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
    val accent = MaterialTheme.colorScheme.primary
    val clamped = com.example.core.imaging.StudioLookEngine.clampLookStrength(strength)
    val normPos = (clamped / com.example.core.imaging.StudioLookEngine.MAX_LOOK_STRENGTH).coerceIn(0f, 1f)
    val normDefault = (1.0f / com.example.core.imaging.StudioLookEngine.MAX_LOOK_STRENGTH).coerceIn(0f, 1f)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isDragging) Color(0xE011141A) else Color(0xCC11141A),
        border = BorderStroke(
            width = 1.dp,
            color = if (isDragging) accent.copy(alpha = 0.72f) else Color(0xFF2D3443)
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
                    text = lookName.uppercase(),
                    style = MonoBadgeStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = Color(0xFFF3F4F6),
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
                                tint = Color(0xFF9AA2B1),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
            ) {
                val trackRadius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(
                    color = Color(0xFF2B3240),
                    topLeft = Offset.Zero,
                    size = size,
                    cornerRadius = trackRadius
                )
                val fillW = (normPos * size.width).coerceAtLeast(1f)
                drawRoundRect(
                    color = accent,
                    topLeft = Offset.Zero,
                    size = Size(fillW, size.height),
                    cornerRadius = trackRadius
                )
                val anchorX = normDefault * size.width
                drawCircle(
                    color = Color(0xFFE5E7EB),
                    radius = size.height * 0.72f,
                    center = Offset(anchorX, size.height / 2f)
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
    val accent = MaterialTheme.colorScheme.primary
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
        color = Color(0xDC0E1117),
        border = BorderStroke(1.dp, Color(0xFF333B4D)),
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
                text = packTitle.uppercase(),
                style = MonoBadgeStyle,
                color = Color(0xFF8B95A8),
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
                    color = if (isSelected) accent.copy(alpha = 0.22f) else Color.Transparent,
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
                            color = if (isSelected) Color(0xFFF9FAFB) else Color(0xFF9AA2B1),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = itemTag,
                            style = MonoBadgeStyle,
                            color = if (isSelected) accent else Color(0xFF7D8596)
                        )
                    }
                }
            }
        }
    }
}

