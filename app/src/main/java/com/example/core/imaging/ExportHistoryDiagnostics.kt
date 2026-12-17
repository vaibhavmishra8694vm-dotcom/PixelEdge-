package com.example.core.imaging

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportHistoryFilter(val shortLabel: String) {
    ALL("All"),
    SUCCEEDED("Succeeded"),
    ISSUES("Issues"),
    BATCHES("Batches")
}

enum class ExportJobStatus(val label: String) {
    SUCCEEDED("Succeeded"),
    PARTIAL("Partial"),
    CANCELLED("Cancelled"),
    FAILED("Failed")
}

data class ExportBatchSummaryRecord(
    val batchId: String,
    val createdAtMillis: Long,
    val totalCount: Int,
    val succeededCount: Int,
    val failedCount: Int,
    val cancelledCount: Int,
    val jobStatus: ExportJobStatus,
    val presetId: String,
    val format: ExportFormat,
    val outputSubfolder: String,
    val totalBytes: Long,
    val diagnosticMessage: String?
)

/**
 * Pure-Kotlin export history filtering, batch-job status aggregation (SUCCEEDED / PARTIAL /
 * CANCELLED / FAILED), and offline error diagnostic formatting.
 */
object ExportHistoryDiagnostics {

    fun filterRecords(
        records: List<ExportHistoryRecord>,
        filter: ExportHistoryFilter
    ): List<ExportHistoryRecord> = when (filter) {
        ExportHistoryFilter.ALL -> records
        ExportHistoryFilter.SUCCEEDED -> records.filter { it.status == BatchExportItemStatus.SUCCEEDED }
        ExportHistoryFilter.ISSUES -> records.filter {
            it.status == BatchExportItemStatus.FAILED || it.status == BatchExportItemStatus.CANCELLED
        }
        ExportHistoryFilter.BATCHES -> records.filter { it.batchId != "single" }
    }

    fun summarizeBatchJobs(records: List<ExportHistoryRecord>): List<ExportBatchSummaryRecord> {
        val grouped = records
            .filter { it.batchId != "single" }
            .groupBy { it.batchId }

        return grouped.entries.map { (batchId, items) ->
            val ok = items.count { it.status == BatchExportItemStatus.SUCCEEDED }
            val failed = items.count { it.status == BatchExportItemStatus.FAILED }
            val cancelled = items.count { it.status == BatchExportItemStatus.CANCELLED }
            val jobStatus = resolveBatchJobStatus(ok, failed, cancelled)
            val first = items.first()
            val errorSamples = items
                .filter { !it.errorMessage.isNullOrBlank() }
                .take(2)
                .joinToString(" | ") { "${it.sourceDisplayName}: ${it.errorMessage}" }
            val diagnostic = when {
                errorSamples.isNotBlank() -> errorSamples
                cancelled > 0 && ok > 0 -> "$ok saved before cancellation; $cancelled skipped"
                cancelled > 0 -> "Cancelled before saving outputs"
                else -> first.diagnosticSummary
            }
            ExportBatchSummaryRecord(
                batchId = batchId,
                createdAtMillis = items.maxOf { it.createdAtMillis },
                totalCount = items.size,
                succeededCount = ok,
                failedCount = failed,
                cancelledCount = cancelled,
                jobStatus = jobStatus,
                presetId = first.presetId,
                format = first.format,
                outputSubfolder = first.outputSubfolder,
                totalBytes = items.sumOf { it.fileSizeBytes },
                diagnosticMessage = diagnostic
            )
        }.sortedByDescending { it.createdAtMillis }
    }

    fun resolveBatchJobStatus(
        succeededCount: Int,
        failedCount: Int,
        cancelledCount: Int
    ): ExportJobStatus = when {
        failedCount == 0 && cancelledCount == 0 && succeededCount > 0 -> ExportJobStatus.SUCCEEDED
        succeededCount > 0 && (failedCount > 0 || cancelledCount > 0) -> ExportJobStatus.PARTIAL
        cancelledCount > 0 && failedCount == 0 -> ExportJobStatus.CANCELLED
        else -> ExportJobStatus.FAILED
    }

    fun formatTimestamp(epochMillis: Long): String =
        SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(epochMillis))

    fun presetDisplayName(presetId: String): String =
        ExportPresetProfile.fromStoredId(presetId)?.shortLabel
            ?: if (presetId.equals("custom", ignoreCase = true)) "Custom" else presetId

    fun formatRecordSummary(record: ExportHistoryRecord): String = buildString {
        append(record.format.displayName)
        if (record.outputWidth > 0 && record.outputHeight > 0) {
            append(" • ")
            append(record.outputWidth)
            append("×")
            append(record.outputHeight)
        }
        if (record.fileSizeBytes > 0L) {
            append(" • ")
            append(ExportPlanner.formatEstimatedSize(record.fileSizeBytes))
        }
        append(" • ")
        append(presetDisplayName(record.presetId))
        append(" • ")
        append(record.outputSubfolder)
    }

    fun buildRecordDiagnosticDetail(record: ExportHistoryRecord): String {
        val base = buildString {
            append("Source: ")
            append(record.sourceDisplayName)
            append(" | Metadata: ")
            append(record.metadataMode.shortLabel)
            append(" | Folder: Pictures/")
            append(record.outputSubfolder)
            if (record.durationMs > 0L) {
                append(" | ")
                append(record.durationMs)
                append("ms")
            }
        }
        val err = record.errorMessage?.takeIf { it.isNotBlank() }
        return if (err != null) "$err ($base)" else (record.diagnosticSummary ?: base)
    }
}
