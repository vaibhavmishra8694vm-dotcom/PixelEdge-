package com.example.core.graph

import com.example.core.common.AppResult
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft

enum class PxeProjectHealth {
    HEALTHY,
    MISSING_SOURCE,
    CORRUPT_DRAFT,
    REPAIRED_DRAFT
}

enum class PxeIntegrityIssueType {
    DUPLICATE_SNAPSHOT_ID,
    ORPHAN_SNAPSHOT_GROUP,
    CORRUPT_DRAFT_JSON,
    CORRUPT_SNAPSHOT_ENTRY,
    MISSING_SOURCE_URI
}

data class PxeIntegrityIssue(
    val photoUri: String,
    val type: PxeIntegrityIssueType,
    val detail: String,
    val autoRepaired: Boolean = false
)

data class PxeIntegrityAuditReport(
    val totalProjects: Int = 0,
    val healthyCount: Int = 0,
    val missingSourceCount: Int = 0,
    val corruptDraftCount: Int = 0,
    val duplicateSnapshotIdCount: Int = 0,
    val orphanSnapshotGroupCount: Int = 0,
    val repairedCount: Int = 0,
    val issues: List<PxeIntegrityIssue> = emptyList(),
    val lastAuditedAtMillis: Long = 0L
) {
    val hasIssues: Boolean
        get() = missingSourceCount > 0 ||
            corruptDraftCount > 0 ||
            duplicateSnapshotIdCount > 0 ||
            orphanSnapshotGroupCount > 0
}

