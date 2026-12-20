package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.BatchExportItemStatus
import com.example.core.imaging.ExportBatchSummaryRecord
import com.example.core.imaging.ExportHistoryDiagnostics
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportJobStatus
import com.example.core.imaging.ExportPlanner
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportHistoryDiagnosticsSheet(
    visible: Boolean,
    history: List<ExportHistoryRecord>,
    selectedFilter: ExportHistoryFilter,
    onSelectFilter: (ExportHistoryFilter) -> Unit,
    onDeleteEntry: (Long) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val filteredRecords = remember(history, selectedFilter) {
        ExportHistoryDiagnostics.filterRecords(history, selectedFilter)
    }
    val batchSummaries = remember(history) {
        ExportHistoryDiagnostics.summarizeBatchJobs(history)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("export_history_diagnostics_sheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.export_history_sheet_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.export_history_sheet_subtitle, history.size),
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (history.isNotEmpty()) {
                    TextButton(
                        onClick = onClearAll,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("export_diagnostics_clear_all_button")
                    ) {
                        Text(stringResource(R.string.editor_export_history_clear))
                    }
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("export_diagnostics_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(end = 4.dp),
                modifier = Modifier.testTag("export_diagnostics_filter_row")
            ) {
                items(ExportHistoryFilter.entries, key = { it.name }) { filter ->
                    val selected = filter == selectedFilter
                    val accent = MaterialTheme.colorScheme.primary
                    Surface(
                        onClick = { onSelectFilter(filter) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, if (selected) accent else MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("export_diagnostics_filter_${filter.name.lowercase()}")
                    ) {
                        Text(
                            text = filter.shortLabel,
                            style = MonoBadgeStyle,
                            color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (filteredRecords.isEmpty() && (selectedFilter != ExportHistoryFilter.BATCHES || batchSummaries.isEmpty())) {
                Text(
                    text = if (history.isEmpty()) {
                        stringResource(R.string.editor_export_history_empty)
                    } else {
                        stringResource(R.string.export_history_empty_filter)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(vertical = 24.dp)
                        .testTag("export_diagnostics_empty_state")
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp)
                        .testTag("export_diagnostics_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp)
                ) {
                    val showBatches = (selectedFilter == ExportHistoryFilter.ALL || selectedFilter == ExportHistoryFilter.BATCHES) &&
                        batchSummaries.isNotEmpty()
                    if (showBatches) {
                        item(key = "header_batches") {
                            ExportSectionLabel(text = stringResource(R.string.export_history_batches_label))
                        }
                        items(batchSummaries.take(6), key = { "batch_${it.batchId}" }) { batch ->
                            BatchJobSummaryCard(batch = batch)
                        }
                    }

                    if (filteredRecords.isNotEmpty()) {
                        item(key = "header_items") {
                            ExportSectionLabel(text = stringResource(R.string.export_history_items_label))
                        }
                        items(filteredRecords, key = { "rec_${it.id}_${it.createdAtMillis}" }) { record ->
                            ExportDiagnosticRecordRow(
                                record = record,
                                onDelete = { onDeleteEntry(record.id) }
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

@Composable
private fun BatchJobSummaryCard(batch: ExportBatchSummaryRecord) {
    val studioColors = LocalStudioColors.current
    val badgeColor = when (batch.jobStatus) {
        ExportJobStatus.SUCCEEDED -> studioColors.success
        ExportJobStatus.PARTIAL -> studioColors.warning
        ExportJobStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
        ExportJobStatus.FAILED -> MaterialTheme.colorScheme.error
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("export_batch_summary_${batch.batchId}")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${batch.succeededCount}/${batch.totalCount} saved • ${batch.format.displayName} • ${ExportHistoryDiagnostics.presetDisplayName(batch.presetId)}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = badgeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = batch.jobStatus.label.uppercase(),
                        style = MonoBadgeStyle,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = "Pictures/${batch.outputSubfolder} • ${ExportPlanner.formatEstimatedSize(batch.totalBytes)} • ${ExportHistoryDiagnostics.formatTimestamp(batch.createdAtMillis)}",
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            batch.diagnosticMessage?.takeIf { it.isNotBlank() }?.let { diag ->
                Text(
                    text = diag,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (batch.failedCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ExportDiagnosticRecordRow(
    record: ExportHistoryRecord,
    onDelete: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    val (icon, tint) = when (record.status) {
        BatchExportItemStatus.SUCCEEDED -> Icons.Rounded.CheckCircle to studioColors.success
        BatchExportItemStatus.FAILED -> Icons.Rounded.ErrorOutline to MaterialTheme.colorScheme.error
        else -> Icons.Rounded.Block to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("export_history_row_${record.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = record.status.name,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = record.outputDisplayName,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = ExportHistoryDiagnostics.formatTimestamp(record.createdAtMillis),
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = ExportHistoryDiagnostics.formatRecordSummary(record),
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = ExportHistoryDiagnostics.buildRecordDiagnosticDetail(record),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (record.status == BatchExportItemStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("export_history_delete_${record.id}")
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(R.string.export_history_delete_entry),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
