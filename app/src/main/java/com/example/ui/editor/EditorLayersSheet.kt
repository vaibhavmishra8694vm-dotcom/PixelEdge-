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
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SubjectMaskTarget
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Docked Edits panel listing only applied tools (including hidden ones so they can be re-enabled)
 * in real processing order, separate from the common Layers strip and per-tool mask sheet.
 * Each row supports show/hide, edit again with saved values, and delete (or reset for the sole
 * remaining node — never a silent no-op). Revert all asks for confirmation and is undoable.
 */
@Composable
fun EditorLayersSheet(
    visible: Boolean,
    graph: EditGraph,
    selectedNode: EditNode?,
    showBeforeOriginal: Boolean,
    onSelectNode: (EditNodeId) -> Unit,
    onEditNode: (EditNodeId) -> Unit = onSelectNode,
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
    onQuickAddToolMask: (EditNodeId, MaskToolMode) -> Unit = { _, _ -> },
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
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return

    val appliedNodes = remember(graph) { EditorAppliedEditsPolicy.appliedNodes(graph) }
    val appliedIdSet = remember(appliedNodes) { appliedNodes.mapTo(mutableSetOf()) { it.id } }
    val activeSelectedApplied = selectedNode?.takeIf { it.id in appliedIdSet }
    var showRevertConfirmDialog by remember { mutableStateOf(false) }

    val deleteOrReset: (EditNodeId) -> Unit = { nodeId ->
        if (graph.nodes.size > 1) {
            onRemoveNode(nodeId)
        } else {
            onResetNode(nodeId)
        }
    }
    val deleteIsResetOnly = graph.nodes.size <= 1

    if (showRevertConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showRevertConfirmDialog = false },
            title = { Text(stringResource(R.string.editor_edits_revert_confirm_title)) },
            text = { Text(stringResource(R.string.editor_edits_revert_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRevertConfirmDialog = false
                        onResetAll()
                        onDismiss()
                    },
                    modifier = Modifier.testTag("editor_revert_all_confirm")
                ) {
                    Text(
                        text = stringResource(R.string.editor_edits_revert_confirm_action),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showRevertConfirmDialog = false },
                    modifier = Modifier.testTag("editor_revert_all_cancel")
                ) {
                    Text(stringResource(R.string.editor_tool_action_cancel))
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("editor_layers_sheet"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.editor_edits_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.editor_edits_applied_count, appliedNodes.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("layers_close_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.action_close),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        val orderedLayers = graph.sortedLayers()
        if (appliedNodes.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_edits_empty_state")
            ) {
                Text(
                    text = stringResource(R.string.editor_edits_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp)
                )
            }
        } else if (orderedLayers.isEmpty()) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp, max = 210.dp)
            ) {
                itemsIndexed(appliedNodes, key = { _, node -> node.id.value }) { _, node ->
                    val rawIdx = graph.indexOfNode(node.id)
                    val isSelected = selectedNode?.id == node.id
                    val isEdited = EditorGestureEngine.isNodeEdited(node)
                    val maskStack = node.effectiveMaskStack()
                    val maskLabel = if (maskStack != null && !maskStack.isEmpty) maskStack.summaryLabel() else null
                    LayerStackRow(
                        index = rawIdx,
                        node = node,
                        isSelected = isSelected,
                        isEdited = isEdited,
                        maskLabel = maskLabel,
                        deleteIsResetOnly = deleteIsResetOnly,
                        onSelect = { onSelectNode(node.id) },
                        onEdit = { onEditNode(node.id) },
                        onDelete = { deleteOrReset(node.id) },
                        onToggleEnabled = { onToggleNodeEnabled(node.id) }
                    )
                }
            }
        } else {
            val baseNodes = graph.nodesForLayer(null).filter { it.id in appliedIdSet }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp, max = 220.dp)
            ) {
                if (baseNodes.isNotEmpty()) {
                    item(key = "group_header_photo") {
                        Text(
                            text = stringResource(R.string.editor_common_layer_stack_photo_header),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)
                        )
                    }
                    itemsIndexed(baseNodes, key = { _, node -> "base_${node.id.value}" }) { _, node ->
                        val rawIdx = graph.indexOfNode(node.id)
                        val maskStack = node.effectiveMaskStack()
                        val maskLabel = if (maskStack != null && !maskStack.isEmpty) maskStack.summaryLabel() else null
                        LayerStackRow(
                            index = rawIdx,
                            node = node,
                            isSelected = selectedNode?.id == node.id,
                            isEdited = EditorGestureEngine.isNodeEdited(node),
                            maskLabel = maskLabel,
                            deleteIsResetOnly = deleteIsResetOnly,
                            onSelect = { onSelectNode(node.id) },
                            onEdit = { onEditNode(node.id) },
                            onDelete = { deleteOrReset(node.id) },
                            onToggleEnabled = { onToggleNodeEnabled(node.id) }
                        )
                    }
                }
                orderedLayers.forEach { layer ->
                    val layerNodes = graph.nodesForLayer(layer.id).filter { it.id in appliedIdSet }
                    if (layerNodes.isNotEmpty()) {
                        item(key = "group_header_${layer.id}") {
                            CommonLayerGroupHeader(layer = layer, nodeCount = layerNodes.size)
                        }
                        itemsIndexed(layerNodes, key = { _, node -> "${layer.id}_${node.id.value}" }) { _, node ->
                            val rawIdx = graph.indexOfNode(node.id)
                            val maskStack = node.effectiveMaskStack()
                            val maskLabel = if (maskStack != null && !maskStack.isEmpty) maskStack.summaryLabel() else null
                            LayerStackRow(
                                index = rawIdx,
                                node = node,
                                isSelected = selectedNode?.id == node.id,
                                isEdited = EditorGestureEngine.isNodeEdited(node),
                                maskLabel = maskLabel,
                                deleteIsResetOnly = deleteIsResetOnly,
                                onSelect = { onSelectNode(node.id) },
                                onEdit = { onEditNode(node.id) },
                                onDelete = { deleteOrReset(node.id) },
                                onToggleEnabled = { onToggleNodeEnabled(node.id) }
                            )
                        }
                    }
                }
            }
        }

            if (activeSelectedApplied != null) {
                val selectedNode = activeSelectedApplied
                val rawIdx = graph.indexOfNode(selectedNode.id)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${selectedNode.label} • ${stringResource(R.string.editor_blend_mode)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onMoveNode(selectedNode.id, -1) },
                            enabled = rawIdx > 0,
                            modifier = Modifier.testTag("layer_move_up_${selectedNode.id.value}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowUpward,
                                contentDescription = stringResource(R.string.editor_node_move_earlier),
                                tint = if (rawIdx > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = { onMoveNode(selectedNode.id, 1) },
                            enabled = rawIdx >= 0 && rawIdx < graph.nodes.size - 1,
                            modifier = Modifier.testTag("layer_move_down_${selectedNode.id.value}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowDownward,
                                contentDescription = stringResource(R.string.editor_node_move_later),
                                tint = if (rawIdx >= 0 && rawIdx < graph.nodes.size - 1) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        TextButton(
                            onClick = { onResetNode(selectedNode.id) },
                            modifier = Modifier.testTag("editor_node_reset_button")
                        ) {
                            Text(stringResource(R.string.editor_reset_node))
                        }
                        IconButton(
                            onClick = { deleteOrReset(selectedNode.id) },
                            modifier = Modifier.testTag("editor_node_delete_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = stringResource(
                                    if (deleteIsResetOnly) R.string.editor_reset_node else R.string.editor_layers_delete_node
                                ),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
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
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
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
                                    color = MaterialTheme.colorScheme.onSurface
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
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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
                        onQuickAddToolMask = { toolMode ->
                            onDismiss()
                            onQuickAddToolMask(selectedNode.id, toolMode)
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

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
                        tint = if (showBeforeOriginal) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_before_after), maxLines = 1)
                }
                OutlinedButton(
                    onClick = { showRevertConfirmDialog = true },
                    enabled = appliedNodes.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_reset_all_button")
                ) {
                    Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_edits_revert_all), maxLines = 1)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun LayerStackRow(
    index: Int,
    node: EditNode,
    isSelected: Boolean,
    isEdited: Boolean,
    maskLabel: String?,
    deleteIsResetOnly: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleEnabled: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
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
                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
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
                        color = if (node.isEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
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
                        !node.isEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        maskLabel != null -> studioColors.maskCyan
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onEdit,
                modifier = Modifier.testTag("layer_edit_${node.id.value}")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = stringResource(R.string.editor_edits_edit_tool, node.label),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("layer_delete_${node.id.value}")
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(
                        if (deleteIsResetOnly) R.string.editor_reset_node else R.string.editor_layers_delete_node
                    ),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun CommonLayerGroupHeader(
    layer: EditLayer,
    nodeCount: Int
) {
    val studioColors = LocalStudioColors.current
    val meta = buildString {
        append(layer.name)
        val opPct = (layer.clampedOpacity * 100f).roundToInt()
        if (!layer.isVisible) append(" • Hidden")
        if (opPct < 100) append(" • Op $opPct%")
        if (layer.inverted) append(" • Inv")
        if (layer.hasActiveMask) append(" • Mask")
        append(" ($nodeCount)")
    }
    Text(
        text = meta,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = if (!layer.isVisible) {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        } else if (layer.hasActiveMask) {
            studioColors.maskCyan
        } else {
            MaterialTheme.colorScheme.primary
        },
        modifier = Modifier
            .padding(top = 6.dp, bottom = 2.dp)
            .testTag("layer_group_header_${layer.id}")
    )
}
