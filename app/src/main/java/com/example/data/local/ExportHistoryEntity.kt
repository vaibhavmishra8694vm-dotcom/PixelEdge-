package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "export_history",
    indices = [
        Index(value = ["created_at_millis"]),
        Index(value = ["batch_id"])
    ]
)
data class ExportHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "batch_id")
    val batchId: String,
    @ColumnInfo(name = "source_uri")
    val sourceUri: String,
    @ColumnInfo(name = "source_display_name")
    val sourceDisplayName: String,
    @ColumnInfo(name = "output_uri")
    val outputUri: String?,
    @ColumnInfo(name = "output_display_name")
    val outputDisplayName: String,
    @ColumnInfo(name = "preset_id")
    val presetId: String,
    @ColumnInfo(name = "format_name")
    val formatName: String,
    @ColumnInfo(name = "metadata_mode")
    val metadataMode: String,
    @ColumnInfo(name = "output_width")
    val outputWidth: Int,
    @ColumnInfo(name = "output_height")
    val outputHeight: Int,
    @ColumnInfo(name = "file_size_bytes")
    val fileSizeBytes: Long,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "error_message")
    val errorMessage: String?,
    @ColumnInfo(name = "output_subfolder", defaultValue = "'PixelEdge'")
    val outputSubfolder: String = "PixelEdge",
    @ColumnInfo(name = "diagnostic_summary")
    val diagnosticSummary: String? = null,
    @ColumnInfo(name = "duration_ms")
    val durationMs: Long,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long
)
