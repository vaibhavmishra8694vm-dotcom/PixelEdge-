package com.example.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale

/**
 * Compact modal bottom sheet for secondary EditNode & .pxe recipe controls (enable/disable,
 * stack reorder, blend mode, node/graph reset, and .pxe export/import) without cluttering
 * the full-screen photo canvas with bulky slider stacks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorNodeOptionsSheet(
    visible: Boolean,
    graph: EditGraph,
    selectedNode: EditNode?,
    showBeforeOriginal: Boolean,
    onToggleNodeEnabled: (EditNodeId) -> Unit,
    onSetBlendMode: (EditNodeId, BlendMode) -> Unit,
    onMoveNode: (EditNodeId, Int) -> Unit,
    onResetNode: (EditNodeId) -> Unit,
    onResetAll: () -> Unit,
    onToggleBeforeAfter: () -> Unit,
    onExportRecipe: () -> Unit,
    onImportRecipe: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return

    val selectedIndex = selectedNode?.let { graph.indexOfNode(it.id) } ?: -1

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF13161D),
        contentColor = Color(0xFFF3F4F6)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("editor_node_options_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.editor_node_options_title),
                style = MaterialTheme.typography.titleMedium,
                color = Color(0xFFF3F4F6)
            )

            if (selectedNode != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Switch(
                            checked = selectedNode.isEnabled,
                            onCheckedChange = { onToggleNodeEnabled(selectedNode.id) },
                            modifier = Modifier.testTag("editor_node_enabled_switch")
                        )
                        Column {
                            Text(
                                text = selectedNode.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = Color(0xFFF3F4F6)
                            )
                            Text(
                                text = "${stringResource(R.string.editor_node_order)} #${selectedIndex + 1} / ${graph.nodes.size}",
                                style = MonoBadgeStyle,
                                color = Color(0xFF9AA2B1)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onMoveNode(selectedNode.id, -1) },
                            enabled = selectedIndex > 0,
                            modifier = Modifier.testTag("editor_node_move_left")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.editor_node_move_earlier),
                                tint = if (selectedIndex > 0) Color(0xFFF3F4F6) else Color(0xFF4B5563)
                            )
                        }
                        IconButton(
                            onClick = { onMoveNode(selectedNode.id, 1) },
                            enabled = selectedIndex in 0 until graph.nodes.lastIndex,
                            modifier = Modifier.testTag("editor_node_move_right")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = stringResource(R.string.editor_node_move_later),
                                tint = if (selectedIndex in 0 until graph.nodes.lastIndex) {
                                    Color(0xFFF3F4F6)
                                } else {
                                    Color(0xFF4B5563)
                                }
                            )
                        }
                        TextButton(
                            onClick = { onResetNode(selectedNode.id) },
                            modifier = Modifier.testTag("editor_node_reset_button")
                        ) {
                            Text(stringResource(R.string.editor_reset_node))
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.editor_blend_mode),
                        style = MonoBadgeStyle,
                        color = Color(0xFF9AA2B1)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BlendMode.entries.forEach { mode ->
                            FilterChip(
                                selected = selectedNode.blendMode == mode,
                                onClick = { onSetBlendMode(selectedNode.id, mode) },
                                label = { Text(mode.displayName, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("editor_blend_${mode.name.lowercase(Locale.US)}")
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = Color(0xFF252B37))

            Text(
                text = stringResource(R.string.editor_recipe_actions),
                style = MonoBadgeStyle,
                color = Color(0xFF9AA2B1)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onExportRecipe()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_export_pxe_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileUpload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_export_pxe), maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onImportRecipe()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_import_pxe_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileDownload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_import_pxe), maxLines = 1)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onToggleBeforeAfter,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_before_after_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Compare,
                        contentDescription = null,
                        tint = if (showBeforeOriginal) MaterialTheme.colorScheme.primary else Color(0xFFF3F4F6),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_before_after), maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        onResetAll()
                        onDismiss()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_reset_all_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_reset_all), maxLines = 1)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
