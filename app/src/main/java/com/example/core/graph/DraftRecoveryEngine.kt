package com.example.core.graph

import com.example.core.common.AppResult
import com.example.core.imaging.MaskComponent
import com.example.domain.model.ProjectDraft

enum class DraftRecoverySource {
    NONE,
    SAVED_ROOM_DRAFT,
    PROCESS_DEATH_SESSION,
    CONFLICT_NEWEST_SESSION
}

data class DraftRecoveryResolution(
    val resolvedGraph: EditGraph,
    val source: DraftRecoverySource,
    val shouldReplaceHistoryBaseline: Boolean,
    val shouldFlushToRoomImmediately: Boolean,
    val shouldNotifyRecoveryBanner: Boolean,
    val recoveredTimestampMillis: Long,
    val editedNodeCount: Int
)

/**
 * Pure-Kotlin coordinator for offline `.pxe` draft auto-save & process-death recovery.
 *
 * Resolves state deterministically between `SavedStateHandle` (in-flight edits if the app process
 * was killed mid-debounce) and Room `ProjectDraft` storage, and guarantees `SavedStateHandle`
 * payloads never exceed Android Binder limits when large inline smart-mask alpha mattes exist.
 */
object DraftRecoveryEngine {

    const val MAX_SAVED_STATE_JSON_CHARS = 180_000

    fun resolveInitialDraft(
        photoUri: String,
        savedStateGraph: EditGraph?,
        hadSavedGraphOnInit: Boolean,
        persistedDraft: ProjectDraft?,
        nowMillis: Long = System.currentTimeMillis()
    ): DraftRecoveryResolution {
        val persistedGraph = persistedDraft?.graphJson?.let { json ->
            (PxeRecipeCodec.decode(json) as? AppResult.Success)?.data?.graph
                ?.takeIf { it.nodes.isNotEmpty() }
                ?.copy(sourceUri = photoUri)
        }

        if (savedStateGraph != null && hadSavedGraphOnInit) {
            val normalizedSaved = savedStateGraph.copy(sourceUri = photoUri)
            val savedHasEdits = hasMeaningfulEdits(normalizedSaved)
            val matchesPersisted = persistedGraph != null &&
                SnapshotComparisonEngine.hasEquivalentGraph(normalizedSaved, persistedGraph)

            val source = when {
                !matchesPersisted && persistedGraph != null -> DraftRecoverySource.CONFLICT_NEWEST_SESSION
                !matchesPersisted -> DraftRecoverySource.PROCESS_DEATH_SESSION
                savedHasEdits -> DraftRecoverySource.SAVED_ROOM_DRAFT
                else -> DraftRecoverySource.NONE
            }
            val editedCount = countEditedNodes(normalizedSaved)
            val shouldFlush = savedHasEdits && !matchesPersisted
            val shouldNotify = savedHasEdits && !matchesPersisted
            return DraftRecoveryResolution(
                resolvedGraph = normalizedSaved,
                source = source,
                shouldReplaceHistoryBaseline = false,
                shouldFlushToRoomImmediately = shouldFlush,
                shouldNotifyRecoveryBanner = shouldNotify,
                recoveredTimestampMillis = persistedDraft?.updatedAtMillis ?: nowMillis,
                editedNodeCount = editedCount
            )
        }

        if (persistedGraph != null && hasMeaningfulEdits(persistedGraph)) {
            return DraftRecoveryResolution(
                resolvedGraph = persistedGraph,
                source = DraftRecoverySource.SAVED_ROOM_DRAFT,
                shouldReplaceHistoryBaseline = true,
                shouldFlushToRoomImmediately = false,
                shouldNotifyRecoveryBanner = true,
                recoveredTimestampMillis = persistedDraft.updatedAtMillis,
                editedNodeCount = countEditedNodes(persistedGraph)
            )
        }

        val fallback = EditGraph.defaultStudioGraph(photoUri)
        return DraftRecoveryResolution(
            resolvedGraph = fallback,
            source = DraftRecoverySource.NONE,
            shouldReplaceHistoryBaseline = false,
            shouldFlushToRoomImmediately = false,
            shouldNotifyRecoveryBanner = false,
            recoveredTimestampMillis = 0L,
            editedNodeCount = 0
        )
    }

    fun hasMeaningfulEdits(graph: EditGraph): Boolean =
        graph.hasActiveAdjustments() ||
            graph.activeLook != null ||
            graph.nodes.size != EditGraph.defaultStudioGraph(graph.sourceUri).nodes.size

    fun countEditedNodes(graph: EditGraph): Int {
        var count = 0
        for (node in graph.nodes) {
            if (!node.isEnabled) continue
            val baseline = EditGraph.defaultNodeForKind(node.kind, node.id)
            val edited = node.parameters != baseline.parameters ||
                node.blendMode != BlendMode.NORMAL ||
                kotlin.math.abs(node.clampedOpacity - 1f) > 0.001f ||
                node.hasActiveMask
            if (edited) count++
        }
        return if (count == 0 && graph.activeLook != null) 1 else count
    }

    /**
     * Serializes an [EditGraph] compactly for Android `SavedStateHandle`. If the encoded JSON
     * exceeds [maxChars] due to large base64 smart-mask mattes, strips those inline mattes so
     * `SubjectSegmentation.needsGeneration` can re-hydrate them seamlessly without risking
     * `TransactionTooLargeException`, while Room `.pxe` storage retains the full payload.
     */
    fun compactGraphJsonForSavedState(
        graph: EditGraph,
        maxChars: Int = MAX_SAVED_STATE_JSON_CHARS
    ): String {
        val fullJson = graph.toCompactJson()
        if (fullJson.length <= maxChars) return fullJson

        var trimmed = graph
        for (node in graph.nodes) {
            val stack = node.effectiveMaskStack() ?: continue
            val hasInlineMatte = stack.components.any {
                it is MaskComponent.SubjectSegmentation && it.alphaB64.isNotEmpty()
            }
            if (!hasInlineMatte) continue
            val nextStack = stack.copy(
                components = stack.components.map { comp ->
                    if (comp is MaskComponent.SubjectSegmentation && comp.alphaB64.isNotEmpty()) {
                        comp.copy(alphaB64 = "", maskWidth = 0, maskHeight = 0)
                    } else {
                        comp
                    }
                }
            )
            trimmed = trimmed.setNodeMaskStack(node.id, nextStack)
        }
        val trimmedJson = trimmed.toCompactJson()
        return if (trimmedJson.length <= maxChars) {
            trimmedJson
        } else {
            EditGraph.defaultStudioGraph(graph.sourceUri)
                .withActiveLook(graph.activeLook)
                .toCompactJson()
        }
    }
}
