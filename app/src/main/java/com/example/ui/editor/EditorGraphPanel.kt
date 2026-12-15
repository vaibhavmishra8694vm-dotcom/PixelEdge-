package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import com.example.core.graph.EditHistoryState
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Real non-destructive node graph dock wired live to the 16-bit GL_RGBA16F pipeline.
 */
@Composable
fun EditorGraphDock(
    historyState: EditHistoryState,
    selectedNodeId: EditNodeId?,
    onSelectNode: (EditNodeId) -> Unit,
    onUpdateFloatParam: (EditNodeId, String, Float, String) -> Unit,
    onToggleNodeEnabled: (EditNodeId) -> Unit,
    onSetOpacity: (EditNodeId, Float) -> Unit,
    onSetBlendMode: (EditNodeId, BlendMode) -> Unit,
    onMoveNode: (EditNodeId, Int) -> Unit,
    onResetNode: (EditNodeId) -> Unit,
    onResetAll: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onToggleBeforeAfter: () -> Unit,
    onOpenSnapshots: () -> Unit,
    onExportRecipe: () -> Unit,
    onImportRecipe: () -> Unit,
    modifier: Modifier = Modifier
) {
    val graph = historyState.currentGraph
    val selectedNode = graph.findNode(selectedNodeId ?: EditNodeId("")) ?: graph.nodes.firstOrNull()
    val selectedIndex = selectedNode?.let { graph.indexOfNode(it.id) } ?: -1

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xEB111318),
        border = BorderStroke(1.dp, Color(0xFF2B313F)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_graph_dock")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // History + Before/After + Snapshots + .pxe Recipe strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onUndo,
                    enabled = historyState.canUndo,
                    modifier = Modifier.testTag("editor_undo_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = stringResource(R.string.editor_undo),
                        tint = if (historyState.canUndo) Color(0xFFF3F4F6) else Color(0xFF4B5563)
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
                        tint = if (historyState.canRedo) Color(0xFFF3F4F6) else Color(0xFF4B5563)
                    )
                }
                IconButton(
                    onClick = onToggleBeforeAfter,
                    modifier = Modifier.testTag("editor_before_after_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Compare,
                        contentDescription = stringResource(R.string.editor_before_after),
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
                    onClick = onExportRecipe,
                    modifier = Modifier.testTag("editor_export_pxe_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileUpload,
                        contentDescription = stringResource(R.string.editor_export_pxe),
                        tint = Color(0xFFF3F4F6)
                    )
                }
                IconButton(
                    onClick = onImportRecipe,
                    modifier = Modifier.testTag("editor_import_pxe_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileDownload,
                        contentDescription = stringResource(R.string.editor_import_pxe),
                        tint = Color(0xFFF3F4F6)
                    )
                }
                IconButton(
                    onClick = onResetAll,
                    modifier = Modifier.testTag("editor_reset_all_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestartAlt,
                        contentDescription = stringResource(R.string.editor_reset_all),
                        tint = Color(0xFF9AA2B1)
                    )
                }
            }

            // Ordered EditNode selector chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                graph.nodes.forEachIndexed { idx, node ->
                    val isSelected = node.id == selectedNode?.id
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectNode(node.id) },
                        label = {
                            Text(
                                text = "${idx + 1}. ${node.label}",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (node.isEnabled) {
                                    Icons.Rounded.Visibility
                                } else {
                                    Icons.Rounded.VisibilityOff
                                },
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.testTag("editor_node_chip_${node.id.value}")
                    )
                }
            }

            if (selectedNode != null) {
                HorizontalDivider(color = Color(0xFF232834))

                // Selected node header: toggle, reorder, reset
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Switch(
                            checked = selectedNode.isEnabled,
                            onCheckedChange = { onToggleNodeEnabled(selectedNode.id) },
                            modifier = Modifier.testTag("editor_node_enabled_switch")
                        )
                        Text(
                            text = selectedNode.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFFF3F4F6)
                        )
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
                                tint = if (selectedIndex > 0) Color(0xFFF3F4F6) else Color(0xFF4B5563),
                                modifier = Modifier.size(18.dp)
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
                                },
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        TextButton(
                            onClick = { onResetNode(selectedNode.id) },
                            modifier = Modifier.testTag("editor_node_reset_button")
                        ) {
                            Text(
                                text = stringResource(R.string.editor_reset_node),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }

                // Node-specific real GPU sliders
                NodeParameterSliders(
                    node = selectedNode,
                    onUpdateParam = onUpdateFloatParam
                )

                // Node Opacity + Blend Mode
                LabeledStudioSlider(
                    label = stringResource(R.string.editor_node_opacity),
                    value = selectedNode.clampedOpacity,
                    valueRange = 0f..1f,
                    formattedValue = "${(selectedNode.clampedOpacity * 100f).roundToInt()}%",
                    onValueChange = { onSetOpacity(selectedNode.id, it) },
                    testTag = "editor_slider_opacity"
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.editor_blend_mode),
                        style = MonoBadgeStyle,
                        color = Color(0xFF9AA2B1),
                        modifier = Modifier.padding(end = 4.dp)
                    )
                    BlendMode.entries.forEach { mode ->
                        FilterChip(
                            selected = selectedNode.blendMode == mode,
                            onClick = { onSetBlendMode(selectedNode.id, mode) },
                            label = {
                                Text(mode.displayName, style = MaterialTheme.typography.labelSmall)
                            },
                            modifier = Modifier.testTag("editor_blend_${mode.name.lowercase(Locale.US)}")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NodeParameterSliders(
    node: EditNode,
    onUpdateParam: (EditNodeId, String, Float, String) -> Unit
) {
    when (node.kind) {
        EditNodeKind.EXPOSURE_TONE -> {
            val ev = node.floatParam(EditGraph.PARAM_EXPOSURE_EV, 0f)
            val contrast = node.floatParam(EditGraph.PARAM_CONTRAST, 0f)
            val highlights = node.floatParam(EditGraph.PARAM_HIGHLIGHTS, 0f)
            val shadows = node.floatParam(EditGraph.PARAM_SHADOWS, 0f)

            LabeledStudioSlider(
                label = "Exposure",
                value = ev,
                valueRange = -2.5f..2.5f,
                formattedValue = String.format(Locale.US, "%+.2f EV", ev),
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_EXPOSURE_EV, it, "Exposure") },
                testTag = "editor_slider_exposure"
            )
            LabeledStudioSlider(
                label = "Contrast",
                value = contrast,
                valueRange = -1f..1f,
                formattedValue = String.format(Locale.US, "%+d", (contrast * 100f).roundToInt()),
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_CONTRAST, it, "Contrast") },
                testTag = "editor_slider_contrast"
            )
            LabeledStudioSlider(
                label = "Highlights",
                value = highlights,
                valueRange = -1f..1f,
                formattedValue = String.format(Locale.US, "%+d", (highlights * 100f).roundToInt()),
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_HIGHLIGHTS, it, "Highlights") },
                testTag = "editor_slider_highlights"
            )
            LabeledStudioSlider(
                label = "Shadows",
                value = shadows,
                valueRange = -1f..1f,
                formattedValue = String.format(Locale.US, "%+d", (shadows * 100f).roundToInt()),
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_SHADOWS, it, "Shadows") },
                testTag = "editor_slider_shadows"
            )
        }
        EditNodeKind.WHITE_BALANCE -> {
            val temp = node.floatParam(EditGraph.PARAM_TEMPERATURE, 0f)
            val tint = node.floatParam(EditGraph.PARAM_TINT, 0f)
            LabeledStudioSlider(
                label = "Temperature",
                value = temp,
                valueRange = -1f..1f,
                formattedValue = String.format(Locale.US, "%+d", (temp * 100f).roundToInt()),
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_TEMPERATURE, it, "Temperature") },
                testTag = "editor_slider_temperature"
            )
            LabeledStudioSlider(
                label = "Tint",
                value = tint,
                valueRange = -1f..1f,
                formattedValue = String.format(Locale.US, "%+d", (tint * 100f).roundToInt()),
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_TINT, it, "Tint") },
                testTag = "editor_slider_tint"
            )
        }
        EditNodeKind.COLOR_GRADE_LUT -> {
            val vibrance = node.floatParam(EditGraph.PARAM_VIBRANCE, 0f)
            val sat = node.floatParam(EditGraph.PARAM_SATURATION, 0f)
            LabeledStudioSlider(
                label = "Vibrance",
                value = vibrance,
                valueRange = -1f..1f,
                formattedValue = String.format(Locale.US, "%+d", (vibrance * 100f).roundToInt()),
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_VIBRANCE, it, "Vibrance") },
                testTag = "editor_slider_vibrance"
            )
            LabeledStudioSlider(
                label = "Saturation",
                value = sat,
                valueRange = -1f..1f,
                formattedValue = String.format(Locale.US, "%+d", (sat * 100f).roundToInt()),
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_SATURATION, it, "Saturation") },
                testTag = "editor_slider_saturation"
            )
        }
        EditNodeKind.VIGNETTE_OPTICS -> {
            val amount = node.floatParam(EditGraph.PARAM_VIGNETTE_AMOUNT, 0f)
            val feather = node.floatParam(EditGraph.PARAM_VIGNETTE_FEATHER, 0.65f)
            LabeledStudioSlider(
                label = "Vignette",
                value = amount,
                valueRange = -1f..1f,
                formattedValue = String.format(Locale.US, "%+d", (amount * 100f).roundToInt()),
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_VIGNETTE_AMOUNT, it, "Vignette") },
                testTag = "editor_slider_vignette"
            )
            LabeledStudioSlider(
                label = "Feather",
                value = feather,
                valueRange = 0.15f..1f,
                formattedValue = "${(feather * 100f).roundToInt()}%",
                onValueChange = { onUpdateParam(node.id, EditGraph.PARAM_VIGNETTE_FEATHER, it, "Feather") },
                testTag = "editor_slider_feather"
            )
        }
        else -> Unit
    }
}

@Composable
private fun LabeledStudioSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    formattedValue: String,
    onValueChange: (Float) -> Unit,
    testTag: String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFFD1D5DB)
            )
            Text(
                text = formattedValue,
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .testTag(testTag)
        )
    }
}
