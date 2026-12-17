package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.FilterTiltShift
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.ui.theme.MonoBadgeStyle
import kotlin.math.roundToInt

/**
 * Compact Snapseed-style floating bottom bar pinned cleanly above navigation insets:
 * - Upper micro-strip: active tool pill (tap to open Tool Hub), Tune/Pan mode toggle, curve toggle,
 *   reset zoom, grid, and telemetry HUD.
 * - Primary quick-action strip: Tools, Auto, Mask, Layers with 48dp accessible touch targets.
 */
@Composable
fun EditorCompactBottomBar(
    graph: EditGraph,
    selectedNode: EditNode?,
    isCurveNodeSelected: Boolean,
    showCurveMiniGraph: Boolean,
    interactionMode: EditorInteractionMode,
    viewport: CanvasViewportState,
    showGridOverlay: Boolean,
    showTelemetryHud: Boolean,
    isLooksMode: Boolean = false,
    onOpenToolHub: () -> Unit,
    onToggleLooksMode: () -> Unit = {},
    onApplyAuto: () -> Unit,
    onOpenMaskSheet: () -> Unit,
    onOpenLayersSheet: () -> Unit,
    onOpenExport: () -> Unit = {},
    onToggleCurveMiniGraph: () -> Unit,
    onToggleInteractionMode: () -> Unit,
    onResetViewport: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleHud: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val hasActiveMask = selectedNode?.hasActiveMask == true
    val activeLook = graph.activeLook
    val activeLayerCount = graph.nodes.count { it.isEnabled && EditorGestureEngine.isNodeEdited(it) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color(0xB807080A), Color(0xEC07080A))
                )
            )
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("editor_compact_bottom_bar"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Compact utility strip (active tool pill + mode + view toggles)
        Row(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Active tool quick pill
                Surface(
                    onClick = onOpenToolHub,
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xD9151922),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("editor_active_tool_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        selectedNode == null -> Color(0xFF6B7280)
                                        !selectedNode.isEnabled -> MaterialTheme.colorScheme.error
                                        hasActiveMask -> Color(0xFF38BDF8)
                                        else -> accent
                                    }
                                )
                        )
                        Text(
                            text = selectedNode?.label ?: stringResource(R.string.editor_action_tools),
                            style = MonoBadgeStyle,
                            color = Color(0xFFF3F4F6),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Tune / Inspect mode toggle
                Surface(
                    onClick = onToggleInteractionMode,
                    shape = RoundedCornerShape(999.dp),
                    color = if (interactionMode == EditorInteractionMode.TUNE) {
                        accent.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.22f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (interactionMode == EditorInteractionMode.TUNE) {
                            accent.copy(alpha = 0.55f)
                        } else {
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)
                        }
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("editor_interaction_mode_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (interactionMode == EditorInteractionMode.TUNE) {
                                Icons.Rounded.Tune
                            } else {
                                Icons.Rounded.OpenWith
                            },
                            contentDescription = stringResource(R.string.editor_mode_toggle),
                            tint = if (interactionMode == EditorInteractionMode.TUNE) {
                                accent
                            } else {
                                MaterialTheme.colorScheme.secondary
                            },
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (interactionMode == EditorInteractionMode.TUNE) {
                                stringResource(R.string.editor_mode_tune)
                            } else if (viewport.isZoomed) {
                                "${(viewport.scale * 100f).roundToInt()}%"
                            } else {
                                stringResource(R.string.editor_mode_inspect)
                            },
                            style = MonoBadgeStyle,
                            color = Color(0xFFF3F4F6)
                        )
                    }
                }

                // Looks / Film Simulation quick pill
                Surface(
                    onClick = onToggleLooksMode,
                    shape = RoundedCornerShape(999.dp),
                    color = if (isLooksMode || activeLook != null) {
                        accent.copy(alpha = 0.16f)
                    } else {
                        Color(0xD9151922)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isLooksMode || activeLook != null) {
                            accent.copy(alpha = 0.6f)
                        } else {
                            Color(0xFF2B3242)
                        }
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("editor_quick_looks_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Palette,
                            contentDescription = stringResource(R.string.editor_looks_action),
                            tint = if (isLooksMode || activeLook != null) accent else Color(0xFFD1D5DB),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = activeLook?.let {
                                "${it.lookName} ${(it.strength * 100f).roundToInt()}%"
                            } ?: stringResource(R.string.editor_looks_action),
                            style = MonoBadgeStyle,
                            color = Color(0xFFF3F4F6),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isCurveNodeSelected) {
                    IconButton(
                        onClick = onToggleCurveMiniGraph,
                        modifier = Modifier.testTag("editor_curve_graph_toggle_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ShowChart,
                            contentDescription = stringResource(R.string.editor_curve_toggle),
                            tint = if (showCurveMiniGraph) accent else Color(0xFF9AA2B1),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (viewport.isZoomed) {
                    IconButton(
                        onClick = onResetViewport,
                        modifier = Modifier.testTag("editor_reset_zoom_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CenterFocusStrong,
                            contentDescription = stringResource(R.string.editor_reset_zoom),
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onToggleGrid,
                    modifier = Modifier.testTag("editor_grid_toggle_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GridOn,
                        contentDescription = stringResource(R.string.editor_toggle_grid),
                        tint = if (showGridOverlay) accent else Color(0xFF9AA2B1),
                        modifier = Modifier.size(19.dp)
                    )
                }
                IconButton(
                    onClick = onToggleHud,
                    modifier = Modifier.testTag("editor_hud_toggle_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Speed,
                        contentDescription = stringResource(R.string.editor_toggle_hud),
                        tint = if (showTelemetryHud) accent else Color(0xFF9AA2B1),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        // Primary Snapseed-style 4-action quick strip: Tools, Auto, Mask, Layers
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xE6131720),
            border = BorderStroke(1.dp, Color(0xFF283040)),
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .testTag("editor_quick_action_strip")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                QuickStripActionButton(
                    icon = Icons.Rounded.Apps,
                    label = stringResource(R.string.editor_action_tools),
                    highlighted = false,
                    badgeDotColor = null,
                    badgeCount = null,
                    onClick = onOpenToolHub,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_quick_tools_button")
                )
                QuickStripActionButton(
                    icon = Icons.Rounded.AutoFixHigh,
                    label = stringResource(R.string.editor_action_auto),
                    highlighted = false,
                    badgeDotColor = null,
                    badgeCount = null,
                    onClick = onApplyAuto,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_quick_auto_button")
                )
                QuickStripActionButton(
                    icon = Icons.Rounded.FilterTiltShift,
                    label = stringResource(R.string.editor_action_mask),
                    highlighted = hasActiveMask,
                    badgeDotColor = if (hasActiveMask) Color(0xFF38BDF8) else null,
                    badgeCount = null,
                    onClick = onOpenMaskSheet,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_quick_mask_button")
                )
                QuickStripActionButton(
                    icon = Icons.Rounded.Layers,
                    label = stringResource(R.string.editor_action_layers),
                    highlighted = activeLayerCount > 0,
                    badgeDotColor = null,
                    badgeCount = if (activeLayerCount > 0) activeLayerCount else null,
                    onClick = onOpenLayersSheet,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_quick_layers_button")
                )
                QuickStripActionButton(
                    icon = Icons.Outlined.Download,
                    label = stringResource(R.string.editor_action_export),
                    highlighted = false,
                    badgeDotColor = null,
                    badgeCount = null,
                    onClick = onOpenExport,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_quick_export_button")
                )
            }
        }
    }
}

@Composable
private fun QuickStripActionButton(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    badgeDotColor: Color?,
    badgeCount: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeTint = MaterialTheme.colorScheme.primary
    Column(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (highlighted) activeTint else Color(0xFFE5E7EB),
                modifier = Modifier.size(21.dp)
            )
            if (badgeDotColor != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(badgeDotColor)
                )
            } else if (badgeCount != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .clip(CircleShape)
                        .background(activeTint)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = badgeCount.toString(),
                        style = MonoBadgeStyle,
                        color = Color(0xFF0A0C10)
                    )
                }
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlighted) activeTint else Color(0xFFB5BDCB),
            maxLines = 1
        )
    }
}