data class PxeSafeDecodeResult(
    val document: PxeRecipeDocument?,
    val duplicateSnapshotIdsFixed: Int = 0,
    val skippedCorruptSnapshots: Int = 0,
    val skippedCorruptElements: Int = 0,
    val recoveredPartialDraft: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Pure-Kotlin integrity validator and recovery engine for `.pxe` recipes, Room drafts,
 * named snapshots, and orphaned/moved source URIs. Runs identically on Android and JVM tests.
 */
object PxeIntegrityEngine {

    /**
     * Ensures every snapshot carries a unique non-blank ID, rewriting colliding or blank IDs
     * deterministically (`<id>_2`, `<id>_3`, ...) without dropping any user snapshot.
     */
    fun deduplicateSnapshotIds(snapshots: List<EditSnapshot>): Pair<List<EditSnapshot>, Int> {
        if (snapshots.isEmpty()) return emptyList<EditSnapshot>() to 0
        val reservedIds = snapshots.mapNotNull { it.id.trim().takeIf { id -> id.isNotEmpty() } }.toMutableSet()
        val seenIds = HashSet<String>(snapshots.size)
        val result = ArrayList<EditSnapshot>(snapshots.size)
        var fixedCount = 0

        for ((index, snap) in snapshots.withIndex()) {
            val rawId = snap.id.trim()
            if (rawId.isNotEmpty() && rawId !in seenIds) {
                seenIds.add(rawId)
                result.add(snap)
            } else {
                val stem = rawId.ifEmpty { "snap_${snap.createdAtMillis.takeIf { it > 0L } ?: (index + 1)}" }
                var suffix = 2
                var candidate = "${stem}_$suffix"
                while (candidate in seenIds || candidate in reservedIds) {
                    suffix++
                    candidate = "${stem}_$suffix"
                }
                seenIds.add(candidate)
                reservedIds.add(candidate)
                fixedCount++
                result.add(snap.copy(id = candidate))
            }
        }
        return result to fixedCount
    }

    /**
     * Validates a `.pxe` JSON payload and, on partial corruption (e.g., a malformed snapshot entry,
     * corrupt individual node, or malformed look block), salvages every valid node & snapshot
     * instead of crashing or wiping user work.
     */
    fun decodeWithIntegrityRecovery(
        rawJson: String,
        fallbackSourceUri: String
    ): PxeSafeDecodeResult {
        if (rawJson.isBlank()) {
            return PxeSafeDecodeResult(document = null, errorMessage = "Recipe payload is empty.")
        }

        val strict = PxeRecipeCodec.decode(rawJson)
        if (strict is AppResult.Success) {
            val (deduped, fixedCount) = deduplicateSnapshotIds(strict.data.snapshots)
            val doc = strict.data.copy(
                graph = strict.data.graph.copy(
                    sourceUri = strict.data.graph.sourceUri.ifBlank { fallbackSourceUri }
                ),
                snapshots = deduped
            )
            return PxeSafeDecodeResult(
                document = doc,
                duplicateSnapshotIdsFixed = fixedCount,
                recoveredPartialDraft = false
            )
        }

        val parsedRoot = try {
            JsonParser(rawJson).parseRoot() as? Map<*, *>
        } catch (_: Throwable) {
            null
        } ?: return PxeSafeDecodeResult(
            document = null,
            errorMessage = (strict as? AppResult.Error)?.message ?: "Corrupted .pxe JSON syntax."
        )

        val format = parsedRoot["format"] as? String
        if (format != null && format != PxeRecipeCodec.FORMAT_TAG) {
            return PxeSafeDecodeResult(
                document = null,
                errorMessage = "Unsupported recipe format '$format'."
            )
        }

        val rawSchemaVersion = (parsedRoot["schemaVersion"] as? Number)?.toLong()
        if (rawSchemaVersion != null && rawSchemaVersion > EditGraph.CURRENT_SCHEMA_VERSION.toLong()) {
            return PxeSafeDecodeResult(
                document = null,
                errorMessage = "Unsupported .pxe schema version $rawSchemaVersion."
            )
        }
        val schemaVersion = rawSchemaVersion?.toInt()?.coerceIn(1, EditGraph.CURRENT_SCHEMA_VERSION)
            ?: EditGraph.CURRENT_SCHEMA_VERSION
        val sourceUri = (parsedRoot["sourceUri"] as? String)?.takeIf { it.isNotBlank() }
            ?: fallbackSourceUri
        val graphId = (parsedRoot["graphId"] as? String)?.takeIf { it.isNotBlank() }
            ?: "recovered_graph"
        val updatedAt = (parsedRoot["updatedAtMillis"] as? Number)?.toLong()
            ?: System.currentTimeMillis()

        val rawNodes = parsedRoot["nodes"] as? List<*>
        val recoveredNodes = mutableListOf<EditNode>()
        var hadCorruptNode = false
        var skippedCorruptElements = 0
        if (rawNodes != null) {
            for (item in rawNodes) {
                val map = item as? Map<*, *>
                val decoded = map?.let { PxeRecipeCodec.decodeSingleNodeMap(it) }
                if (decoded != null) {
                    recoveredNodes.add(decoded)
                } else {
                    hadCorruptNode = true
                    skippedCorruptElements++
                }
            }
        }

        val rawLayers = parsedRoot["layers"] as? List<*>
        val recoveredLayers = if (rawLayers != null) {
            val list = mutableListOf<EditLayer>()
            for (item in rawLayers) {
                val map = item as? Map<*, *>
                val decoded = map?.let { PxeRecipeCodec.decodeSingleLayerMap(it) }
                if (decoded != null) {
                    list.add(decoded)
                } else {
                    hadCorruptNode = true
                    skippedCorruptElements++
                }
            }
            if (list.size > EditLayer.MAX_LAYERS) {
                hadCorruptNode = true
                skippedCorruptElements += list.size - EditLayer.MAX_LAYERS
            }
            EditLayer.normalizeOrder(list.take(EditLayer.MAX_LAYERS))
        } else {
            emptyList()
        }

        val rawSnapshots = parsedRoot["snapshots"] as? List<*>
        val recoveredSnapshots = mutableListOf<EditSnapshot>()
        var skippedCorruptSnapshots = 0
        if (rawSnapshots != null) {
            for ((idx, item) in rawSnapshots.withIndex()) {
                val map = item as? Map<*, *>
                val snapNodesRaw = map?.get("nodes") as? List<*>
                if (map == null || snapNodesRaw == null) {
                    skippedCorruptSnapshots++
                    skippedCorruptElements++
                    continue
                }
                val snapNodes = mutableListOf<EditNode>()
                for (entry in snapNodesRaw) {
                    val decodedNode = (entry as? Map<*, *>)?.let { PxeRecipeCodec.decodeSingleNodeMap(it) }
                    if (decodedNode != null) {
                        snapNodes.add(decodedNode)
                    } else {
                        hadCorruptNode = true
                        skippedCorruptElements++
                    }
                }
                if (snapNodes.isEmpty() && snapNodesRaw.isNotEmpty()) {
                    skippedCorruptSnapshots++
                    continue
                }
                val snapId = (map["id"] as? String)?.takeIf { it.isNotBlank() }
                    ?: "snap_rec_${idx + 1}"
                val snapName = (map["name"] as? String)?.takeIf { it.isNotBlank() }
                    ?: "Recovered Snapshot ${idx + 1}"
                val snapTime = (map["createdAtMillis"] as? Number)?.toLong() ?: 0L
                val snapGraphId = (map["graphId"] as? String)?.takeIf { it.isNotBlank() } ?: snapId
                val rawSnapLook = map["activeLook"]
                val snapLook = PxeRecipeCodec.decodeActiveLook(rawSnapLook)
                if (rawSnapLook != null && snapLook == null) {
                    hadCorruptNode = true
                    skippedCorruptElements++
                }
                val snapLayersRaw = map["layers"] as? List<*>
                val snapLayers = if (snapLayersRaw != null) {
                    val decodedSnapLayers = mutableListOf<EditLayer>()
                    for (entry in snapLayersRaw) {
                        val decodedLayer = (entry as? Map<*, *>)?.let { PxeRecipeCodec.decodeSingleLayerMap(it) }
                        if (decodedLayer != null) {
                            decodedSnapLayers.add(decodedLayer)
                        } else {
                            hadCorruptNode = true
                            skippedCorruptElements++
                        }
                    }
                    if (decodedSnapLayers.size > EditLayer.MAX_LAYERS) {
                        hadCorruptNode = true
                        skippedCorruptElements += decodedSnapLayers.size - EditLayer.MAX_LAYERS
                    }
                    EditLayer.normalizeOrder(decodedSnapLayers.take(EditLayer.MAX_LAYERS))
                } else {
                    emptyList()
                }
                recoveredSnapshots.add(
                    EditSnapshot(
                        id = snapId,
                        name = snapName,
                        createdAtMillis = snapTime,
                        graph = EditGraph(
                            schemaVersion = schemaVersion,
                            graphId = snapGraphId,
                            sourceUri = sourceUri,
                            nodes = if (snapNodes.isEmpty()) {
                                EditGraph.defaultStudioGraph(sourceUri).nodes
                            } else {
                                snapNodes
                            },
                            updatedAtMillis = snapTime,
                            activeLook = snapLook,
                            layers = snapLayers
                        )
                    )
                )
            }
        }

        if (recoveredNodes.isEmpty() && recoveredSnapshots.isEmpty()) {
            return PxeSafeDecodeResult(
                document = null,
                skippedCorruptSnapshots = skippedCorruptSnapshots,
                skippedCorruptElements = skippedCorruptElements,
                errorMessage = (strict as? AppResult.Error)?.message ?: "No recoverable nodes in .pxe recipe."
            )
        }

        val finalNodes = if (recoveredNodes.isNotEmpty()) {
            recoveredNodes
        } else {
            recoveredSnapshots.maxByOrNull { it.createdAtMillis }?.graph?.nodes
                ?: EditGraph.defaultStudioGraph(sourceUri).nodes
        }
        val finalLayers = if (recoveredLayers.isNotEmpty()) {
            recoveredLayers
        } else if (recoveredNodes.isEmpty()) {
            recoveredSnapshots.maxByOrNull { it.createdAtMillis }?.graph?.layers.orEmpty()
        } else {
            emptyList()
        }
        val rawActiveLook = parsedRoot["activeLook"]
        val activeLook = PxeRecipeCodec.decodeActiveLook(rawActiveLook)
        if (rawActiveLook != null && activeLook == null) {
            hadCorruptNode = true
            skippedCorruptElements++
        }
        val (dedupedSnapshots, dupFixed) = deduplicateSnapshotIds(recoveredSnapshots)

        val graph = EditGraph(
            schemaVersion = schemaVersion,
            graphId = graphId,
            sourceUri = sourceUri,
            nodes = finalNodes,
            updatedAtMillis = updatedAt,
            activeLook = activeLook,
            layers = finalLayers
        )
        return PxeSafeDecodeResult(
            document = PxeRecipeDocument(schemaVersion, graph, dedupedSnapshots),
            duplicateSnapshotIdsFixed = dupFixed,
            skippedCorruptSnapshots = skippedCorruptSnapshots,
            skippedCorruptElements = skippedCorruptElements,
            recoveredPartialDraft = hadCorruptNode || skippedCorruptSnapshots > 0 || rawNodes == null
        )
    }

    /**
     * Reconstructs a valid parent [ProjectDraft] when saved snapshots exist for a URI whose parent
     * draft row is missing or was removed unexpectedly.
     */
    fun synthesizeDraftFromOrphanSnapshots(
        photoUri: String,
        snapshots: List<EditSnapshot>,
        displayNameHint: String? = null
    ): ProjectDraft? {
        val newest = snapshots.maxByOrNull { it.createdAtMillis } ?: return null
        val fallbackLeaf = photoUri.substringAfterLast('/').substringBefore('?').ifBlank { "Recovered_Project" }
        val resolvedName = displayNameHint?.takeIf { it.isNotBlank() } ?: fallbackLeaf
        val detectedFormat = ImageFormat.detect(mimeType = null, fileName = resolvedName)
        val recoveredGraph = newest.graph.copy(
            sourceUri = photoUri,
            updatedAtMillis = maxOf(newest.createdAtMillis, newest.graph.updatedAtMillis)
        )
        return ProjectDraft(
            photoUri = photoUri,
            displayName = resolvedName,
            formatName = if (detectedFormat == ImageFormat.UNKNOWN) ImageFormat.JPEG.name else detectedFormat.name,
            width = 0,
            height = 0,
            graphJson = recoveredGraph.toCompactJson(),
            updatedAtMillis = recoveredGraph.updatedAtMillis
        )
    }

    /**
     * Updates the `sourceUri` stored inside a `.pxe` draft JSON payload during orphan photo
     * relinking, preserving every node, parameter, curve, mask stack, heal stroke, and active look.
     */
    fun rewriteGraphSourceUri(graphJson: String, newSourceUri: String): String? {
        val safe = decodeWithIntegrityRecovery(graphJson, fallbackSourceUri = newSourceUri)
        val doc = safe.document ?: return null
        return doc.graph.copy(sourceUri = newSourceUri).toCompactJson()
    }

    /**
     * Deterministically suggests a moved/renamed photo candidate from the device gallery when
     * a `.pxe` project's original URI is no longer accessible.
     */
    fun detectMovedPhotoCandidate(
        missingDraft: ProjectDraft,
        libraryPhotos: List<PhotoAsset>
    ): PhotoAsset? {
        val targetName = missingDraft.displayName.trim()
        if (targetName.isEmpty() || libraryPhotos.isEmpty()) return null

        val nameMatches = libraryPhotos.filter {
            it.displayName.equals(targetName, ignoreCase = true)
        }
        if (nameMatches.isEmpty()) return null

        if (missingDraft.width > 0 && missingDraft.height > 0) {
            val dimMatches = nameMatches.filter {
                it.width == missingDraft.width && it.height == missingDraft.height
            }
            if (dimMatches.size == 1) return dimMatches.first()
            if (dimMatches.isNotEmpty()) {
                return dimMatches.maxByOrNull { it.dateModifiedSeconds }
            }
        }

        val formatMatches = nameMatches.filter {
            it.format.name.equals(missingDraft.formatName, ignoreCase = true)
        }
        return when {
            formatMatches.size == 1 -> formatMatches.first()
            nameMatches.size == 1 -> nameMatches.first()
            else -> null
        }
    }
}
