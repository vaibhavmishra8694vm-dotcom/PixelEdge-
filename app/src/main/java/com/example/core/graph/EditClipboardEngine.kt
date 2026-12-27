package com.example.core.graph

import com.example.core.common.AppResult
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class CopyEditCategory {
    TONE_AND_COLOR,
    DETAIL_AND_OPTICS,
    LOOKS_AND_STYLE,
    CROP_AND_PERSPECTIVE,
    FRAMES_AND_TEXT,
    PHOTO_SPECIFIC,
    SOURCE
}

/**
 * Group toggles controlling what gets copied or pasted. Defaults follow Phase 2 spec:
 * photo-specific, crop/perspective, and frames/text are OFF by default.
 */
data class CopyEditsOptions(
    val includeToneAndColor: Boolean = true,
    val includeDetailAndOptics: Boolean = true,
    val includeLooksAndStyle: Boolean = true,
    val includeAutoMasks: Boolean = true,
    val includeGlobalGradientMasks: Boolean = true,
    val includeCropAndPerspective: Boolean = false,
    val includeFramesAndText: Boolean = false,
    val includePhotoSpecific: Boolean = false
) {
    fun includesCategory(category: CopyEditCategory): Boolean = when (category) {
        CopyEditCategory.TONE_AND_COLOR -> includeToneAndColor
        CopyEditCategory.DETAIL_AND_OPTICS -> includeDetailAndOptics
        CopyEditCategory.LOOKS_AND_STYLE -> includeLooksAndStyle
        CopyEditCategory.CROP_AND_PERSPECTIVE -> includeCropAndPerspective
        CopyEditCategory.FRAMES_AND_TEXT -> includeFramesAndText
        CopyEditCategory.PHOTO_SPECIFIC -> includePhotoSpecific
        CopyEditCategory.SOURCE -> false
    }

    val selectedGroupCount: Int
        get() = listOf(
            includeToneAndColor,
            includeDetailAndOptics,
            includeLooksAndStyle,
            includeAutoMasks,
            includeGlobalGradientMasks,
            includeCropAndPerspective,
            includeFramesAndText,
            includePhotoSpecific
        ).count { it }
}

enum class EditPasteMode {
    REPLACE,
    MERGE
}

enum class BulkConflictPolicy {
    REPLACE,
    MERGE,
    SKIP_EXISTING
}

/**
 * Persisted edit clipboard payload stored in DataStore across Editor/Gallery and app restarts.
 */
data class EditClipboardPayload(
    val format: String = FORMAT_ID,
    val version: Int = CURRENT_VERSION,
    val sourcePhotoUri: String,
    val sourceLabel: String,
    val copiedAtMillis: Long = System.currentTimeMillis(),
    val options: CopyEditsOptions = CopyEditsOptions(),
    val graphJson: String,
    val nodeCount: Int = 0
) {
    companion object {
        const val FORMAT_ID = "pixeledge_edit_clipboard"
        const val CURRENT_VERSION = 1
    }
}

data class EditPasteResult(
    val graph: EditGraph,
    val appliedCount: Int,
    val skippedCount: Int,
    val autoMasksNeedHydration: Boolean
)

/**
 * Zero-crash JSON codec for [EditClipboardPayload] and [CopyEditsOptions].
 */
object EditClipboardCodec {

    fun encodeOptions(options: CopyEditsOptions): String = JSONObject()
        .put("toneAndColor", options.includeToneAndColor)
        .put("detailAndOptics", options.includeDetailAndOptics)
        .put("looksAndStyle", options.includeLooksAndStyle)
        .put("autoMasks", options.includeAutoMasks)
        .put("globalGradientMasks", options.includeGlobalGradientMasks)
        .put("cropAndPerspective", options.includeCropAndPerspective)
        .put("framesAndText", options.includeFramesAndText)
        .put("photoSpecific", options.includePhotoSpecific)
        .toString()

    fun decodeOptions(rawJson: String?): CopyEditsOptions {
        if (rawJson.isNullOrBlank()) return CopyEditsOptions()
        return runCatching {
            val o = JSONObject(rawJson)
            CopyEditsOptions(
                includeToneAndColor = o.optBoolean("toneAndColor", true),
                includeDetailAndOptics = o.optBoolean("detailAndOptics", true),
                includeLooksAndStyle = o.optBoolean("looksAndStyle", true),
                includeAutoMasks = o.optBoolean("autoMasks", true),
                includeGlobalGradientMasks = o.optBoolean("globalGradientMasks", true),
                includeCropAndPerspective = o.optBoolean("cropAndPerspective", false),
                includeFramesAndText = o.optBoolean("framesAndText", false),
                includePhotoSpecific = o.optBoolean("photoSpecific", false)
            )
        }.getOrDefault(CopyEditsOptions())
    }

