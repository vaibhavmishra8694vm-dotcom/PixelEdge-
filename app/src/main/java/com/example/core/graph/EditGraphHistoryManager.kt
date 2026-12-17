package com.example.core.graph

/**
 * Represents one recorded transition in the unlimited undo/redo history stack.
 */
data class HistoryEntry(
    val graph: EditGraph,
    val actionLabel: String,
    val timestampMillis: Long = System.currentTimeMillis()
)

data class EditHistoryState(
    val currentGraph: EditGraph,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val undoDepth: Int,
    val redoDepth: Int,
    val showBeforeOriginal: Boolean,
    val snapshots: List<EditSnapshot>,
    val lastActionLabel: String
)

/**
 * Pure in-memory unlimited Undo/Redo history manager, Before/After toggle, and named Snapshots
 * store operating exclusively on immutable [EditGraph] values.
 */
class EditGraphHistoryManager(
    initialGraph: EditGraph,
    initialSnapshots: List<EditSnapshot> = emptyList(),
    initialShowBeforeOriginal: Boolean = false
) {
    private val undoStack = ArrayDeque<HistoryEntry>()
    private val redoStack = ArrayDeque<HistoryEntry>()
    private val snapshotList = initialSnapshots.toMutableList()

    private var current: EditGraph = initialGraph
    private var showOriginal: Boolean = initialShowBeforeOriginal
    private var lastAction: String = "Initial"

    fun state(): EditHistoryState = EditHistoryState(
        currentGraph = current,
        canUndo = undoStack.isNotEmpty(),
        canRedo = redoStack.isNotEmpty(),
        undoDepth = undoStack.size,
        redoDepth = redoStack.size,
        showBeforeOriginal = showOriginal,
        snapshots = snapshotList.toList(),
        lastActionLabel = lastAction
    )

    /**
     * Commits a new immutable graph revision onto the unlimited undo stack and clears redo branch.
     * Passing [coalesceSameAction] merges rapid consecutive slider drags with the same [actionLabel]
     * without polluting the undo stack with intermediate drag frames.
     */
    fun commit(
        newGraph: EditGraph,
        actionLabel: String,
        coalesceSameAction: Boolean = false
    ): EditHistoryState {
        if (newGraph.nodes == current.nodes &&
            newGraph.sourceUri == current.sourceUri &&
            newGraph.activeLook == current.activeLook
        ) {
            return state()
        }
        val shouldCoalesce = coalesceSameAction &&
            undoStack.isNotEmpty() &&
            lastAction == actionLabel
        if (!shouldCoalesce) {
            undoStack.addLast(HistoryEntry(graph = current, actionLabel = lastAction))
        }
        redoStack.clear()
        current = newGraph
        showOriginal = false
        lastAction = actionLabel
        return state()
    }

    fun undo(): EditHistoryState {
        val previous = undoStack.removeLastOrNull() ?: return state()
        redoStack.addLast(HistoryEntry(graph = current, actionLabel = lastAction))
        current = previous.graph
        lastAction = previous.actionLabel
        return state()
    }

    fun redo(): EditHistoryState {
        val next = redoStack.removeLastOrNull() ?: return state()
        undoStack.addLast(HistoryEntry(graph = current, actionLabel = lastAction))
        current = next.graph
        lastAction = next.actionLabel
        return state()
    }

    fun toggleBeforeAfter(): EditHistoryState {
        showOriginal = !showOriginal
        return state()
    }

    fun setBeforeAfter(showOriginal: Boolean): EditHistoryState {
        this.showOriginal = showOriginal
        return state()
    }

    fun resetNode(nodeId: EditNodeId): EditHistoryState {
        val next = current.resetNode(nodeId)
        val label = current.findNode(nodeId)?.label ?: "Node"
        return commit(next, "Reset $label")
    }

    fun resetAll(): EditHistoryState =
        commit(current.resetAll(), "Reset All")

    fun createSnapshot(name: String): Pair<EditSnapshot, EditHistoryState> {
        val trimmed = name.trim().ifEmpty { "Snapshot ${snapshotList.size + 1}" }
        val snapshot = EditSnapshot(
            name = trimmed,
            createdAtMillis = System.currentTimeMillis(),
            graph = current
        )
        snapshotList.add(0, snapshot)
        return snapshot to state()
    }

    fun restoreSnapshot(snapshotId: String): EditHistoryState {
        val snap = snapshotList.firstOrNull { it.id == snapshotId } ?: return state()
        return commit(snap.graph.copy(sourceUri = current.sourceUri), "Snapshot: ${snap.name}")
    }

    fun deleteSnapshot(snapshotId: String): EditHistoryState {
        snapshotList.removeAll { it.id == snapshotId }
        return state()
    }

    fun replaceSnapshots(snapshots: List<EditSnapshot>): EditHistoryState {
        snapshotList.clear()
        snapshotList.addAll(snapshots)
        return state()
    }

    fun replaceFromImportedRecipe(
        importedGraph: EditGraph,
        importedSnapshots: List<EditSnapshot>
    ): EditHistoryState {
        val mergedGraph = importedGraph.copy(sourceUri = current.sourceUri)
        val nextState = commit(mergedGraph, "Import .pxe Recipe")
        if (importedSnapshots.isNotEmpty()) {
            val existingIds = snapshotList.map { it.id }.toSet()
            val newOnes = importedSnapshots.filterNot { it.id in existingIds }
            snapshotList.addAll(0, newOnes)
            return state()
        }
        return nextState
    }
}
