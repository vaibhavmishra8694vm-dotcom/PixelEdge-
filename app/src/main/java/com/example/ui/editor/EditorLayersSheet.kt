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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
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
import androidx.compose.material3.minimumInteractiveComponentSize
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
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.SubjectMaskTarget
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Full Edit Stack & Layers modal sheet showing every non-destructive EditNode in evaluation order,
 * with enable/bypass switches, layer opacity, delete layer, blend modes, reorder controls,
 * selective mask stack management (via [NodeMasksSection]), and .pxe recipe export/import.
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
    onAdjustNodeOpacity: (EditNodeId, Float) -> Unit,
    onRemoveNode: (EditNodeId) -> Unit,
    onSetBlendMode: (EditNodeId, BlendMode) -> Unit,
    onMoveNode: (EditNodeId, Int) -> Unit,
    onResetNode: (EditNodeId) -> Unit,
    onResetAll: () -> Unit,
    onToggleBeforeAfter: () -> Unit,
    onEditNodeMask: (EditNodeId, String?) -> Unit,
    onAddSubjectMask: (EditNodeId, SubjectMaskTarget) -> Unit = { _, _ -> },
    onRefineNodeMask: (EditNodeId) -> Unit,
    onToggleMaskComponentEnabled: (EditNodeId, String) -> Unit,
    onToggleMaskComponentInverted: (EditNodeId, String) -> Unit,
    onSetMaskComponentCombineMode: (EditNodeId, String, MaskCombineMode) -> Unit,
    onDuplicateMaskComponent: (EditNodeId, String) -> Unit,
    onRemoveMaskComponent: (EditNodeId, String) -> Unit,
    onToggleGlobalMaskInverted: (EditNodeId) -> Unit,
    onAdjustGlobalMaskOpacity: (EditNodeId, Float) -> Unit,
    onClearNodeMask: (EditNodeId) -> Unit,
    onExportRecipe: () -> Unit,
    onImportRecipe: () -> Unit,
    onOpenExportSheet: () -> Unit = {},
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
                .verticalScroll(rememberScrollState())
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
                    .heightIn(min = 110.dp, max = 210.dp)
            ) {
                itemsIndexed(graph.nodes, key = { _, node -> node.id.value }) { index, node ->
                    val isSelected = selectedNode?.id == node.id
                    val isEdited = EditorGestureEngine.isNodeEdited(node)
                    val maskStack = node.effectiveMaskStack()
                    val maskLabel = if (maskStack != null && !maskStack.isEmpty) maskStack.summaryLabel() else null
                    LayerStackRow(
                        index = index,
                        totalCount = graph.nodes.size,
                        node = node,
                        isSelected = isSelected,
                        isEdited = isEdited,
                        maskLabel = maskLabel,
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
                        color = Color(0xFF9AA2B1),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { onResetNode(selectedNode.id) },
                            modifier = Modifier.testTag("editor_node_reset_button")
                        ) {
                            Text(stringResource(R.string.editor_reset_node))
                        }
                        if (graph.nodes.size > 1) {
                            IconButton(
                                onClick = { onRemoveNode(selectedNode.id) },
                                modifier = Modifier.testTag("editor_node_delete_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = stringResource(R.string.editor_layers_delete_node),
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                // Per-layer Opacity stepper & Blend Modes
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectedNode.kind != EditNodeKind.CROP_TRANSFORM) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xFF171B24),
                            border = BorderStroke(1.dp, Color(0xFF282F3D))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                IconButton(
                                    onClick = { onAdjustNodeOpacity(selectedNode.id, -0.10f) },
                                    modifier = Modifier.testTag("editor_node_opacity_dec")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Remove,
                                        contentDescription = stringResource(
                                            R.string.action_decrease_param,
                                            stringResource(R.string.editor_layers_node_opacity)
                                        ),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    text = "OP ${(selectedNode.clampedOpacity * 100f).roundToInt()}%",
                                    style = MonoBadgeStyle,
                                    color = Color(0xFFE5E7EB)
                                )
                                IconButton(
                                    onClick = { onAdjustNodeOpacity(selectedNode.id, +0.10f) },
                                    modifier = Modifier.testTag("editor_node_opacity_inc")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = stringResource(
                                            R.string.action_increase_param,
                                            stringResource(R.string.editor_layers_node_opacity)
                                        ),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                    BlendMode.entries.forEach { mode ->
                        FilterChip(
                            selected = selectedNode.blendMode == mode,
                            onClick = { onSetBlendMode(selectedNode.id, mode) },
                            label = { Text(mode.displayName, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("editor_blend_${mode.name.lowercase(Locale.US)}")
                        )
                    }
                }

                // Selective Masks management section for maskable nodes
                if (selectedNode.kind != EditNodeKind.CROP_TRANSFORM) {
                    HorizontalDivider(color = Color(0xFF252B37))
                    NodeMasksSection(
                        node = selectedNode,
                        maskStack = selectedNode.effectiveMaskStack(),
                        onEditMask = { compId ->
                            onDismiss()
                            onEditNodeMask(selectedNode.id, compId)
                        },
                        onQuickAddSubjectMask = { target ->
                            onDismiss()
                            onAddSubjectMask(selectedNode.id, target)
                        },
                        onRefineMask = {
                            onDismiss()
                            onRefineNodeMask(selectedNode.id)
                        },
                        onToggleComponentEnabled = { compId -> onToggleMaskComponentEnabled(selectedNode.id, compId) },
                        onToggleComponentInverted = { compId -> onToggleMaskComponentInverted(selectedNode.id, compId) },
                        onCycleCombineMode = { comp ->
                            val modes = MaskCombineMode.entries
                            val next = modes[(modes.indexOf(comp.combineMode) + 1) % modes.size]
                            onSetMaskComponentCombineMode(selectedNode.id, comp.id, next)
                        },
                        onDuplicateComponent = { compId -> onDuplicateMaskComponent(selectedNode.id, compId) },
                        onRemoveComponent = { compId -> onRemoveMaskComponent(selectedNode.id, compId) },
                        onToggleGlobalInverted = { onToggleGlobalMaskInverted(selectedNode.id) },
                        onAdjustGlobalOpacity = { delta -> onAdjustGlobalMaskOpacity(selectedNode.id, delta) },
                        onClearMask = { onClearNodeMask(selectedNode.id) }
                    )
                }
            }

            HorizontalDivider(color = Color(0xFF252B37))

            Button(
                onClick = {
                    onDismiss()
                    onOpenExportSheet()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("editor_layers_export_image_button")
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(8.dp))
                Text(stringResource(R.string.editor_export_layers_cta))
            }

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
            .minimumInteractiveComponentSize()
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
                    if (isEdited && node.isEnabled) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                }
                val opPct = (node.clampedOpacity * 100f).roundToInt()
                val meta = buildString {
                    append("#${index + 1} • ${node.blendMode.displayName}")
                    if (!node.isEnabled) {
                        append(" • Bypassed")
                    } else if (opPct < 100) {
                        append(" • Op $opPct%")
                    }
                    if (maskLabel != null) append(" • Mask: $maskLabel")
                }
                Text(
                    text = meta,
                    style = MonoBadgeStyle,
                    color = when {
                        !node.isEnabled -> Color(0xFF6B7280)
                        maskLabel != null -> Color(0xFF38BDF8)
                        else -> Color(0xFF8B94A6)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onMoveUp,
                enabled = index > 0,
                modifier = Modifier.testTag("layer_move_up_${node.id.value}")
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
                modifier = Modifier.testTag("layer_move_down_${node.id.value}")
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
