package com.example.data.repository

import com.example.core.common.DispatcherProvider
import com.example.core.imaging.BatchExportItemResult
import com.example.core.imaging.BatchExportItemStatus
import com.example.core.imaging.ExportDestinationMode
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportMetadataMode
import com.example.core.imaging.ExportNamingConfig
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportSuccessResult
import com.example.data.local.ExportHistoryDao
import com.example.data.local.ExportHistoryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ExportHistoryRepository(
    private val exportHistoryDao: ExportHistoryDao,
    private val dispatchers: DispatcherProvider
) {
    private val writeMutex = Mutex()

    fun observeRecentHistory(limit: Int = 80): Flow<List<ExportHistoryRecord>> =
        exportHistoryDao.observeRecentHistory(limit).map { rows ->
            rows.map { it.toDomain() }
        }

    suspend fun recordSingleSuccess(
        sourceUri: String,
        sourceDisplayName: String,
        options: ExportOptions,
        result: ExportSuccessResult,
        extraDiagnosticNote: String? = null
    ) = withContext(dispatchers.io) {
        val cleanOpts = options.sanitized()
        val presetId = cleanOpts.activePresetId ?: ExportPresetProfile.matchBuiltIn(cleanOpts)?.id ?: "custom"
        val destLabel = if (result.destinationMode == ExportDestinationMode.SAF_DOCUMENT) {
            "SAF Document"
        } else {
            result.outputSubfolder.ifBlank { ExportNamingConfig.DEFAULT_SUBFOLDER }
        }
        val engineSuffix = extraDiagnosticNote?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
        val diagSummary = "Saved to ${if (result.destinationMode == ExportDestinationMode.SAF_DOCUMENT) "Files (SAF)" else "Pictures/$destLabel"} • ${cleanOpts.effectiveMetadataMode.shortLabel} • ${result.durationMs}ms$engineSuffix"
        writeMutex.withLock {
            exportHistoryDao.insertEntry(
                ExportHistoryEntity(
                    batchId = "single",
                    sourceUri = sourceUri,
                    sourceDisplayName = sourceDisplayName,
                    outputUri = result.uriString,
                    outputDisplayName = result.displayName,
                    presetId = presetId,
                    formatName = result.format.name,
                    metadataMode = cleanOpts.effectiveMetadataMode.name,
                    outputWidth = result.outputWidth,
                    outputHeight = result.outputHeight,
                    fileSizeBytes = result.fileSizeBytes,
                    status = BatchExportItemStatus.SUCCEEDED.name,
                    errorMessage = null,
                    outputSubfolder = destLabel,
                    diagnosticSummary = diagSummary,
                    durationMs = result.durationMs,
                    createdAtMillis = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun recordSingleFailure(
        sourceUri: String,
        sourceDisplayName: String,
        options: ExportOptions,
        errorMessage: String
    ) = withContext(dispatchers.io) {
        val cleanOpts = options.sanitized()
        val presetId = cleanOpts.activePresetId ?: ExportPresetProfile.matchBuiltIn(cleanOpts)?.id ?: "custom"
        val folder = cleanOpts.namingConfig.outputSubfolder
        writeMutex.withLock {
            exportHistoryDao.insertEntry(
                ExportHistoryEntity(
                    batchId = "single",
                    sourceUri = sourceUri,
                    sourceDisplayName = sourceDisplayName,
                    outputUri = null,
                    outputDisplayName = sourceDisplayName,
                    presetId = presetId,
                    formatName = cleanOpts.format.name,
                    metadataMode = cleanOpts.effectiveMetadataMode.name,
                    outputWidth = 0,
                    outputHeight = 0,
                    fileSizeBytes = 0L,
                    status = BatchExportItemStatus.FAILED.name,
                    errorMessage = errorMessage,
                    outputSubfolder = folder,
                    diagnosticSummary = "Failed targeting Pictures/$folder (${cleanOpts.format.displayName}): $errorMessage",
                    durationMs = 0L,
                    createdAtMillis = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun recordBatchItem(
        batchId: String,
        options: ExportOptions,
        item: BatchExportItemResult
    ) = withContext(dispatchers.io) {
        val cleanOpts = options.sanitized()
        val presetId = cleanOpts.activePresetId ?: ExportPresetProfile.matchBuiltIn(cleanOpts)?.id ?: "custom"
        val folder = item.outputSubfolder.ifBlank { cleanOpts.namingConfig.outputSubfolder }
        val diagSummary = when (item.status) {
            BatchExportItemStatus.SUCCEEDED -> "Batch $batchId • Pictures/$folder • ${item.durationMs}ms"
            BatchExportItemStatus.CANCELLED -> "Batch $batchId • Cancelled before saving"
            BatchExportItemStatus.FAILED -> "Batch $batchId • ${item.errorMessage ?: "Export error"}"
            else -> "Batch $batchId"
        }
        writeMutex.withLock {
            exportHistoryDao.insertEntry(
                ExportHistoryEntity(
                    batchId = batchId,
                    sourceUri = item.sourceUriString,
                    sourceDisplayName = item.displayName,
                    outputUri = item.outputUriString,
                    outputDisplayName = item.outputDisplayName ?: item.displayName,
                    presetId = presetId,
                    formatName = cleanOpts.format.name,
                    metadataMode = cleanOpts.effectiveMetadataMode.name,
                    outputWidth = item.outputWidth,
                    outputHeight = item.outputHeight,
                    fileSizeBytes = item.fileSizeBytes,
                    status = item.status.name,
                    errorMessage = item.errorMessage,
                    outputSubfolder = folder,
                    diagnosticSummary = diagSummary,
                    durationMs = item.durationMs,
                    createdAtMillis = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun deleteEntry(id: Long) = withContext(dispatchers.io) {
        writeMutex.withLock {
            exportHistoryDao.deleteById(id)
        }
    }

    suspend fun clearHistory() = withContext(dispatchers.io) {
        writeMutex.withLock {
            exportHistoryDao.clearAll()
        }
    }

    private fun ExportHistoryEntity.toDomain(): ExportHistoryRecord = ExportHistoryRecord(
        id = id,
        batchId = batchId,
        sourceUri = sourceUri,
        sourceDisplayName = sourceDisplayName,
        outputUri = outputUri,
        outputDisplayName = outputDisplayName,
        presetId = presetId,
        format = ExportFormat.fromStoredName(formatName),
        metadataMode = ExportMetadataMode.fromStoredName(metadataMode)
            ?: ExportMetadataMode.PRESERVE_ESSENTIAL,
        outputWidth = outputWidth,
        outputHeight = outputHeight,
        fileSizeBytes = fileSizeBytes,
        status = runCatching { BatchExportItemStatus.valueOf(status) }
            .getOrDefault(BatchExportItemStatus.SUCCEEDED),
        errorMessage = errorMessage,
        outputSubfolder = outputSubfolder.ifBlank { ExportNamingConfig.DEFAULT_SUBFOLDER },
        diagnosticSummary = diagnosticSummary,
        durationMs = durationMs,
        createdAtMillis = createdAtMillis
    )
}