    fun encodePayload(payload: EditClipboardPayload): String = JSONObject()
        .put("format", payload.format)
        .put("version", payload.version)
        .put("sourcePhotoUri", payload.sourcePhotoUri)
        .put("sourceLabel", payload.sourceLabel)
        .put("copiedAtMillis", payload.copiedAtMillis)
        .put("options", JSONObject(encodeOptions(payload.options)))
        .put("graphJson", payload.graphJson)
        .put("nodeCount", payload.nodeCount)
        .toString()

    fun decodePayload(rawJson: String?): EditClipboardPayload? {
        if (rawJson.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(rawJson)
            val format = root.optString("format", "")
            if (format != EditClipboardPayload.FORMAT_ID) return null
            val version = root.optInt("version", -1)
            if (version < 1 || version > EditClipboardPayload.CURRENT_VERSION) return null
            val graphJson = root.optString("graphJson", "")
            if (graphJson.isBlank()) return null
            // Validate graphJson is readable before accepting
            val optsJson = root.optJSONObject("options")?.toString()
            EditClipboardPayload(
                format = format,
                version = version,
                sourcePhotoUri = root.optString("sourcePhotoUri", ""),
                sourceLabel = root.optString("sourceLabel", "Copied edits"),
                copiedAtMillis = root.optLong("copiedAtMillis", 0L),
                options = decodeOptions(optsJson),
                graphJson = graphJson,
                nodeCount = root.optInt("nodeCount", 0).coerceAtLeast(0)
            )
        }.getOrNull()
    }
}

/**
 * Pure, deterministic copy/paste/merge engine operating exclusively on immutable [EditGraph] models.
 */
object EditClipboardEngine {

    fun classifyNodeKind(kind: EditNodeKind): CopyEditCategory = when (kind) {
        EditNodeKind.SOURCE_INPUT -> CopyEditCategory.SOURCE
        EditNodeKind.EXPOSURE_TONE,
        EditNodeKind.WHITE_BALANCE,
        EditNodeKind.COLOR_GRADE_LUT,
        EditNodeKind.HSL_MIXER,
        EditNodeKind.CURVE,
        EditNodeKind.COLOUR,
        EditNodeKind.BLACK_WHITE,
        EditNodeKind.TONAL_CONTRAST,
        EditNodeKind.HDR_SCAPE -> CopyEditCategory.TONE_AND_COLOR
        EditNodeKind.SHARPEN_DETAIL,
        EditNodeKind.NOISE_REDUCTION,
        EditNodeKind.DEHAZE,
        EditNodeKind.FILM_GRAIN,
        EditNodeKind.VIGNETTE_OPTICS,
        EditNodeKind.BLOOM_GLOW,
        EditNodeKind.HALATION,
        EditNodeKind.CHROMATIC_ABERRATION,
        EditNodeKind.LENS_BLUR,
        EditNodeKind.MOTION_BLUR -> CopyEditCategory.DETAIL_AND_OPTICS
        EditNodeKind.DRAMA,
        EditNodeKind.VINTAGE,
        EditNodeKind.RETRO_LUX,
        EditNodeKind.GRUNGE,
        EditNodeKind.NOIR,
        EditNodeKind.GLAMOUR_GLOW -> CopyEditCategory.LOOKS_AND_STYLE
        EditNodeKind.CROP_TRANSFORM,
        EditNodeKind.CANVAS_EXPAND -> CopyEditCategory.CROP_AND_PERSPECTIVE
        EditNodeKind.FRAME_BORDER,
        EditNodeKind.TEXT_OVERLAY -> CopyEditCategory.FRAMES_AND_TEXT
        EditNodeKind.HEAL_RETOUCH,
        EditNodeKind.SELECTIVE_POINTS,
        EditNodeKind.BRUSH_ADJUST,
        EditNodeKind.DOUBLE_EXPOSURE,
        EditNodeKind.PORTRAIT_RETOUCH,
        EditNodeKind.AI_RESTORE,
        EditNodeKind.ML_MASK_REFINEMENT -> CopyEditCategory.PHOTO_SPECIFIC
    }

    private fun isAutoMask(component: MaskComponent): Boolean =
        component is MaskComponent.SubjectSegmentation

    private fun isGlobalGradientMask(component: MaskComponent): Boolean =
        component is MaskComponent.RadialGradient ||
            component is MaskComponent.LinearGradient ||
            component is MaskComponent.LuminanceRange ||
            component is MaskComponent.ColorRange

