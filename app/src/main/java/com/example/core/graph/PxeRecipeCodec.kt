package com.example.core.graph

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.imaging.ActiveLookMetadata

data class PxeRecipeDocument(
    val schemaVersion: Int = EditGraph.CURRENT_SCHEMA_VERSION,
    val graph: EditGraph,
    val snapshots: List<EditSnapshot> = emptyList()
)

/**
 * Pure-Kotlin structured `.pxe` JSON recipe serializer and validating deserializer.
 * Runs identically on Android and local JVM unit tests with zero external JSON dependencies.
 */
object PxeRecipeCodec {

    const val FORMAT_TAG = "pixeledge.pxe"
    const val FILE_EXTENSION = ".pxe"
    const val MAX_SUPPORTED_SCHEMA_VERSION = EditGraph.CURRENT_SCHEMA_VERSION

    fun encode(
        graph: EditGraph,
        snapshots: List<EditSnapshot> = emptyList(),
        pretty: Boolean = true
    ): String {
        val root = linkedMapOf<String, Any?>(
            "format" to FORMAT_TAG,
            "schemaVersion" to graph.schemaVersion,
            "graphId" to graph.graphId,
            "sourceUri" to graph.sourceUri,
            "updatedAtMillis" to graph.updatedAtMillis,
            "nodes" to graph.nodes.map { encodeNode(it) },
            "snapshots" to snapshots.map { snap ->
                linkedMapOf<String, Any?>(
                    "id" to snap.id,
                    "name" to snap.name,
                    "createdAtMillis" to snap.createdAtMillis,
                    "graphId" to snap.graph.graphId,
                    "nodes" to snap.graph.nodes.map { encodeNode(it) }
                ).also { snapMap ->
                    if (snap.graph.layers.isNotEmpty()) {
                        snapMap["layers"] = snap.graph.sortedLayers().map { encodeLayer(it) }
                    }
                    snap.graph.activeLook?.let { snapMap["activeLook"] = encodeActiveLook(it) }
                }
            }
        )
        if (graph.layers.isNotEmpty()) {
            root["layers"] = graph.sortedLayers().map { encodeLayer(it) }
        }
        graph.activeLook?.let { root["activeLook"] = encodeActiveLook(it) }
        return JsonWriter.write(root, pretty = pretty)
    }

