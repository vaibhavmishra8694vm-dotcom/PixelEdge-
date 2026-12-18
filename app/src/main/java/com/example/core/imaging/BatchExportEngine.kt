package com.example.core.imaging

import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.graph.EditGraph
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.ml.DeviceHardwareProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Sequential/chunked 100% offline batch exporter driving multiple photos and `.pxe` edit recipes
 * through the 16-bit scene-referred tiled GPU pipeline with item-level fault isolation,
 * structured cancellation cleanup, and deterministic per-item + overall progress tracking.
 */
class BatchExportEngine(
    private val dispatchers: DispatcherProvider,
    private val singleItemExporter: BatchSingleItemExporter
) {

    suspend fun runBatch(
        items: List<BatchExportItemInput>,
        options: ExportOptions,
        hardwareProfile: DeviceHardwareProfile,
        batchId: String = "batch_${UUID.randomUUID().toString().take(8)}",
        hardwareProfileProvider: (suspend () -> DeviceHardwareProfile)? = null,
        defaultGraphProvider: suspend (BatchExportItemInput) -> EditGraph = { input ->
            EditGraph.defaultStudioGraph(input.sourceUriString)
        },
        onProgress: (BatchExportProgressState) -> Unit = {},
        onItemCompleted: suspend (BatchExportItemResult) -> Unit = {}
    ): BatchExportSummary = withContext(dispatchers.default) {
        val cleanOptions = options.sanitized()
        val startMs = System.currentTimeMillis()
        val total = items.size

        if (total == 0) {
            val emptySummary = BatchExportSummary(
                batchId = batchId,
                totalCount = 0,
                succeededCount = 0,
                failedCount = 0,
                cancelledCount = 0,
                wasCancelled = false,
                totalOutputBytes = 0L,
                durationMs = 0L,
                items = emptyList()
            )
            onProgress(
                BatchExportProgressState(
                    batchId = batchId,
                    isRunning = false,
                    totalCount = 0,
                    completedCount = 0,
                    statusMessage = "No items queued for export.",
                    summary = emptySummary
                )
            )
            return@withContext emptySummary
        }

        val workingResults = items.map { input ->
            BatchExportItemResult(
                itemId = input.itemId,
                sourceUriString = input.sourceUriString,
                displayName = input.displayName,
                status = BatchExportItemStatus.QUEUED
            )
        }.toMutableList()

        var completedCount = 0
        var totalBytes = 0L

        for ((index, input) in items.withIndex()) {
            try {
                coroutineContext.ensureActive()
            } catch (ce: CancellationException) {
                markRemainingCancelled(workingResults, startIndex = index)
                val cancelledSummary = buildSummary(batchId, workingResults, totalBytes, startMs, wasCancelled = true)
                withContext(NonCancellable) {
                    workingResults.drop(index).forEach { cancelledItem ->
                        runCatching { onItemCompleted(cancelledItem) }
                    }
                    onProgress(
                        BatchExportProgressState(
                            batchId = batchId,
                            isRunning = false,
                            isCancelled = true,
                            totalCount = total,
                            completedCount = completedCount,
                            currentIndex = index,
                            currentItemName = input.displayName,
                            items = workingResults.toList(),
                            statusMessage = "Batch export cancelled (${cancelledSummary.succeededCount} saved, ${cancelledSummary.cancelledCount} cancelled).",
                            summary = cancelledSummary
                        )
                    )
                }
                throw ce
            }

            workingResults[index] = workingResults[index].copy(status = BatchExportItemStatus.RUNNING)
            val initialItemProgress = ExportProgressState(
                phase = ExportPhase.PREPARING,
                statusMessage = "Preparing ${input.displayName}…"
            )
            onProgress(
                BatchExportProgressState(
                    batchId = batchId,
                    isRunning = true,
                    totalCount = total,
                    completedCount = completedCount,
                    currentIndex = index,
                    currentItemName = input.displayName,
                    currentItemProgress = initialItemProgress,
                    items = workingResults.toList(),
                    statusMessage = "Exporting ${index + 1} of $total: ${input.displayName}"
                )
            )

            val itemStartMs = System.currentTimeMillis()
            val itemResult: BatchExportItemResult = try {
                val resolvedGraph = resolveItemGraph(input, defaultGraphProvider)
                when (resolvedGraph) {
                    is AppResult.Error -> {
                        BatchExportItemResult(
                            itemId = input.itemId,
                            sourceUriString = input.sourceUriString,
                            displayName = input.displayName,
                            status = BatchExportItemStatus.FAILED,
                            durationMs = (System.currentTimeMillis() - itemStartMs).coerceAtLeast(1L),
                            errorMessage = resolvedGraph.message
                        )
                    }
                    is AppResult.Success -> {
                        val activeProfile = runCatching { hardwareProfileProvider?.invoke() }.getOrNull()
                            ?: hardwareProfile
                        val exportRes = singleItemExporter.exportPhoto(
                            sourceUriString = input.sourceUriString,
                            sourceDisplayName = input.displayName,
                            graph = resolvedGraph.data,
                            options = cleanOptions,
                            hardwareProfile = activeProfile,
                            itemSequence = cleanOptions.namingConfig.sequenceStart + index,
                            timestampMillis = startMs,
                            onProgress = { itemProgress ->
                                onProgress(
                                    BatchExportProgressState(
                                        batchId = batchId,
                                        isRunning = true,
                                        totalCount = total,
                                        completedCount = completedCount,
                                        currentIndex = index,
                                        currentItemName = input.displayName,
                                        currentItemProgress = itemProgress,
                                        items = workingResults.toList(),
                                        statusMessage = "Exporting ${index + 1} of $total: ${input.displayName}"
                                    )
                                )
                            }
                        )
                        when (exportRes) {
                            is AppResult.Success -> {
                                val data = exportRes.data
                                totalBytes += data.fileSizeBytes
                                BatchExportItemResult(
                                    itemId = input.itemId,
                                    sourceUriString = input.sourceUriString,
                                    displayName = input.displayName,
                                    status = BatchExportItemStatus.SUCCEEDED,
                                    outputUriString = data.uriString,
                                    outputDisplayName = data.displayName,
                                    outputWidth = data.outputWidth,
                                    outputHeight = data.outputHeight,
                                    fileSizeBytes = data.fileSizeBytes,
                                    outputSubfolder = data.outputSubfolder,
                                    durationMs = data.durationMs
                                )
                            }
                            is AppResult.Error -> {
                                BatchExportItemResult(
                                    itemId = input.itemId,
                                    sourceUriString = input.sourceUriString,
                                    displayName = input.displayName,
                                    status = BatchExportItemStatus.FAILED,
                                    durationMs = (System.currentTimeMillis() - itemStartMs).coerceAtLeast(1L),
                                    errorMessage = exportRes.message
                                )
                            }
                            AppResult.Loading -> {
                                BatchExportItemResult(
                                    itemId = input.itemId,
                                    sourceUriString = input.sourceUriString,
                                    displayName = input.displayName,
                                    status = BatchExportItemStatus.FAILED,
                                    durationMs = (System.currentTimeMillis() - itemStartMs).coerceAtLeast(1L),
                                    errorMessage = "Export did not complete."
                                )
                            }
                        }
                    }
                    AppResult.Loading -> {
                        BatchExportItemResult(
                            itemId = input.itemId,
                            sourceUriString = input.sourceUriString,
                            displayName = input.displayName,
                            status = BatchExportItemStatus.FAILED,
                            durationMs = (System.currentTimeMillis() - itemStartMs).coerceAtLeast(1L),
                            errorMessage = "Recipe unavailable."
                        )
                    }
                }
            } catch (ce: CancellationException) {
                markRemainingCancelled(workingResults, startIndex = index)
                val cancelledSummary = buildSummary(batchId, workingResults, totalBytes, startMs, wasCancelled = true)
                withContext(NonCancellable) {
                    workingResults.drop(index).forEach { cancelledItem ->
                        runCatching { onItemCompleted(cancelledItem) }
                    }
                    onProgress(
                        BatchExportProgressState(
                            batchId = batchId,
                            isRunning = false,
                            isCancelled = true,
                            totalCount = total,
                            completedCount = completedCount,
                            currentIndex = index,
                            currentItemName = input.displayName,
                            items = workingResults.toList(),
                            statusMessage = "Batch export cancelled (${cancelledSummary.succeededCount} saved, ${cancelledSummary.cancelledCount} cancelled).",
                            summary = cancelledSummary
                        )
                    )
                }
                throw ce
            } catch (t: Throwable) {
                // Item-level fault isolation: failed item does NOT abort subsequent valid items
                BatchExportItemResult(
                    itemId = input.itemId,
                    sourceUriString = input.sourceUriString,
                    displayName = input.displayName,
                    status = BatchExportItemStatus.FAILED,
                    durationMs = (System.currentTimeMillis() - itemStartMs).coerceAtLeast(1L),
                    errorMessage = t.localizedMessage ?: "Unexpected export failure"
                )
            }

            workingResults[index] = itemResult
            completedCount = index + 1
            runCatching { onItemCompleted(itemResult) }

            onProgress(
                BatchExportProgressState(
                    batchId = batchId,
                    isRunning = completedCount < total,
                    totalCount = total,
                    completedCount = completedCount,
                    currentIndex = index,
                    currentItemName = input.displayName,
                    currentItemProgress = ExportProgressState(
                        phase = if (itemResult.status == BatchExportItemStatus.SUCCEEDED) {
                            ExportPhase.COMPLETE
                        } else {
                            ExportPhase.ERROR
                        },
                        statusMessage = itemResult.errorMessage ?: "Saved ${itemResult.outputDisplayName ?: input.displayName}"
                    ),
                    items = workingResults.toList(),
                    statusMessage = "Completed $completedCount of $total…"
                )
            )
            if (index < total - 1) {
                yield()
            }
        }

        val finalSummary = buildSummary(batchId, workingResults, totalBytes, startMs, wasCancelled = false)
        onProgress(
            BatchExportProgressState(
                batchId = batchId,
                isRunning = false,
                isCancelled = false,
                totalCount = total,
                completedCount = total,
                currentIndex = total - 1,
                currentItemName = items.last().displayName,
                items = workingResults.toList(),
                statusMessage = buildCompletionMessage(finalSummary),
                summary = finalSummary
            )
        )
        return@withContext finalSummary
    }

    private suspend fun resolveItemGraph(
        input: BatchExportItemInput,
        defaultGraphProvider: suspend (BatchExportItemInput) -> EditGraph
    ): AppResult<EditGraph> {
        input.overrideGraph?.let { graph ->
            return AppResult.Success(graph.copy(sourceUri = input.sourceUriString))
        }
        val recipeJson = input.overrideRecipePxeJson?.takeIf { it.isNotBlank() }
        if (recipeJson != null) {
            val recovery = PxeIntegrityEngine.decodeWithIntegrityRecovery(recipeJson, input.sourceUriString)
            val recoveredDoc = recovery.document
            return if (recoveredDoc != null) {
                AppResult.Success(recoveredDoc.graph.copy(sourceUri = input.sourceUriString))
            } else {
                AppResult.Error(recovery.errorMessage?.takeIf { it.isNotBlank() } ?: "Invalid .pxe recipe.")
            }
        }
        val base = defaultGraphProvider(input)
        return AppResult.Success(
            if (base.sourceUri == input.sourceUriString) base else base.copy(sourceUri = input.sourceUriString)
        )
    }

    private fun markRemainingCancelled(results: MutableList<BatchExportItemResult>, startIndex: Int) {
        for (i in startIndex until results.size) {
            val prev = results[i]
            if (prev.status == BatchExportItemStatus.QUEUED || prev.status == BatchExportItemStatus.RUNNING) {
                results[i] = prev.copy(
                    status = BatchExportItemStatus.CANCELLED,
                    errorMessage = "Cancelled by user"
                )
            }
        }
    }

    private fun buildSummary(
        batchId: String,
        results: List<BatchExportItemResult>,
        totalBytes: Long,
        startMs: Long,
        wasCancelled: Boolean
    ): BatchExportSummary = BatchExportSummary(
        batchId = batchId,
        totalCount = results.size,
        succeededCount = results.count { it.status == BatchExportItemStatus.SUCCEEDED },
        failedCount = results.count { it.status == BatchExportItemStatus.FAILED },
        cancelledCount = results.count { it.status == BatchExportItemStatus.CANCELLED },
        wasCancelled = wasCancelled,
        totalOutputBytes = totalBytes,
        durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
        items = results.toList()
    )

    private fun buildCompletionMessage(summary: BatchExportSummary): String = when {
        summary.failedCount == 0 && summary.cancelledCount == 0 ->
            "Batch finished: ${summary.succeededCount} of ${summary.totalCount} saved"
        summary.succeededCount == 0 ->
            "Batch finished with ${summary.failedCount} failed"
        else ->
            "${summary.succeededCount} saved • ${summary.failedCount} failed"
    }
}