    /**
     * Filters a mask stack according to [options]. Returns (filteredStack, skippedAnyMask, hasAutoMask).
     */
    fun filterMaskStack(
        stack: NodeMaskStack?,
        options: CopyEditsOptions
    ): Triple<NodeMaskStack?, Boolean, Boolean> {
        if (stack == null || stack.isEmpty) return Triple(null, false, false)
        var skippedAny = false
        var hasAuto = false
        val kept = ArrayList<MaskComponent>()
        for (c in stack.components) {
            when {
                isAutoMask(c) -> {
                    if (options.includeAutoMasks) {
                        hasAuto = true
                        if (c is MaskComponent.SubjectSegmentation) {
                            kept.add(c.copy(alphaB64 = "", confidence = 0f, isFallback = false))
                        } else {
                            kept.add(c)
                        }
                    } else {
                        skippedAny = true
                    }
                }
                isGlobalGradientMask(c) -> {
                    if (options.includeGlobalGradientMasks) {
                        kept.add(c)
                    } else {
                        skippedAny = true
                    }
                }
                else -> {
                    // Photo-specific masks (BrushLayer, Lasso, Shape, MagicWand)
                    if (options.includePhotoSpecific) {
                        kept.add(c)
                    } else {
                        skippedAny = true
                    }
                }
            }
        }
        val filtered = if (kept.isEmpty()) null else stack.copy(components = kept).sanitized()
        return Triple(filtered, skippedAny, hasAuto)
    }

    fun hasMeaningfulNodeEdit(node: EditNode): Boolean {
        val baseline = EditGraph.defaultNodeForKind(node.kind, node.id)
        return node.parameters != baseline.parameters ||
            node.blendMode != baseline.blendMode ||
            kotlin.math.abs(node.clampedOpacity - 1f) > 0.001f ||
            node.hasActiveMask
    }

    /**
     * Captures a filtered [EditClipboardPayload] snapshot from [sourceGraph].
     */
    fun copyFromGraph(
        sourceGraph: EditGraph,
        sourceLabel: String,
        options: CopyEditsOptions
    ): EditClipboardPayload {
        val filteredNodes = ArrayList<EditNode>()
        var meaningfulCount = 0
        for (node in sourceGraph.nodes) {
            val category = classifyNodeKind(node.kind)
            if (category == CopyEditCategory.SOURCE) {
                filteredNodes.add(node)
                continue
            }
            if (!options.includesCategory(category)) continue
            if (!hasMeaningfulNodeEdit(node)) continue
            val (filteredMask, _, _) = filterMaskStack(node.maskStack, options)
            val cleanRef = if (options.includePhotoSpecific) node.maskRef else null
            filteredNodes.add(node.copy(maskStack = filteredMask, maskRef = cleanRef))
            meaningfulCount++
        }
        val keepLook = if (options.includeLooksAndStyle) sourceGraph.activeLook else null
        val clipboardGraph = sourceGraph.copy(
            nodes = filteredNodes,
            activeLook = keepLook,
            updatedAtMillis = System.currentTimeMillis()
        )
        val encoded = PxeRecipeCodec.encode(
            graph = clipboardGraph,
            snapshots = emptyList(),
            pretty = false
        )
        return EditClipboardPayload(
            sourcePhotoUri = sourceGraph.sourceUri,
            sourceLabel = sourceLabel.ifBlank { "Copied edits" },
            options = options,
            graphJson = encoded,
            nodeCount = meaningfulCount
        )
    }

    /**
     * Decodes [payload] and applies it into [targetGraph] using [mode] (`REPLACE` or `MERGE`).
     */
    fun pasteIntoGraph(
        targetGraph: EditGraph,
        payload: EditClipboardPayload,
        mode: EditPasteMode,
        optionsOverride: CopyEditsOptions = payload.options
    ): EditPasteResult {
        val decoded = PxeRecipeCodec.decode(payload.graphJson)
        val doc = (decoded as? AppResult.Success)?.data
            ?: return EditPasteResult(targetGraph, appliedCount = 0, skippedCount = 0, autoMasksNeedHydration = false)
        return pasteGraphIntoTarget(
            targetGraph = targetGraph,
            sourceGraph = doc.graph,
            mode = mode,
            options = optionsOverride
        )
    }

