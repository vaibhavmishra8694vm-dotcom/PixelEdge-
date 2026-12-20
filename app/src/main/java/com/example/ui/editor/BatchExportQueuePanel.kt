package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportItemResult
import com.example.core.imaging.BatchExportItemStatus
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.ExportPlanner
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle

@Composable
internal fun BatchQueueProgressPanel(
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
    val studioColors = LocalStudioColors.current
    val summary = batchState.summary
    val borderColor = when {
        summary != null && summary.failedCount == 0 && !summary.wasCancelled -> studioColors.success
        summary != null && summary.failedCount > 0 -> studioColors.warning
        batchState.isCancelled -> MaterialTheme.colorScheme.onSurfaceVariant
        batchState.isRunning -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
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
                    color = MaterialTheme.colorScheme.onSurface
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (batchState.statusMessage.isNotBlank()) {
                Text(
                    text = batchState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            displayItems.take(8).forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val (icon, tint) = when (item.status) {
                        BatchExportItemStatus.SUCCEEDED -> Icons.Rounded.CheckCircle to studioColors.success
                        BatchExportItemStatus.FAILED -> Icons.Rounded.ErrorOutline to MaterialTheme.colorScheme.error
                        BatchExportItemStatus.CANCELLED -> Icons.Rounded.Block to MaterialTheme.colorScheme.onSurfaceVariant
                        BatchExportItemStatus.RUNNING -> Icons.Rounded.PlayCircle to MaterialTheme.colorScheme.primary
                        BatchExportItemStatus.QUEUED -> Icons.Outlined.HourglassTop to MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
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
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val detail = when (item.status) {
                            BatchExportItemStatus.SUCCEEDED ->
                                "${item.outputWidth}×${item.outputHeight} • ${ExportPlanner.formatEstimatedSize(item.fileSizeBytes)} • ${item.outputSubfolder}"
                            BatchExportItemStatus.FAILED -> item.errorMessage ?: "Failed"
                            BatchExportItemStatus.CANCELLED -> "Cancelled"
                            BatchExportItemStatus.RUNNING -> batchState.currentItemProgress.statusMessage
                            BatchExportItemStatus.QUEUED -> "Queued"
                        }
                        Text(
                            text = detail,
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
