package com.example.core.imaging

import com.example.core.graph.EditGraph
import java.util.UUID

enum class BatchExportRecipeMode(val displayName: String, val description: String) {
    PHOTO_SAVED_DRAFT_OR_DEFAULT(
        displayName = "Saved Photo Edits",
        description = "Uses each photo's saved .pxe draft recipe when present, or neutral color calibration"
    ),
    APPLY_SHARED_GRAPH(
        displayName = "Apply One Recipe",
        description = "Applies the selected .pxe recipe uniformly across every queued photo"
    );

    companion object {
        fun fromStoredName(raw: String?): BatchExportRecipeMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PHOTO_SAVED_DRAFT_OR_DEFAULT
    }
}

enum class BatchExportItemStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED
}

data class BatchExportItemInput(
    val itemId: String = UUID.randomUUID().toString(),
    val sourceUriString: String,
    val displayName: String,
    val overrideGraph: EditGraph? = null,
    val overrideRecipePxeJson: String? = null
)

data class BatchExportItemResult(
    val itemId: String,
    val sourceUriString: String,
    val displayName: String,
    val status: BatchExportItemStatus = BatchExportItemStatus.QUEUED,
    val outputUriString: String? = null,
    val outputDisplayName: String? = null,
    val outputWidth: Int = 0,
    val outputHeight: Int = 0,
    val fileSizeBytes: Long = 0L,
    val outputSubfolder: String = ExportNamingConfig.DEFAULT_SUBFOLDER,
    val durationMs: Long = 0L,
    val errorMessage: String? = null
)

data class BatchExportProgressState(
    val batchId: String = "",
    val isRunning: Boolean = false,
    val isCancelled: Boolean = false,
    val totalCount: Int = 0,
    val completedCount: Int = 0,
    val currentIndex: Int = -1,
    val currentItemName: String = "",
    val currentItemProgress: ExportProgressState = ExportProgressState(),
    val items: List<BatchExportItemResult> = emptyList(),
    val statusMessage: String = "",
    val summary: BatchExportSummary? = null
) {
    val succeededCount: Int
        get() = items.count { it.status == BatchExportItemStatus.SUCCEEDED }

    val failedCount: Int
        get() = items.count { it.status == BatchExportItemStatus.FAILED }

    val cancelledCount: Int
        get() = items.count { it.status == BatchExportItemStatus.CANCELLED }

    val overallFraction: Float
        get() {
            if (totalCount <= 0) return 0f
            if (!isRunning && summary != null) return 1f
            val base = completedCount.coerceIn(0, totalCount).toFloat()
            val current = if (isRunning && currentIndex in 0 until totalCount) {
                currentItemProgress.fraction.coerceIn(0f, 1f)
            } else {
                0f
            }
            return ((base + current) / totalCount.toFloat()).coerceIn(0f, 1f)
        }
}

data class BatchExportSummary(
    val batchId: String,
    val totalCount: Int,
    val succeededCount: Int,
    val failedCount: Int,
    val cancelledCount: Int,
    val wasCancelled: Boolean,
    val totalOutputBytes: Long,
    val durationMs: Long,
    val items: List<BatchExportItemResult>
) {
    val hasFailures: Boolean get() = failedCount > 0
}

data class ExportHistoryRecord(
    val id: Long = 0L,
    val batchId: String,
    val sourceUri: String,
    val sourceDisplayName: String,
    val outputUri: String?,
    val outputDisplayName: String,
    val presetId: String,
    val format: ExportFormat,
    val metadataMode: ExportMetadataMode,
    val outputWidth: Int,
    val outputHeight: Int,
    val fileSizeBytes: Long,
    val status: BatchExportItemStatus,
    val errorMessage: String? = null,
    val outputSubfolder: String = ExportNamingConfig.DEFAULT_SUBFOLDER,
    val diagnosticSummary: String? = null,
    val durationMs: Long = 0L,
    val createdAtMillis: Long = System.currentTimeMillis()
)

data class ExportPreferences(
    val presetId: String? = ExportPresetProfile.ARCHIVAL_HIGH_QUALITY.id,
    val options: ExportOptions = ExportPresetProfile.ARCHIVAL_HIGH_QUALITY.toExportOptions()
)