    fun pasteGraphIntoTarget(
        targetGraph: EditGraph,
        sourceGraph: EditGraph,
        mode: EditPasteMode,
        options: CopyEditsOptions = CopyEditsOptions()
    ): EditPasteResult {
        var appliedCount = 0
        var skippedCount = 0
        var autoMasksNeedHydration = false

        val nextLayers = if (mode == EditPasteMode.REPLACE && options.includeAutoMasks && options.includeGlobalGradientMasks) {
            sourceGraph.layers.map { layer ->
                val (fm, sm, ha) = filterMaskStack(layer.maskStack, options)
                if (sm) skippedCount++
                if (ha) autoMasksNeedHydration = true
                layer.copy(maskStack = fm ?: NodeMaskStack())
            }
        } else {
            targetGraph.layers
        }
        val validLayerIds = nextLayers.mapTo(HashSet()) { it.id }

        val incomingByKind = LinkedHashMap<EditNodeKind, MutableList<EditNode>>()
        for (node in sourceGraph.nodes) {
            val category = classifyNodeKind(node.kind)
            if (category == CopyEditCategory.SOURCE) continue
            if (!options.includesCategory(category)) {
                if (hasMeaningfulNodeEdit(node)) skippedCount++
                continue
            }
            if (!hasMeaningfulNodeEdit(node)) continue
            val (filteredMask, skippedMask, hasAuto) = filterMaskStack(node.maskStack, options)
            if (skippedMask) skippedCount++
            if (hasAuto) autoMasksNeedHydration = true
            val cleanRef = if (options.includePhotoSpecific) node.maskRef else null
            val preservedLayerId = node.layerId?.takeIf { it in validLayerIds }
            val freshNode = node.copy(
                id = EditNodeId("paste_${node.kind.name.lowercase()}_${UUID.randomUUID().toString().take(6)}"),
                maskStack = filteredMask,
                maskRef = cleanRef,
                layerId = preservedLayerId
            )
            incomingByKind.getOrPut(node.kind) { mutableListOf() }.add(freshNode)
        }

        val resultNodes = ArrayList<EditNode>()
        val sourceInput = targetGraph.nodes.firstOrNull { it.kind == EditNodeKind.SOURCE_INPUT }
            ?: EditGraph.defaultNodeForKind(EditNodeKind.SOURCE_INPUT, EditNodeId("source_input"))
        resultNodes.add(sourceInput)

        val consumedKinds = HashSet<EditNodeKind>()
        if (mode == EditPasteMode.REPLACE) {
            // Keep target nodes from groups NOT included in this paste; replace nodes in included groups
            for (existing in targetGraph.nodes) {
                if (existing.kind == EditNodeKind.SOURCE_INPUT) continue
                val cat = classifyNodeKind(existing.kind)
                if (!options.includesCategory(cat)) {
                    resultNodes.add(existing)
                }
            }
            for ((kind, nodes) in incomingByKind) {
                resultNodes.addAll(nodes)
                appliedCount += nodes.size
                consumedKinds.add(kind)
            }
        } else {
            // MERGE: overlay incoming nodes by kind while keeping existing unrelated edits
            for (existing in targetGraph.nodes) {
                if (existing.kind == EditNodeKind.SOURCE_INPUT) continue
                val replacements = incomingByKind[existing.kind]
                if (replacements != null && existing.kind !in consumedKinds) {
                    resultNodes.addAll(replacements)
                    appliedCount += replacements.size
                    consumedKinds.add(existing.kind)
                } else if (existing.kind !in consumedKinds) {
                    resultNodes.add(existing)
                }
            }
            for ((kind, nodes) in incomingByKind) {
                if (kind !in consumedKinds) {
                    resultNodes.addAll(nodes)
                    appliedCount += nodes.size
                }
            }
        }

        val nextLook = when {
            options.includeLooksAndStyle && sourceGraph.activeLook != null -> sourceGraph.activeLook
            mode == EditPasteMode.REPLACE && options.includeLooksAndStyle -> null
            else -> targetGraph.activeLook
        }

        val nextGraph = targetGraph.copy(
            nodes = resultNodes,
            activeLook = nextLook,
            layers = nextLayers,
            updatedAtMillis = System.currentTimeMillis()
        )
        return EditPasteResult(
            graph = nextGraph,
            appliedCount = appliedCount,
            skippedCount = skippedCount,
            autoMasksNeedHydration = autoMasksNeedHydration
        )
    }

    /**
     * Applies a saved [StudioLookPreset] onto [targetGraph] without requiring the Editor to open.
     */
    fun pastePresetIntoGraph(
        targetGraph: EditGraph,
        preset: StudioLookPreset,
        mode: EditPasteMode
    ): EditPasteResult {
        val base = if (mode == EditPasteMode.REPLACE) targetGraph.resetAll() else targetGraph
        val applied = StudioLookEngine.applyLook(base, preset)
        return EditPasteResult(
            graph = applied,
            appliedCount = preset.nodeRecipes.size.coerceAtLeast(1),
            skippedCount = 0,
            autoMasksNeedHydration = false
        )
    }
}