    fun decode(json: String): AppResult<PxeRecipeDocument> {
        if (json.isBlank()) {
            return AppResult.Error("Recipe file is empty.", reason = ErrorReason.CORRUPTED_IMAGE)
        }
        val parsed = try {
            JsonParser(json).parseRoot()
        } catch (t: Throwable) {
            return AppResult.Error(
                message = "Invalid .pxe JSON syntax: ${t.message ?: "parse error"}",
                cause = t,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        val root = parsed as? Map<*, *>
            ?: return AppResult.Error("Root of .pxe recipe must be a JSON object.", reason = ErrorReason.CORRUPTED_IMAGE)

        val format = root["format"] as? String
        if (format != FORMAT_TAG) {
            return AppResult.Error(
                message = "Unsupported recipe format '${format ?: "missing"}'. Expected '$FORMAT_TAG'.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val schemaVersion = (root["schemaVersion"] as? Number)?.toInt()
            ?: return AppResult.Error("Missing or invalid schemaVersion.", reason = ErrorReason.CORRUPTED_IMAGE)
        if (schemaVersion < 1 || schemaVersion > MAX_SUPPORTED_SCHEMA_VERSION) {
            return AppResult.Error(
                message = "Unsupported .pxe schema version $schemaVersion.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val sourceUri = root["sourceUri"] as? String
            ?: return AppResult.Error("Missing sourceUri in .pxe recipe.", reason = ErrorReason.CORRUPTED_IMAGE)
        val graphId = (root["graphId"] as? String)?.takeIf { it.isNotBlank() } ?: "imported_graph"
        val updatedAt = (root["updatedAtMillis"] as? Number)?.toLong() ?: System.currentTimeMillis()

        val rawNodes = root["nodes"] as? List<*>
            ?: return AppResult.Error("Missing nodes array in .pxe recipe.", reason = ErrorReason.CORRUPTED_IMAGE)
        val nodes = decodeNodeList(rawNodes)
            ?: return AppResult.Error("One or more edit nodes in .pxe recipe are corrupted.", reason = ErrorReason.CORRUPTED_IMAGE)

        val layers = if (root.containsKey("layers") && root["layers"] != null) {
            val rawLayers = root["layers"] as? List<*>
                ?: return AppResult.Error("Invalid layers array in .pxe recipe.", reason = ErrorReason.CORRUPTED_IMAGE)
            decodeLayerList(rawLayers)
                ?: return AppResult.Error("One or more layers in .pxe recipe are corrupted.", reason = ErrorReason.CORRUPTED_IMAGE)
        } else {
            emptyList()
        }

        val snapshots = mutableListOf<EditSnapshot>()
        val rawSnapshots = root["snapshots"]
        if (rawSnapshots != null) {
            val snapList = rawSnapshots as? List<*>
                ?: return AppResult.Error("Invalid snapshots array in .pxe recipe.", reason = ErrorReason.CORRUPTED_IMAGE)
            for (item in snapList) {
                val map = item as? Map<*, *> ?: return AppResult.Error(
                    "Invalid snapshot entry in .pxe recipe.",
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
                val snapId = (map["id"] as? String)?.takeIf { it.isNotBlank() } ?: return AppResult.Error(
                    "Snapshot missing id.",
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
                val snapName = (map["name"] as? String)?.takeIf { it.isNotBlank() } ?: "Snapshot"
                val snapTime = (map["createdAtMillis"] as? Number)?.toLong() ?: 0L
                val snapGraphId = (map["graphId"] as? String)?.takeIf { it.isNotBlank() } ?: snapId
                val snapNodesRaw = map["nodes"] as? List<*> ?: return AppResult.Error(
                    "Snapshot '$snapName' missing nodes array.",
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
                val snapNodes = decodeNodeList(snapNodesRaw) ?: return AppResult.Error(
                    "Snapshot '$snapName' contains invalid nodes.",
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
                val snapLayers = if (map.containsKey("layers") && map["layers"] != null) {
                    val rawSnapLayers = map["layers"] as? List<*> ?: return AppResult.Error(
                        "Snapshot '$snapName' has invalid layers array.",
                        reason = ErrorReason.CORRUPTED_IMAGE
                    )
                    decodeLayerList(rawSnapLayers) ?: return AppResult.Error(
                        "Snapshot '$snapName' contains invalid layers.",
                        reason = ErrorReason.CORRUPTED_IMAGE
                    )
                } else {
                    emptyList()
                }
                val snapActiveLook = if (map.containsKey("activeLook") && map["activeLook"] != null) {
                    decodeActiveLook(map["activeLook"]) ?: return AppResult.Error(
                        "Snapshot '$snapName' has malformed activeLook metadata.",
                        reason = ErrorReason.CORRUPTED_IMAGE
                    )
                } else {
                    null
                }
                snapshots.add(
                    EditSnapshot(
                        id = snapId,
                        name = snapName,
                        createdAtMillis = snapTime,
                        graph = EditGraph(
                            schemaVersion = schemaVersion,
                            graphId = snapGraphId,
                            sourceUri = sourceUri,
                            nodes = snapNodes,
                            updatedAtMillis = snapTime,
                            activeLook = snapActiveLook,
                            layers = snapLayers
                        )
                    )
                )
            }
        }

        val activeLook = if (root.containsKey("activeLook") && root["activeLook"] != null) {
            decodeActiveLook(root["activeLook"]) ?: return AppResult.Error(
                "Malformed activeLook metadata in .pxe recipe.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        } else {
            null
        }

        val dedupedSnapshots = PxeIntegrityEngine.deduplicateSnapshotIds(snapshots).first
        val graph = EditGraph(
            schemaVersion = schemaVersion,
            graphId = graphId,
            sourceUri = sourceUri,
            nodes = nodes,
            updatedAtMillis = updatedAt,
            activeLook = activeLook,
            layers = layers
        )
        return AppResult.Success(PxeRecipeDocument(schemaVersion, graph, dedupedSnapshots))
    }

    private fun encodeActiveLook(look: ActiveLookMetadata): Map<String, Any?> {
        val clean = look.sanitized()
        return linkedMapOf(
            "id" to clean.lookId,
            "name" to clean.lookName,
            "strength" to clean.strength.toDouble()
        )
    }

    internal fun decodeActiveLook(raw: Any?): ActiveLookMetadata? {
        val map = raw as? Map<*, *> ?: return null
        val lookId = (map["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val lookName = (map["name"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val strengthNum = (map["strength"] as? Number)?.toDouble() ?: return null
        if (!strengthNum.isFinite()) return null
        return ActiveLookMetadata(
            lookId = lookId,
            lookName = lookName,
            strength = strengthNum.toFloat()
        ).sanitized()
    }

    private fun encodeLayer(layer: EditLayer): Map<String, Any?> {
        val clean = layer.sanitized()
        val map = linkedMapOf<String, Any?>(
            "id" to clean.id,
            "name" to clean.name,
            "isVisible" to clean.isVisible,
            "opacity" to clean.clampedOpacity.toDouble(),
            "inverted" to clean.inverted,
            "order" to clean.order
        )
        if (!clean.maskStack.isEmpty) {
            map["maskStack"] = PxeMaskCodec.encodeMaskStack(clean.maskStack)
        }
        return map
    }

    private fun decodeLayerList(rawList: List<*>): List<EditLayer>? {
        val result = ArrayList<EditLayer>(rawList.size)
        for (item in rawList) {
            val map = item as? Map<*, *> ?: return null
            val layer = decodeSingleLayerMap(map) ?: return null
            result.add(layer)
        }
        return EditLayer.normalizeOrder(result.take(EditLayer.MAX_LAYERS))
    }

    internal fun decodeSingleLayerMap(map: Map<*, *>): EditLayer? {
        val id = (map["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val name = (map["name"] as? String)?.takeIf { it.isNotBlank() } ?: EditLayer.DEFAULT_LAYER_NAME
        val isVisible = map["isVisible"] as? Boolean ?: true
        val opacityNum = (map["opacity"] as? Number)?.toDouble() ?: 1.0
        if (!opacityNum.isFinite()) return null
        val inverted = map["inverted"] as? Boolean ?: false
        val order = (map["order"] as? Number)?.toInt() ?: 0
        val rawMaskStack = map["maskStack"]
        val maskStack = if (rawMaskStack != null) {
            val msMap = rawMaskStack as? Map<*, *> ?: return null
            PxeMaskCodec.decodeMaskStack(msMap) ?: return null
        } else {
            com.example.core.imaging.NodeMaskStack()
        }
        return EditLayer(
            id = id,
            name = name,
            maskStack = maskStack,
            isVisible = isVisible,
            opacity = opacityNum.toFloat().coerceIn(0f, 1f),
            inverted = inverted,
            order = order.coerceAtLeast(0)
        ).sanitized()
    }

    private fun encodeNode(node: EditNode): Map<String, Any?> {
        val map = linkedMapOf<String, Any?>(
            "id" to node.id.value,
            "kind" to node.kind.name,
            "label" to node.label,
            "isEnabled" to node.isEnabled,
            "opacity" to node.clampedOpacity.toDouble(),
            "blendMode" to node.blendMode.name
        )
        if (!EditLayer.isGlobalOnly(node.kind) && !node.layerId.isNullOrBlank()) {
            map["layerId"] = node.layerId
        }
        node.maskRef?.let { mask ->
            map["maskRef"] = linkedMapOf<String, Any?>(
                "maskId" to mask.maskId,
                "inverted" to mask.inverted,
                "featherPx" to mask.featherPx.toDouble()
            )
        }
        node.maskStack?.takeIf { !it.isEmpty }?.let { stack ->
            map["maskStack"] = PxeMaskCodec.encodeMaskStack(stack)
        }
        val paramsMap = encodeParameterMap(node.parameters)
        map["parameters"] = paramsMap
        return map
    }

    internal fun encodeParameterMap(parameters: Map<String, NodeParamValue>): Map<String, Any?> {
        val paramsMap = linkedMapOf<String, Any?>()
        for ((k, v) in parameters.entries.sortedBy { it.key }) {
            paramsMap[k] = when (v) {
                is NodeParamValue.FloatValue -> linkedMapOf("type" to "float", "v" to v.value.toDouble())
                is NodeParamValue.IntValue -> linkedMapOf("type" to "int", "v" to v.value)
                is NodeParamValue.BoolValue -> linkedMapOf("type" to "bool", "v" to v.value)
                is NodeParamValue.StringValue -> linkedMapOf("type" to "string", "v" to v.value)
                is NodeParamValue.FloatListValue -> linkedMapOf(
                    "type" to "floatList",
                    "v" to v.values.map { it.toDouble() }
                )
            }
        }
        return paramsMap
    }

    private fun decodeNodeList(rawList: List<*>): List<EditNode>? {
        val result = ArrayList<EditNode>(rawList.size)
        for (item in rawList) {
            val map = item as? Map<*, *> ?: return null
            val node = decodeSingleNodeMap(map) ?: return null
            result.add(node)
        }
        return result
    }

    internal fun decodeSingleNodeMap(map: Map<*, *>): EditNode? {
        val idStr = (map["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val kindStr = map["kind"] as? String ?: return null
        val kind = runCatching { EditNodeKind.valueOf(kindStr) }.getOrNull() ?: return null
        val label = (map["label"] as? String)?.takeIf { it.isNotBlank() } ?: kind.displayName
        val isEnabled = map["isEnabled"] as? Boolean ?: return null
        val opacityNum = (map["opacity"] as? Number)?.toDouble() ?: return null
        if (!opacityNum.isFinite()) return null
        val blendStr = map["blendMode"] as? String ?: BlendMode.NORMAL.name
        val blendMode = runCatching { BlendMode.valueOf(blendStr) }.getOrNull() ?: return null

        val maskRef = (map["maskRef"] as? Map<*, *>)?.let { m ->
            val maskId = (m["maskId"] as? String)?.takeIf { it.isNotBlank() } ?: return null
            val inverted = m["inverted"] as? Boolean ?: false
            val feather = (m["featherPx"] as? Number)?.toFloat() ?: 0f
            if (!feather.isFinite()) return null
            MaskReference(maskId = maskId, inverted = inverted, featherPx = feather)
        }

        val rawMaskStack = map["maskStack"]
        val maskStack = if (rawMaskStack != null) {
            val msMap = rawMaskStack as? Map<*, *> ?: return null
            PxeMaskCodec.decodeMaskStack(msMap) ?: return null
        } else {
            null
        }

        val rawParams = map["parameters"] as? Map<*, *> ?: emptyMap<Any?, Any?>()
        val params = decodeParameterMap(rawParams) ?: return null

        val rawLayerId = (map["layerId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val layerId = if (EditLayer.isGlobalOnly(kind)) null else rawLayerId

        return EditNode(
            id = EditNodeId(idStr),
            kind = kind,
            label = label,
            isEnabled = isEnabled,
            opacity = opacityNum.toFloat().coerceIn(0f, 1f),
            blendMode = blendMode,
            maskRef = maskRef,
            maskStack = maskStack,
            parameters = params,
            layerId = layerId
        )
    }

    internal fun decodeParameterMap(rawParams: Map<*, *>): Map<String, NodeParamValue>? {
        val params = LinkedHashMap<String, NodeParamValue>(rawParams.size)
        for ((kAny, vAny) in rawParams) {
            val key = kAny as? String ?: return null
            val pObj = vAny as? Map<*, *> ?: return null
            val type = pObj["type"] as? String ?: return null
            val rawVal = pObj["v"]
            val parsedVal: NodeParamValue = when (type) {
                "float" -> {
                    val f = (rawVal as? Number)?.toFloat() ?: return null
                    if (!f.isFinite()) return null
                    NodeParamValue.FloatValue(f)
                }
                "int" -> {
                    val i = (rawVal as? Number)?.toInt() ?: return null
                    NodeParamValue.IntValue(i)
                }
                "bool" -> {
                    val b = rawVal as? Boolean ?: return null
                    NodeParamValue.BoolValue(b)
                }
                "string" -> {
                    val s = rawVal as? String ?: return null
                    NodeParamValue.StringValue(s)
                }
                "floatList" -> {
                    val list = rawVal as? List<*> ?: return null
                    val floats = list.map { elem ->
                        val f = (elem as? Number)?.toFloat() ?: return null
                        if (!f.isFinite()) return null
                        f
                    }
                    NodeParamValue.FloatListValue(floats)
                }
                else -> return null
            }
            params[key] = parsedVal
        }
        return params
    }
}

internal object JsonWriter {
    fun write(value: Any?, pretty: Boolean): String {
        val sb = StringBuilder(512)
        appendValue(sb, value, pretty, 0)
        return sb.toString()
    }

    private fun appendValue(sb: StringBuilder, value: Any?, pretty: Boolean, depth: Int) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int, is Long -> sb.append(value.toString())
            is Number -> {
                val d = value.toDouble()
                if (!d.isFinite()) sb.append("0.0") else sb.append(d.toString())
            }
            is String -> appendString(sb, value)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    if (pretty) appendIndent(sb, depth + 1)
                    appendString(sb, k.toString())
                    sb.append(if (pretty) ": " else ":")
                    appendValue(sb, v, pretty, depth + 1)
                }
                if (pretty && value.isNotEmpty()) appendIndent(sb, depth)
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                for (i in value.indices) {
                    if (i > 0) sb.append(',')
                    if (pretty) appendIndent(sb, depth + 1)
                    appendValue(sb, value[i], pretty, depth + 1)
                }
                if (pretty && value.isNotEmpty()) appendIndent(sb, depth)
                sb.append(']')
            }
            else -> appendString(sb, value.toString())
        }
    }

    private fun appendIndent(sb: StringBuilder, depth: Int) {
        sb.append('\n')
        repeat(depth * 2) { sb.append(' ') }
    }

    private fun appendString(sb: StringBuilder, str: String) {
        sb.append('"')
        for (c in str) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) {
                    sb.append(String.format("\\u%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }
}

internal class JsonParser(
    private val src: String,
    private val maxDepth: Int = MAX_NESTING_DEPTH
) {
    private var pos = 0
    private var depth = 0

    fun parseRoot(): Any? {
        skipWs()
        val v = parseValue()
        skipWs()
        if (pos != src.length) throw IllegalArgumentException("Unexpected trailing content at $pos")
        return v
    }

    private fun parseValue(): Any? {
        skipWs()
        if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
        return when (src[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> expectLiteral("true", true)
            'f' -> expectLiteral("false", false)
            'n' -> expectLiteral("null", null)
            '-', in '0'..'9' -> parseNumber()
            else -> throw IllegalArgumentException("Unexpected char '${src[pos]}' at $pos")
        }
    }

    private fun parseObject(): Map<String, Any?> {
        enterContainer()
        try {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                if (pos >= src.length || src[pos] != '"') {
                    throw IllegalArgumentException("Expected string key at $pos")
                }
                val key = parseString()
                skipWs()
                if (pos >= src.length || src[pos] != ':') {
                    throw IllegalArgumentException("Expected ':' at $pos")
                }
                pos++
                val value = parseValue()
                map[key] = value
                skipWs()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        } finally {
            depth--
        }
    }

    private fun parseArray(): List<Any?> {
        enterContainer()
        try {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWs()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        } finally {
            depth--
        }
    }

    private fun enterContainer() {
        depth++
        if (depth > maxDepth) {
            throw IllegalArgumentException("JSON nesting depth exceeds maximum of $maxDepth")
        }
    }

    private fun parseString(): String {
        pos++ // '"'
        val sb = StringBuilder()
        while (pos < src.length) {
            val c = src[pos++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) throw IllegalArgumentException("Invalid unicode escape")
                            val hex = src.substring(pos, pos + 4)
                            sb.append(hex.toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                    }
                }
                else -> sb.append(c)
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    private fun parseNumber(): Number {
        val start = pos
        if (src[pos] == '-') pos++
        while (pos < src.length && src[pos] in '0'..'9') pos++
        var isFloat = false
        if (pos < src.length && src[pos] == '.') {
            isFloat = true
            pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
        }
        if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
            isFloat = true
            pos++
            if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
        }
        val token = src.substring(start, pos)
        return if (isFloat) {
            token.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid number '$token'")
        } else {
            token.toLongOrNull() ?: token.toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid integer '$token'")
        }
    }

    private fun <T> expectLiteral(lit: String, result: T): T {
        if (!src.startsWith(lit, pos)) throw IllegalArgumentException("Expected '$lit' at $pos")
        pos += lit.length
        return result
    }

    private fun skipWs() {
        while (pos < src.length && src[pos] in " \t\n\r") pos++
    }

    companion object {
        const val MAX_NESTING_DEPTH = 64
    }
}
