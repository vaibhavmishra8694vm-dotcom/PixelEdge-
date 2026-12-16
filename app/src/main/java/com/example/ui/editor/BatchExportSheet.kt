package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportItemResult
import com.example.core.imaging.BatchExportItemStatus
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.BatchExportRecipeMode
import com.example.core.imaging.ExportColorProfileOption
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportScaleMode
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import kotlin.math.roundToInt

/**
 * Shared 100% offline Batch Export modal sheet used from Gallery multi-selection and Editor Batch Apply.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchExportBottomSheet(
    visible: Boolean,
    queuedItems: List<BatchExportItemInput>,
    hardwareSupports16Bit: Boolean,
    activePreset: ExportPresetProfile?,
    options: ExportOptions,
    batchState: BatchExportProgressState,
    exportHistory: List<ExportHistoryRecord>,
    showRecipeSourceControls: Boolean,
    batchRecipeMode: BatchExportRecipeMode = BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT,
    batchRecipeLabel: String? = null,
    onSelectPreset: (ExportPresetProfile) -> Unit,
    onUpdateOptions: ((ExportOptions) -> ExportOptions) -> Unit,
    onSelectRecipeMode: (BatchExportRecipeMode) -> Unit = {},
    onPickPxeRecipe: () -> Unit = {},
    onStartBatch: () -> Unit,
    onCancelBatch: () -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val controlsEnabled = !batchState.isRunning

    ModalBottomSheet(
        onDismissRequest = {
            if (!batchState.isRunning) onDismiss()
        },
        sheetState = sheetState,
        containerColor = Color(0xFF101319),
        contentColor = Color(0xFFF3F4F6)
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("batch_export_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.batch_export_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFF3F4F6)
                    )
                    Text(
                        text = stringResource(R.string.batch_export_subtitle, queuedItems.size),
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(
                    onClick = { if (batchState.isRunning) onCancelBatch() else onDismiss() },
                    modifier = Modifier.testTag("batch_export_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = Color(0xFF9AA2B1)
                    )
                }
            }

            HorizontalDivider(color = Color(0xFF232936))

            ExportPresetSelectorRow(
                activePreset = activePreset,
                enabled = controlsEnabled,
                onSelectPreset = onSelectPreset
            )

            // Format & Quality
            ExportSectionLabel(text = stringResource(R.string.editor_export_format))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportFormat.entries.forEach { fmt ->
                    ExportChoiceChip(
                        label = fmt.displayName,
                        sublabel = ".${fmt.extension}",
                        selected = options.format == fmt,
                        enabled = controlsEnabled,
                        onClick = { onUpdateOptions { it.copy(format = fmt) } },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("batch_format_${fmt.name.lowercase()}")
                    )
                }
            }

            AnimatedVisibility(visible = options.format.supportsQuality) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ExportSectionLabel(text = stringResource(R.string.editor_export_quality))
                        Text(
                            text = "${options.quality}%",
                            style = MonoBadgeStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = options.quality.toFloat(),
                        onValueChange = { raw ->
                            val q = raw.roundToInt().coerceIn(ExportOptions.MIN_QUALITY, ExportOptions.MAX_QUALITY)
                            onUpdateOptions { it.copy(quality = q) }
                        },
                        enabled = controlsEnabled,
                        valueRange = ExportOptions.MIN_QUALITY.toFloat()..ExportOptions.MAX_QUALITY.toFloat(),
                        modifier = Modifier.testTag("batch_quality_slider")
                    )
                }
            }

            ExportSectionLabel(text = stringResource(R.string.editor_export_resolution))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportScaleMode.entries.forEach { mode ->
                    ExportChoiceChip(
                        label = mode.shortLabel,
                        sublabel = mode.maxLongEdgePx?.let { "≤$it px" } ?: "Native",
                        selected = options.scaleMode == mode,
                        enabled = controlsEnabled,
                        onClick = { onUpdateOptions { it.copy(scaleMode = mode) } },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("batch_scale_${mode.name.lowercase()}")
                    )
                }
            }

            ExportSectionLabel(text = stringResource(R.string.editor_export_color_profile))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportColorProfileOption.entries.forEach { profile ->
                    ExportChoiceChip(
                        label = profile.shortLabel,
                        sublabel = if (profile == ExportColorProfileOption.DISPLAY_P3) "Wide Gamut" else "Universal",
                        selected = options.colorProfile == profile,
                        enabled = controlsEnabled,
                        onClick = { onUpdateOptions { it.copy(colorProfile = profile) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            ExportMetadataModeSelector(
                format = options.format,
                metadataMode = options.effectiveMetadataMode,
                enabled = controlsEnabled,
                onSelectMode = { mode -> onUpdateOptions { it.withMetadataMode(mode) } }
            )

            ExportSwitchRow(
                title = stringResource(R.string.editor_export_16bit_title),
                subtitle = if (hardwareSupports16Bit) {
                    stringResource(R.string.editor_export_16bit_desc)
                } else {
                    stringResource(R.string.editor_pipeline_fallback_badge)
                },
                checked = options.use16BitPipeline && hardwareSupports16Bit,
                enabled = controlsEnabled && hardwareSupports16Bit,
                onCheckedChange = { checked -> onUpdateOptions { it.copy(use16BitPipeline = checked) } },
                testTag = "batch_16bit_switch"
            )

            if (showRecipeSourceControls) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExportSectionLabel(text = stringResource(R.string.batch_export_recipe_source))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ExportChoiceChip(
                            label = BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT.displayName,
                            sublabel = "Per-photo drafts",
                            selected = batchRecipeMode == BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT,
                            enabled = controlsEnabled,
                            onClick = { onSelectRecipeMode(BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT) },
                            modifier = Modifier.weight(1f)
                        )
                        ExportChoiceChip(
                            label = BatchExportRecipeMode.APPLY_SHARED_GRAPH.displayName,
                            sublabel = batchRecipeLabel ?: "Pick .pxe file",
                            selected = batchRecipeMode == BatchExportRecipeMode.APPLY_SHARED_GRAPH,
                            enabled = controlsEnabled,
                            onClick = {
                                if (batchRecipeLabel == null) onPickPxeRecipe()
                                else onSelectRecipeMode(BatchExportRecipeMode.APPLY_SHARED_GRAPH)
                            },
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = onPickPxeRecipe,
                            enabled = controlsEnabled,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("batch_load_pxe_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FileOpen,
                                contentDescription = stringResource(R.string.batch_export_import_pxe),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // Live Progress, Summary & Per-Item List
            BatchQueueProgressPanel(
                queuedItems = queuedItems,
                batchState = batchState,
                onCancel = onCancelBatch
            )

            ExportHistorySection(
                history = exportHistory,
                onClearHistory = onClearHistory
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (batchState.isRunning) {
                    OutlinedButton(
                        onClick = onCancelBatch,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("batch_cancel_button")
                    ) {
                        Text(stringResource(R.string.editor_export_cancel))
                    }
                } else {
                    Button(
                        onClick = onStartBatch,
                        enabled = queuedItems.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("batch_start_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.batch_export_start, queuedItems.size))
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun BatchQueueProgressPanel(
    queuedItems: List<BatchExportItemInput>,
    batchState: BatchExportProgressState,
    onCancel: () -> Unit
) {
    val displayItems: List<BatchExportItemResult> = if (batchState.items.isNotEmpty()) {
        batchState.items
    } else {
        queuedItems.map {
            BatchExportItemResult(
                itemId = it.itemId,
                sourceUriString = it.sourceUriString,
                displayName = it.displayName,
                status = BatchExportItemStatus.QUEUED
            )
        }
    }
    val summary = batchState.summary
    val borderColor = when {
        summary != null && summary.failedCount == 0 && !summary.wasCancelled -> Color(0xFF22C55E)
        summary != null && summary.failedCount > 0 -> Color(0xFFF59E0B)
        batchState.isCancelled -> Color(0xFF9AA2B1)
        batchState.isRunning -> MaterialTheme.colorScheme.primary
        else -> Color(0xFF282E3B)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF151922),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("batch_progress_panel")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ExportSectionLabel(text = stringResource(R.string.batch_export_queue_label))
                if (batchState.isRunning) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text(stringResource(R.string.editor_export_cancel))
                    }
                } else if (summary != null) {
                    Text(
                        text = stringResource(
                            R.string.batch_export_summary_format,
                            summary.succeededCount,
                            summary.failedCount,
                            summary.cancelledCount
                        ),
                        style = MonoBadgeStyle,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("batch_summary_text")
                    )
                }
            }

            if (batchState.isRunning) {
                Text(
                    text = batchState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFF3F4F6)
                )
                LinearProgressIndicator(
                    progress = { batchState.overallFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("batch_overall_progress")
                )
                Text(
                    text = batchState.currentItemProgress.statusMessage,
                    style = MonoSpecStyle,
                    color = Color(0xFF9AA2B1)
                )
            } else if (batchState.statusMessage.isNotBlank()) {
                Text(
                    text = batchState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFF3F4F6)
                )
            }

            displayItems.take(8).forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val (icon, tint) = when (item.status) {
                        BatchExportItemStatus.SUCCEEDED -> Icons.Rounded.CheckCircle to Color(0xFF22C55E)
                        BatchExportItemStatus.FAILED -> Icons.Rounded.ErrorOutline to MaterialTheme.colorScheme.error
                        BatchExportItemStatus.CANCELLED -> Icons.Rounded.Block to Color(0xFF9AA2B1)
                        BatchExportItemStatus.RUNNING -> Icons.Rounded.PlayCircle to MaterialTheme.colorScheme.primary
                        BatchExportItemStatus.QUEUED -> Icons.Outlined.HourglassTop to Color(0xFF6B7280)
                    }
                    Icon(
                        imageVector = icon,
                        contentDescription = item.status.name,
                        tint = tint,
                        modifier = Modifier.size(16.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.outputDisplayName ?: item.displayName,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFE5E7EB),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val detail = when (item.status) {
                            BatchExportItemStatus.SUCCEEDED ->
                                "${item.outputWidth}×${item.outputHeight} • ${ExportPlanner.formatEstimatedSize(item.fileSizeBytes)}"
                            BatchExportItemStatus.FAILED -> item.errorMessage ?: "Failed"
                            BatchExportItemStatus.CANCELLED -> "Cancelled"
                            BatchExportItemStatus.RUNNING -> batchState.currentItemProgress.statusMessage
                            BatchExportItemStatus.QUEUED -> "Queued"
                        }
                        Text(
                            text = detail,
                            style = MonoSpecStyle,
                            color = Color(0xFF8B93A3),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            if (displayItems.size > 8) {
                Text(
                    text = "+${displayItems.size - 8} more items",
                    style = MonoBadgeStyle,
                    color = Color(0xFF8B93A3)
                )
            }
        }
    }
}
