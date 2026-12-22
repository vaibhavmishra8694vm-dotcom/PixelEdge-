package com.example.core.graph

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.imaging.LookNodeRecipe
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.LookPreviewSwatch
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset

/**
 * Pure-Kotlin JSON codec for persisting and validating [StudioLookPreset] records.
 */
object StudioLookCodec {

    const val FORMAT_TAG = "pixeledge.look"
    const val MIN_SUPPORTED_VERSION = 1
    const val CURRENT_VERSION = 1

    fun encode(preset: StudioLookPreset, pretty: Boolean = false): String =
        JsonWriter.write(toJsonMap(preset), pretty = pretty)

    fun toJsonMap(preset: StudioLookPreset): LinkedHashMap<String, Any?> {
        val recipesMap = linkedMapOf<String, Any?>()
        for (kind in StudioLookEngine.LOOK_SUPPORTED_KINDS) {
            val recipe = preset.nodeRecipes[kind]?.sanitized() ?: continue
            recipesMap[kind.name] = linkedMapOf(
                "opacity" to recipe.opacity.toDouble(),
                "blendMode" to recipe.blendMode.name,
                "parameters" to PxeRecipeCodec.encodeParameterMap(recipe.parameters)
            )
        }
        return linkedMapOf(
            "format" to FORMAT_TAG,
            "version" to CURRENT_VERSION,
            "minAppSchemaVersion" to EditGraph.CURRENT_SCHEMA_VERSION,
            "id" to preset.id,
            "name" to preset.name,
            "subtitle" to preset.subtitle,
            "category" to preset.category.name,
            "isBuiltIn" to preset.isBuiltIn,
            "createdAtMillis" to preset.createdAtMillis,
            "updatedAtMillis" to preset.updatedAtMillis,
            "swatch" to linkedMapOf(
                "shadowArgb" to preset.swatch.shadowArgb,
                "midtoneArgb" to preset.swatch.midtoneArgb,
                "highlightArgb" to preset.swatch.highlightArgb,
                "isMonochrome" to preset.swatch.isMonochrome
            ),
            "nodeRecipes" to recipesMap
        )
    }

