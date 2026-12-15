package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.imaging.StudioMaskPreset
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale

/**
 * Full Edit Stack & Layers modal sheet showing every non-destructive EditNode in evaluation order,
 * with enable/bypass switches, mask badges, reorder controls, blend modes, node/full reset,
 * and .pxe recipe export/import.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorLayersSheet(
    visible: Boolean,
    graph: EditGraph,
    selectedNode: EditNode?,
    showBeforeOriginal: Boolean,
    onSelectNode: (EditNodeId) -> Unit,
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

    val activeEditedCount = graph.nodes.count { it.isEnabled && EditorGestureEngine.isNodeEdited(it) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF11141B),
        contentColor = Color(0xFFF3F4F6)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 6.dp)
                .testTag("editor_layers_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.editor_layers_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFFF3F4F6)
                )
                Text(
                    text = stringResource(R.string.editor_layers_active_count, activeEditedCount),
                    style = MonoBadgeStyle,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 230.dp)
            ) {
                itemsIndexed(graph.nodes, key = { _, node -> node.id.value }) { index, node ->
                    val isSelected = selectedNode?.id == node.id
                    val isEdited = EditorGestureEngine.isNodeEdited(node)
                    val maskPreset = StudioMaskPreset.fromMaskReference(node.maskRef)
                    LayerStackRow(
                        index = index,
                        totalCount = graph.nodes.size,
                        node = node,
                        isSelected = isSelected,
                        isEdited = isEdited,
                        maskLabel = if (maskPreset != StudioMaskPreset.NONE) maskPreset.displayName else null,
                        onSelect = { onSelectNode(node.id) },
                        onToggleEnabled = { onToggleNodeEnabled(node.id) },
                        onMoveUp = { onMoveNode(node.id, -1) },
                        onMoveDown = { onMoveNode(node.id, 1) }
                    )
                }
            }

            if (selectedNode != null) {
                HorizontalDivider(color = Color(0xFF252B37))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${selectedNode.label.uppercase(Locale.US)}  •  ${stringResource(R.string.editor_blend_mode)}",
                        style = MonoBadgeStyle,
                        color = Color(0xFF9AA2B1)
                    )
                    TextButton(
                        onClick = { onResetNode(selectedNode.id) },
                        modifier = Modifier.testTag("editor_node_reset_button")
                    ) {
                        Text(stringResource(R.string.editor_reset_node))
                    }
                }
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

            HorizontalDivider(color = Color(0xFF252B37))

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
                    Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_export_pxe), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    Icon(Icons.Outlined.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_import_pxe), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        modifier = Modifier.size(16.dp)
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
                    Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_reset_all), maxLines = 1)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun LayerStackRow(
    index: Int,
    totalCount: Int,
    node: EditNode,
    isSelected: Boolean,
    isEdited: Boolean,
    maskLabel: String?,
    onSelect: () -> Unit,
    onToggleEnabled: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color(0xFF171B24),
        border = BorderStroke(1.dp, if (isSelected) MaterialTheme.colorScheme.primary else Color(0xFF282F3D)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onSelect)
            .testTag("layer_row_${node.id.value}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Switch(
                checked = node.isEnabled,
                onCheckedChange = { onToggleEnabled() },
                modifier = Modifier.testTag("layer_switch_${node.id.value}")
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = node.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (node.isEnabled) Color(0xFFF3F4F6) else Color(0xFF6B7280),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isEdited) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                }
                val meta = buildString {
                    append("#${index + 1} • ${node.blendMode.displayName}")
                    if (maskLabel != null) append(" • Mask: $maskLabel")
                }
                Text(
                    text = meta,
                    style = MonoBadgeStyle,
                    color = if (maskLabel != null) Color(0xFF38BDF8) else Color(0xFF8B94A6),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onMoveUp,
                enabled = index > 0,
                modifier = Modifier
                    .size(36.dp)
                    .testTag("layer_move_up_${node.id.value}")
            ) {
                Icon(
                    imageVector = Icons.Rounded.ArrowUpward,
                    contentDescription = stringResource(R.string.editor_node_move_earlier),
                    tint = if (index > 0) Color(0xFFD1D5DB) else Color(0xFF374151),
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(
                onClick = onMoveDown,
                enabled = index < totalCount - 1,
                modifier = Modifier
                    .size(36.dp)
                    .testTag("layer_move_down_${node.id.value}")
            ) {
                Icon(
                    imageVector = Icons.Rounded.ArrowDownward,
                    contentDescription = stringResource(R.string.editor_node_move_later),
                    tint = if (index < totalCount - 1) Color(0xFFD1D5DB) else Color(0xFF374151),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
