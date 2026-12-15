package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeId
import com.example.ui.theme.MonoBadgeStyle
import kotlin.math.roundToInt

/**
 * Compact floating bottom tool switcher & quick-action bar pinned cleanly above navigation insets.
 */
@Composable
fun EditorCompactBottomBar(
    graph: EditGraph,
    selectedNodeId: EditNodeId?,
    interactionMode: EditorInteractionMode,
    viewport: CanvasViewportState,
    showGridOverlay: Boolean,
    showTelemetryHud: Boolean,
    onSelectNode: (EditNodeId) -> Unit,
    onToggleInteractionMode: () -> Unit,
    onOpenNodeOptions: () -> Unit,
    onResetViewport: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleHud: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color(0xB807080A), Color(0xEB07080A))
                )
            )
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("editor_compact_bottom_bar"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Ordered tool / EditNode switcher strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            graph.nodes.forEachIndexed { idx, node ->
                val isSelected = node.id == selectedNodeId
                val baseline = EditGraph.defaultNodeForKind(node.kind, node.id)
                val isEdited = node.parameters != baseline.parameters || node.clampedOpacity < 0.995f
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectNode(node.id) },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color(0xCC151921),
                        labelColor = Color(0xFFD1D5DB),
                        selectedContainerColor = accent.copy(alpha = 0.22f),
                        selectedLabelColor = Color(0xFFF9FAFB)
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = isSelected,
                        borderColor = Color(0xFF2B3240),
                        selectedBorderColor = accent.copy(alpha = 0.85f)
                    ),
                    leadingIcon = when {
                        !node.isEnabled -> {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.VisibilityOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                        isEdited -> {
                            {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .background(accent, CircleShape)
                                )
                            }
                        }
                        else -> null
                    },
                    label = {
                        Text(
                            text = "${idx + 1}. ${node.label}",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    },
                    modifier = Modifier.testTag("editor_node_chip_${node.id.value}")
                )
            }
        }

        // Compact floating quick-action bar
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = Color(0xE0141820),
            border = BorderStroke(1.dp, Color(0xFF2B3240))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Surface(
                    onClick = onToggleInteractionMode,
                    shape = RoundedCornerShape(999.dp),
                    color = if (interactionMode == EditorInteractionMode.TUNE) {
                        accent.copy(alpha = 0.18f)
                    } else {
                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.2f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (interactionMode == EditorInteractionMode.TUNE) {
                            accent.copy(alpha = 0.6f)
                        } else {
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)
                        }
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("editor_interaction_mode_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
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
                            modifier = Modifier.size(16.dp)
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

                IconButton(
                    onClick = onOpenNodeOptions,
                    modifier = Modifier.testTag("editor_node_options_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = stringResource(R.string.editor_node_options),
                        tint = Color(0xFFF3F4F6)
                    )
                }

                IconButton(
                    onClick = onResetViewport,
                    modifier = Modifier.testTag("editor_reset_zoom_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CenterFocusStrong,
                        contentDescription = stringResource(R.string.editor_reset_zoom),
                        tint = if (viewport.isZoomed) accent else Color(0xFF9AA2B1)
                    )
                }

                IconButton(
                    onClick = onToggleGrid,
                    modifier = Modifier.testTag("editor_grid_toggle_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GridOn,
                        contentDescription = stringResource(R.string.editor_toggle_grid),
                        tint = if (showGridOverlay) accent else Color(0xFF9AA2B1)
                    )
                }

                IconButton(
                    onClick = onToggleHud,
                    modifier = Modifier.testTag("editor_hud_toggle_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Layers,
                        contentDescription = stringResource(R.string.editor_toggle_hud),
                        tint = if (showTelemetryHud) accent else Color(0xFF9AA2B1)
                    )
                }
            }
        }
    }
}
