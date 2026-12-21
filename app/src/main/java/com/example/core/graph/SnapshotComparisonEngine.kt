package com.example.core.graph

import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.SelectivePointsNodeParams

enum class SnapshotChangeType(val badgeLabel: String) {
    MODIFIED("Modified"),
    ADDED_IN_SNAPSHOT("Only in Snapshot"),
    REMOVED_IN_SNAPSHOT("Only in Current")
}

data class SnapshotNodeChange(
    val nodeId: EditNodeId,
    val label: String,
    val kind: EditNodeKind,
    val changeType: SnapshotChangeType
)

data class SnapshotInspectionSummary(
    val snapshotId: String,
    val snapshotName: String,
    val createdAtMillis: Long,
    val totalNodeCount: Int,
    val activeNodeCount: Int,
    val editedNodeCount: Int,
    val maskedNodeCount: Int,
    val activeLookLabel: String?,
    val hasCropOrTransform: Boolean,
    val hasHealSpots: Boolean,
    val hasSelectivePoints: Boolean,
    val matchesCurrentGraph: Boolean,
    val lookDiffersFromCurrent: Boolean,
    val nodeChangesVsCurrent: List<SnapshotNodeChange>,
    val layerCount: Int = 0,
    val layersDifferFromCurrent: Boolean = false
) {
    val diffCount: Int
        get() = nodeChangesVsCurrent.size +
            (if (lookDiffersFromCurrent) 1 else 0) +
            (if (layersDifferFromCurrent) 1 else 0)
}

/**
 * Pure-Kotlin snapshot inspector and structural diff engine comparing any saved [EditSnapshot]
 * against the active [EditGraph] using deterministic node fingerprints.
 */
object SnapshotComparisonEngine {

    fun inspect(snapshot: EditSnapshot, currentGraph: EditGraph): SnapshotInspectionSummary {
        val snapGraph = snapshot.graph
        val activeNodes = snapGraph.nodes.count { it.isEnabled }
        val editedNodes = snapGraph.nodes.count { it.isEnabled && isNodeEdited(it) }
        val maskedNodes = snapGraph.nodes.count { it.hasActiveMask }

        val activeLookLabel = snapGraph.activeLook?.let { look ->
            val pct = (look.strength * 100f).toInt().coerceIn(0, 150)
            "${look.lookName} ($pct%)"
        }

        val hasCrop = snapGraph.nodes.any { node ->
            node.kind == EditNodeKind.CROP_TRANSFORM && node.isEnabled && isNodeEdited(node)
        }
        val hasHeal = snapGraph.nodes.any { node ->
            node.kind == EditNodeKind.HEAL_RETOUCH &&
                node.isEnabled &&
                HealingNodeParams.fromNode(node).strokes.isNotEmpty()
        }
        val hasSelective = snapGraph.nodes.any { node ->
            node.kind == EditNodeKind.SELECTIVE_POINTS &&
                node.isEnabled &&
                SelectivePointsNodeParams.fromNode(node).points.isNotEmpty()
        }

        val snapById = snapGraph.nodes.associateBy { it.id }
        val currentById = currentGraph.nodes.associateBy { it.id }
        val changes = mutableListOf<SnapshotNodeChange>()

        for (snapNode in snapGraph.nodes) {
            val curNode = currentById[snapNode.id]
            if (curNode == null) {
                changes.add(
                    SnapshotNodeChange(
                        nodeId = snapNode.id,
                        label = snapNode.label,
                        kind = snapNode.kind,
                        changeType = SnapshotChangeType.ADDED_IN_SNAPSHOT
                    )
                )
            } else {
                val snapFp = EditGraphDirtyTracker.computeNodeFingerprint(snapNode)
                val curFp = EditGraphDirtyTracker.computeNodeFingerprint(curNode)
                if (snapFp != curFp) {
                    changes.add(
                        SnapshotNodeChange(
                            nodeId = snapNode.id,
                            label = snapNode.label,
                            kind = snapNode.kind,
                            changeType = SnapshotChangeType.MODIFIED
                        )
                    )
                }
            }
        }

        for (curNode in currentGraph.nodes) {
            if (curNode.id !in snapById) {
                changes.add(
                    SnapshotNodeChange(
                        nodeId = curNode.id,
                        label = curNode.label,
                        kind = curNode.kind,
                        changeType = SnapshotChangeType.REMOVED_IN_SNAPSHOT
                    )
                )
            }
        }

        val orderDiffers = changes.isEmpty() &&
            snapGraph.orderedNodesForExecution().map { it.id } != currentGraph.orderedNodesForExecution().map { it.id }
        val lookDiffers = snapGraph.activeLook?.sanitized() != currentGraph.activeLook?.sanitized()
        val layersDiffer = !areLayersEquivalent(snapGraph.layers, currentGraph.layers)
        val matchesCurrent = changes.isEmpty() && !orderDiffers && !lookDiffers && !layersDiffer

        return SnapshotInspectionSummary(
            snapshotId = snapshot.id,
            snapshotName = snapshot.name,
            createdAtMillis = snapshot.createdAtMillis,
            totalNodeCount = snapGraph.nodes.size,
            activeNodeCount = activeNodes,
            editedNodeCount = editedNodes,
            maskedNodeCount = maskedNodes,
            activeLookLabel = activeLookLabel,
            hasCropOrTransform = hasCrop,
            hasHealSpots = hasHeal,
            hasSelectivePoints = hasSelective,
            matchesCurrentGraph = matchesCurrent,
            lookDiffersFromCurrent = lookDiffers,
            nodeChangesVsCurrent = changes,
            layerCount = snapGraph.layers.size,
            layersDifferFromCurrent = layersDiffer
        )
    }

    fun hasEquivalentGraph(a: EditGraph, b: EditGraph): Boolean {
        if (a.activeLook?.sanitized() != b.activeLook?.sanitized()) return false
        if (!areLayersEquivalent(a.layers, b.layers)) return false
        val aOrdered = a.orderedNodesForExecution()
        val bOrdered = b.orderedNodesForExecution()
        if (aOrdered.size != bOrdered.size) return false
        for (i in aOrdered.indices) {
            val fpA = EditGraphDirtyTracker.computeNodeFingerprint(aOrdered[i])
            val fpB = EditGraphDirtyTracker.computeNodeFingerprint(bOrdered[i])
            if (fpA != fpB) return false
        }
        return true
    }

    private fun areLayersEquivalent(a: List<EditLayer>, b: List<EditLayer>): Boolean {
        if (a.size != b.size) return false
        val sa = a.sortedBy { it.order }
        val sb = b.sortedBy { it.order }
        for (i in sa.indices) {
            if (sa[i].name != sb[i].name) return false
            if (EditLayer.computeLayerFingerprint(sa[i]) != EditLayer.computeLayerFingerprint(sb[i])) return false
        }
        return true
    }

    private fun isNodeEdited(node: EditNode): Boolean {
        val baseline = EditGraph.defaultNodeForKind(node.kind, node.id).copy(layerId = node.layerId)
        return node.parameters != baseline.parameters ||
            node.blendMode != baseline.blendMode ||
            kotlin.math.abs(node.clampedOpacity - 1f) > 0.001f ||
            node.hasActiveMask
    }
}