    fun decode(json: String): AppResult<StudioLookPreset> {
        if (json.isBlank()) {
            return AppResult.Error("Preset recipe JSON is empty.", reason = ErrorReason.CORRUPTED_IMAGE)
        }
        val root = try {
            JsonParser(json).parseRoot() as? Map<*, *>
        } catch (t: Throwable) {
            return AppResult.Error(
                message = "Invalid preset JSON syntax: ${t.message ?: "parse error"}",
                cause = t,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        } ?: return AppResult.Error(
            "Preset root must be a JSON object.",
            reason = ErrorReason.CORRUPTED_IMAGE
        )
        return decodeFromMap(root, requireFormatHeader = true)
    }

    fun decodeFromMap(
        root: Map<*, *>,
        requireFormatHeader: Boolean = true
    ): AppResult<StudioLookPreset> {
        val format = root["format"] as? String
        if (requireFormatHeader) {
            if (format != FORMAT_TAG) {
                return AppResult.Error(
                    message = "Unsupported preset format '${format ?: "missing"}'.",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }
            val version = (root["version"] as? Number)?.toInt()
                ?: return AppResult.Error("Missing preset schema version.", reason = ErrorReason.CORRUPTED_IMAGE)
            if (version !in MIN_SUPPORTED_VERSION..CURRENT_VERSION) {
                return AppResult.Error(
                    message = "Unsupported preset version v$version (supported: v$MIN_SUPPORTED_VERSION–v$CURRENT_VERSION).",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }
        } else if (format != null && format != FORMAT_TAG) {
            return AppResult.Error(
                message = "Unsupported embedded preset format '$format'.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val minAppSchema = (root["minAppSchemaVersion"] as? Number)?.toInt()
        if (minAppSchema != null && minAppSchema > EditGraph.CURRENT_SCHEMA_VERSION) {
            return AppResult.Error(
                message = "Preset requires newer EditGraph schema v$minAppSchema (app supports v${EditGraph.CURRENT_SCHEMA_VERSION}).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val id = (root["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return AppResult.Error("Preset missing id.", reason = ErrorReason.CORRUPTED_IMAGE)
        val name = (root["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(36)
            ?: return AppResult.Error("Preset missing name.", reason = ErrorReason.CORRUPTED_IMAGE)
        val subtitle = (root["subtitle"] as? String)?.trim().orEmpty().take(60).ifBlank { "Custom Studio Preset" }
        val category = LookPackCategory.fromStoredName(root["category"] as? String)
        val isBuiltIn = root["isBuiltIn"] as? Boolean ?: false
        val createdAt = (root["createdAtMillis"] as? Number)?.toLong() ?: 0L
        val updatedAt = (root["updatedAtMillis"] as? Number)?.toLong() ?: createdAt

        val swatchMap = root["swatch"] as? Map<*, *>
            ?: return AppResult.Error("Preset missing swatch.", reason = ErrorReason.CORRUPTED_IMAGE)
        val shadowArgb = (swatchMap["shadowArgb"] as? Number)?.toLong()
            ?: return AppResult.Error("Preset missing shadowArgb.", reason = ErrorReason.CORRUPTED_IMAGE)
        val midtoneArgb = (swatchMap["midtoneArgb"] as? Number)?.toLong()
            ?: return AppResult.Error("Preset missing midtoneArgb.", reason = ErrorReason.CORRUPTED_IMAGE)
        val highlightArgb = (swatchMap["highlightArgb"] as? Number)?.toLong()
            ?: return AppResult.Error("Preset missing highlightArgb.", reason = ErrorReason.CORRUPTED_IMAGE)
        val isMono = swatchMap["isMonochrome"] as? Boolean ?: false

        val rawRecipes = root["nodeRecipes"] as? Map<*, *>
            ?: return AppResult.Error("Preset missing nodeRecipes.", reason = ErrorReason.CORRUPTED_IMAGE)
        val supportedSet = StudioLookEngine.LOOK_SUPPORTED_KINDS.toSet()
        val parsedRecipes = LinkedHashMap<EditNodeKind, LookNodeRecipe>()

        for ((kindAny, recipeAny) in rawRecipes) {
            val kindStr = kindAny as? String
                ?: return AppResult.Error("Invalid node kind key.", reason = ErrorReason.CORRUPTED_IMAGE)
            val kind = runCatching { EditNodeKind.valueOf(kindStr) }.getOrNull()
                ?: return AppResult.Error("Unknown node kind '$kindStr'.", reason = ErrorReason.CORRUPTED_IMAGE)
            if (kind !in supportedSet) continue

            val recipeMap = recipeAny as? Map<*, *>
                ?: return AppResult.Error("Invalid recipe object for '$kindStr'.", reason = ErrorReason.CORRUPTED_IMAGE)
            val opacity = (recipeMap["opacity"] as? Number)?.toFloat() ?: 1f
            if (!opacity.isFinite()) {
                return AppResult.Error("Invalid opacity in '$kindStr'.", reason = ErrorReason.CORRUPTED_IMAGE)
            }
            val blendStr = recipeMap["blendMode"] as? String ?: BlendMode.NORMAL.name
            val blendMode = runCatching { BlendMode.valueOf(blendStr) }.getOrNull()
                ?: return AppResult.Error("Invalid blend mode '$blendStr'.", reason = ErrorReason.CORRUPTED_IMAGE)
            val rawParams = recipeMap["parameters"] as? Map<*, *> ?: emptyMap<Any?, Any?>()
            val params = PxeRecipeCodec.decodeParameterMap(rawParams)
                ?: decodeCompactParameterMap(rawParams)
                ?: return AppResult.Error("Corrupted parameters in '$kindStr'.", reason = ErrorReason.CORRUPTED_IMAGE)

            parsedRecipes[kind] = LookNodeRecipe(
                kind = kind,
                opacity = opacity,
                blendMode = blendMode,
                parameters = params
            ).sanitized()
        }

        if (parsedRecipes.isEmpty()) {
            return AppResult.Error(
                message = "Preset '$name' contains no supported look adjustments.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        return AppResult.Success(
            StudioLookEngine.sanitizePreset(
                StudioLookPreset(
                    id = id,
                    name = name,
                    subtitle = subtitle,
                    category = category,
                    isBuiltIn = isBuiltIn,
                    swatch = LookPreviewSwatch(
                        shadowArgb = shadowArgb,
                        midtoneArgb = midtoneArgb,
                        highlightArgb = highlightArgb,
                        isMonochrome = isMono
                    ),
                    nodeRecipes = parsedRecipes,
                    createdAtMillis = createdAt,
                    updatedAtMillis = updatedAt
                )
            )
        )
    }

    private val intParamKeys = setOf(
        EditGraph.PARAM_GRAIN_SEED
    )

    private fun decodeCompactParameterMap(rawParams: Map<*, *>): Map<String, NodeParamValue>? {
        val params = LinkedHashMap<String, NodeParamValue>(rawParams.size)
        for ((kAny, vAny) in rawParams) {
            val key = kAny as? String ?: return null
            val parsedVal: NodeParamValue = when (vAny) {
                is Boolean -> NodeParamValue.BoolValue(vAny)
                is String -> NodeParamValue.StringValue(vAny)
                is Number -> {
                    if (key in intParamKeys) {
                        NodeParamValue.IntValue(vAny.toInt())
                    } else {
                        val f = vAny.toFloat()
                        if (!f.isFinite()) return null
                        NodeParamValue.FloatValue(f)
                    }
                }
                is List<*> -> {
                    val floats = vAny.map { elem ->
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
