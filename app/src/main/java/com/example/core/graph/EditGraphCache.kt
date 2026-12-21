package com.example.core.graph

/**
 * Result of diffing a new [EditGraph] against the previously evaluated graph.
 * Identifies the earliest modified node index so upstream cached outputs are reused
 * and only that node and downstream dependent nodes are marked dirty.
 */
data class GraphDirtyDiff(
    val isFullCacheHit: Boolean,
    val dirtyFromIndex: Int,
    val cleanNodeIds: List<EditNodeId>,
    val dirtyNodeIds: List<EditNodeId>,
    val cumulativeFingerprints: Map<EditNodeId, Long>
) {
    val reusedUpstreamCount: Int get() = cleanNodeIds.size
    val dirtyCount: Int get() = dirtyNodeIds.size
}

/**
 * Tracks per-node and cumulative dependency fingerprints across immutable [EditGraph] revisions,
 * alongside a bounded cache of evaluated node payloads keyed by cumulative chain fingerprint.
 */
class EditGraphDirtyTracker<T>(
    private val maxCacheEntries: Int = 32
) {
    private data class EvaluatedEntry(
        val nodeId: EditNodeId,
        val nodeFingerprint: Long,
        val cumulativeFingerprint: Long
    )

    private var lastEntries: List<EvaluatedEntry> = emptyList()
    private val cache = object : LinkedHashMap<Long, T>(maxCacheEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, T>?): Boolean =
            size > maxCacheEntries
    }

    fun evaluateDiff(graph: EditGraph): GraphDirtyDiff {
        val orderedNodes = graph.orderedNodesForExecution()
        val layersById = graph.layers.associateBy { it.id }
        val layerFingerprints = graph.layers.associate { it.id to EditLayer.computeLayerFingerprint(it) }
        val nextEntries = ArrayList<EvaluatedEntry>(orderedNodes.size)
        val fingerprints = LinkedHashMap<EditNodeId, Long>(orderedNodes.size)
        var runningHash = mixLong(0x9E3779B97F4A7C15UL.toLong(), graph.sourceUri.hashCode().toLong())

        var firstDirtyIndex = orderedNodes.size
        for (index in orderedNodes.indices) {
            val node = orderedNodes[index]
            val baseNodeHash = computeNodeFingerprint(node)
            val effLayerId = if (EditLayer.isGlobalOnly(node.kind)) null else node.layerId
            val layerFp = if (effLayerId != null && effLayerId in layersById) {
                layerFingerprints[effLayerId] ?: 0L
            } else {
                0L
            }
            val nodeHash = mixLong(baseNodeHash, layerFp)
            runningHash = mixLong(runningHash, nodeHash)
            val entry = EvaluatedEntry(node.id, nodeHash, runningHash)
            nextEntries.add(entry)
            fingerprints[node.id] = runningHash

            if (firstDirtyIndex == orderedNodes.size) {
                val prev = lastEntries.getOrNull(index)
                if (prev == null || prev.nodeId != entry.nodeId || prev.cumulativeFingerprint != entry.cumulativeFingerprint) {
                    firstDirtyIndex = index
                }
            }
        }

        // If trailing nodes were removed, mark the graph changed at the truncation point
        val truncated = lastEntries.size > nextEntries.size
        val fullHit = firstDirtyIndex == orderedNodes.size && !truncated && lastEntries.isNotEmpty()

        val cleanIds = ArrayList<EditNodeId>(firstDirtyIndex)
        val dirtyIds = ArrayList<EditNodeId>((orderedNodes.size - firstDirtyIndex).coerceAtLeast(0))
        for (i in orderedNodes.indices) {
            if (i < firstDirtyIndex) {
                cleanIds.add(orderedNodes[i].id)
            } else {
                dirtyIds.add(orderedNodes[i].id)
            }
        }

        lastEntries = nextEntries
        return GraphDirtyDiff(
            isFullCacheHit = fullHit,
            dirtyFromIndex = if (fullHit) -1 else firstDirtyIndex,
            cleanNodeIds = cleanIds,
            dirtyNodeIds = dirtyIds,
            cumulativeFingerprints = fingerprints
        )
    }

    fun getCachedOutput(cumulativeFingerprint: Long): T? = synchronized(cache) {
        cache[cumulativeFingerprint]
    }

    fun putCachedOutput(cumulativeFingerprint: Long, value: T) {
        synchronized(cache) {
            cache[cumulativeFingerprint] = value
        }
    }

    fun invalidateAll() {
        lastEntries = emptyList()
        synchronized(cache) {
            cache.clear()
        }
    }

    fun cachedEntryCount(): Int = synchronized(cache) { cache.size }

    companion object {
        fun computeNodeFingerprint(node: EditNode): Long {
            var h = 17L
            h = mixLong(h, node.id.value.hashCode().toLong())
            h = mixLong(h, node.kind.ordinal.toLong())
            h = mixLong(h, if (node.isEnabled) 1L else 0L)
            h = mixLong(h, node.clampedOpacity.toBits().toLong())
            h = mixLong(h, node.blendMode.ordinal.toLong())
            h = mixLong(h, (node.layerId ?: "").hashCode().toLong())
            val mask = node.maskRef
            if (mask != null) {
                h = mixLong(h, mask.maskId.hashCode().toLong())
                h = mixLong(h, if (mask.inverted) 1L else 0L)
                h = mixLong(h, mask.featherPx.toBits().toLong())
            } else {
                h = mixLong(h, 0L)
            }
            val stack = node.maskStack
            if (stack != null && !stack.isEmpty) {
                h = mixLong(h, com.example.core.imaging.MaskEngine.computeMaskStackFingerprint(stack))
            } else {
                h = mixLong(h, 0L)
            }
            // Sort parameter keys for deterministic fingerprint regardless of insertion order
            val sortedKeys = node.parameters.keys.sorted()
            for (key in sortedKeys) {
                h = mixLong(h, key.hashCode().toLong())
                when (val v = node.parameters[key]) {
                    is NodeParamValue.FloatValue -> h = mixLong(h, v.value.toBits().toLong())
                    is NodeParamValue.IntValue -> h = mixLong(h, v.value.toLong())
                    is NodeParamValue.BoolValue -> h = mixLong(h, if (v.value) 1L else 0L)
                    is NodeParamValue.StringValue -> h = mixLong(h, v.value.hashCode().toLong())
                    is NodeParamValue.FloatListValue -> {
                        h = mixLong(h, v.values.size.toLong())
                        v.values.forEach { f -> h = mixLong(h, f.toBits().toLong()) }
                    }
                    null -> h = mixLong(h, -1L)
                }
            }
            return h
        }

        private fun mixLong(seed: Long, value: Long): Long {
            var x = seed xor (value + 0x9E3779B97F4A7C15UL.toLong() + (seed shl 6) + (seed ushr 2))
            x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
            x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
            return x xor (x ushr 31)
        }
    }
}
