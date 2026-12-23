package com.example.core.graph

import com.example.core.imaging.StudioLookPreset
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class BulkApplySummary(
    val totalCount: Int,
    val appliedCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val wasCancelled: Boolean
)

/**
 * Sequential, cancellable bulk edit applier. Checks cancellation **before** computing and
 * **before** persisting each photo's draft so stopping mid-way never leaves half-written drafts.
 */
object BulkEditApplyRunner {

    suspend fun applyToPhotos(
        targets: List<PhotoAsset>,
        policy: BulkConflictPolicy,
        loadExistingDraft: suspend (photoUri: String) -> ProjectDraft?,
        saveDraft: suspend (draft: ProjectDraft) -> Unit,
        applyToGraph: (targetGraph: EditGraph, mode: EditPasteMode) -> EditPasteResult,
        onProgress: (completed: Int, total: Int, applied: Int, skipped: Int, failed: Int) -> Unit = { _, _, _, _, _ -> }
    ): BulkApplySummary {
        val total = targets.size
        var completed = 0
        var applied = 0
        var skipped = 0
        var failed = 0
        var cancelled = false

        val pasteMode = if (policy == BulkConflictPolicy.REPLACE) EditPasteMode.REPLACE else EditPasteMode.MERGE

        for (photo in targets) {
            try {
                currentCoroutineContext().ensureActive()
                val existingDraft = loadExistingDraft(photo.uriString)
                val existingGraph = existingDraft?.graphJson?.let { raw ->
                    PxeIntegrityEngine.decodeWithIntegrityRecovery(raw, photo.uriString).document?.graph
                }
                val hasExistingEdits = existingGraph != null && DraftRecoveryEngine.hasMeaningfulEdits(existingGraph)

                if (policy == BulkConflictPolicy.SKIP_EXISTING && hasExistingEdits) {
                    skipped++
                    completed++
                    onProgress(completed, total, applied, skipped, failed)
                    continue
                }

                val baseGraph = existingGraph ?: EditGraph.defaultStudioGraph(photo.uriString)
                val pasteResult = applyToGraph(baseGraph, pasteMode)
                val encoded = PxeRecipeCodec.encode(
                    graph = pasteResult.graph,
                    snapshots = emptyList(),
                    pretty = false
                )

                // Guard right before write so cancellation never writes a partial/unwanted draft
                currentCoroutineContext().ensureActive()
                val now = System.currentTimeMillis()
                saveDraft(
                    ProjectDraft(
                        photoUri = photo.uriString,
                        displayName = photo.displayName,
                        formatName = photo.format.name,
                        width = photo.width,
                        height = photo.height,
                        graphJson = encoded,
                        updatedAtMillis = now
                    )
                )
                applied++
            } catch (_: CancellationException) {
                cancelled = true
                break
            } catch (_: Throwable) {
                failed++
            }
            completed++
            onProgress(completed, total, applied, skipped, failed)
        }

        return BulkApplySummary(
            totalCount = total,
            appliedCount = applied,
            skippedCount = skipped,
            failedCount = failed,
            wasCancelled = cancelled
        )
    }

    fun clipboardApplier(payload: EditClipboardPayload): (EditGraph, EditPasteMode) -> EditPasteResult =
        { target, mode -> EditClipboardEngine.pasteIntoGraph(target, payload, mode) }

    fun presetApplier(preset: StudioLookPreset): (EditGraph, EditPasteMode) -> EditPasteResult =
        { target, mode -> EditClipboardEngine.pastePresetIntoGraph(target, preset, mode) }
}
