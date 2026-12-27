package com.example.core.graph

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.StudioLookPreset
import java.util.Locale
import java.util.UUID

/**
 * Policy applied when importing custom presets or offline backup packs that collide with
 * existing preset IDs or case-insensitive display names.
 */
enum class PresetImportConflictStrategy {
    KEEP_BOTH_RENAME,
    OVERWRITE_EXISTING,
    SKIP_DUPLICATES;

    companion object {
        fun fromStoredName(raw: String?): PresetImportConflictStrategy =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: KEEP_BOTH_RENAME
    }
}

/**
 * Decoded style pack archive (or normalized single-preset document) with explicit schema versioning.
 */
data class StudioLookPackDocument(
    val formatTag: String = StudioLookPackCodec.FORMAT_TAG,
    val packVersion: Int = StudioLookPackCodec.CURRENT_PACK_VERSION,
    val minAppSchemaVersion: Int = EditGraph.CURRENT_SCHEMA_VERSION,
    val packName: String,
    val packDescription: String = "",
    val exportedAtMillis: Long = 0L,
    val presets: List<StudioLookPreset>
)

/**
 * Non-mutating inspection summary shown before committing an import/restore.
 */
data class PresetImportPreview(
    val document: StudioLookPackDocument,
    val isSinglePresetFile: Boolean,
    val totalInFile: Int,
    val newCount: Int,
    val exactDuplicateCount: Int,
    val conflictCount: Int
)

/**
 * Deterministic result of resolving ID/name collisions and duplicate recipes before persisting to Room.
 */
data class PresetCollisionPlan(
    val toUpsert: List<StudioLookPreset>,
    val importedCount: Int,
    val updatedCount: Int,
    val renamedCount: Int,
    val skippedCount: Int,
    val toDeleteIds: List<String> = emptyList()
) {
    val totalApplied: Int
        get() = importedCount + updatedCount
}

/**
 * Pure-Kotlin serializer, validator, and collision resolver for PixelEdge preset packs (`pixeledge.lookpack`)
 * and single-preset files (`pixeledge.look`). Supports strict schema version bounds and offline
 * library backup/restore without risking crashes or silent corruption.
 */
object StudioLookPackCodec {

    const val FORMAT_TAG = "pixeledge.lookpack"
    const val MIN_SUPPORTED_PACK_VERSION = 1
    const val CURRENT_PACK_VERSION = 1
    const val MAX_PRESETS_PER_PACK = 500

    fun encodePack(
        presets: List<StudioLookPreset>,
        packName: String = "PixelEdge Custom Presets",
        packDescription: String = "Offline PixelEdge custom preset library backup",
        exportedAtMillis: Long = System.currentTimeMillis(),
        pretty: Boolean = true
    ): String {
        val cleanName = packName.trim().take(64).ifBlank { "PixelEdge Custom Presets" }
        val cleanDesc = packDescription.trim().take(160)
        val encodedPresets = presets.map { preset ->
            StudioLookCodec.toJsonMap(preset.copy(isBuiltIn = false, category = LookPackCategory.CUSTOM))
        }
        val root = linkedMapOf<String, Any?>(
            "format" to FORMAT_TAG,
            "packVersion" to CURRENT_PACK_VERSION,
            "minAppSchemaVersion" to EditGraph.CURRENT_SCHEMA_VERSION,
            "packName" to cleanName,
            "packDescription" to cleanDesc,
            "exportedAtMillis" to exportedAtMillis,
            "presetCount" to encodedPresets.size,
            "presets" to encodedPresets
        )
        return JsonWriter.write(root, pretty = pretty)
    }

    fun decodePackOrSinglePreset(json: String): AppResult<StudioLookPackDocument> {
        if (json.isBlank()) {
            return AppResult.Error(
                message = "Selected preset file is empty.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
        val root = try {
            JsonParser(json).parseRoot() as? Map<*, *>
        } catch (t: Throwable) {
            return AppResult.Error(
                message = "Invalid JSON syntax in preset file: ${t.message ?: "parse error"}",
                cause = t,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        } ?: return AppResult.Error(
            message = "Preset file root must be a JSON object.",
            reason = ErrorReason.CORRUPTED_IMAGE
        )

        return when (val format = root["format"] as? String) {
            StudioLookCodec.FORMAT_TAG -> {
                when (val single = StudioLookCodec.decodeFromMap(root, requireFormatHeader = true)) {
                    is AppResult.Success -> {
                        val preset = single.data.copy(isBuiltIn = false, category = LookPackCategory.CUSTOM)
                        val minSchema = (root["minAppSchemaVersion"] as? Number)?.toInt()
                            ?: EditGraph.CURRENT_SCHEMA_VERSION
                        AppResult.Success(
                            StudioLookPackDocument(
                                formatTag = StudioLookCodec.FORMAT_TAG,
                                packVersion = (root["version"] as? Number)?.toInt() ?: StudioLookCodec.CURRENT_VERSION,
                                minAppSchemaVersion = minSchema,
                                packName = preset.name,
                                packDescription = preset.subtitle,
                                exportedAtMillis = preset.updatedAtMillis,
                                presets = listOf(preset)
                            )
                        )
                    }
                    is AppResult.Error -> single
                    AppResult.Loading -> AppResult.Error("Unexpected loading state.", reason = ErrorReason.UNKNOWN)
                }
            }

            FORMAT_TAG -> decodePackMap(root, preserveBuiltInCategory = false)

            else -> AppResult.Error(
                message = "Unsupported preset pack format '${format ?: "missing"}'. Expected PixelEdge .look or .lookpack JSON.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
    }

    /**
     * Decodes a bundled offline built-in look pack from `assets/looks/`, preserving
     * each preset's declared [LookPackCategory] and `isBuiltIn = true` flag.
     */
    fun decodeBuiltInPack(json: String): AppResult<StudioLookPackDocument> {
        if (json.isBlank()) {
            return AppResult.Error(
                message = "Built-in look pack JSON is empty.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
        val root = try {
            JsonParser(json).parseRoot() as? Map<*, *>
        } catch (t: Throwable) {
            return AppResult.Error(
                message = "Invalid JSON syntax in built-in look pack: ${t.message ?: "parse error"}",
                cause = t,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        } ?: return AppResult.Error(
            message = "Built-in look pack root must be a JSON object.",
            reason = ErrorReason.CORRUPTED_IMAGE
        )
        if ((root["format"] as? String) != FORMAT_TAG) {
            return AppResult.Error(
                message = "Unexpected built-in look pack format.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
        return decodePackMap(root, preserveBuiltInCategory = true)
    }

    private fun decodePackMap(
        root: Map<*, *>,
        preserveBuiltInCategory: Boolean
    ): AppResult<StudioLookPackDocument> {
        val packVersion = (root["packVersion"] as? Number)?.toInt()
            ?: return AppResult.Error("Style pack missing packVersion.", reason = ErrorReason.CORRUPTED_IMAGE)
        if (packVersion !in MIN_SUPPORTED_PACK_VERSION..CURRENT_PACK_VERSION) {
            return AppResult.Error(
                message = "Unsupported style pack version v$packVersion (app supports v$MIN_SUPPORTED_PACK_VERSION–v$CURRENT_PACK_VERSION).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val minAppSchema = (root["minAppSchemaVersion"] as? Number)?.toInt()
            ?: EditGraph.CURRENT_SCHEMA_VERSION
        if (minAppSchema > EditGraph.CURRENT_SCHEMA_VERSION) {
            return AppResult.Error(
                message = "Style pack requires newer EditGraph schema v$minAppSchema (app supports v${EditGraph.CURRENT_SCHEMA_VERSION}).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val rawPresets = root["presets"] as? List<*>
            ?: return AppResult.Error("Style pack missing presets array.", reason = ErrorReason.CORRUPTED_IMAGE)
        if (rawPresets.isEmpty()) {
            return AppResult.Error("Style pack contains 0 presets.", reason = ErrorReason.CORRUPTED_IMAGE)
        }
        if (rawPresets.size > MAX_PRESETS_PER_PACK) {
            return AppResult.Error(
                message = "Style pack exceeds maximum limit of $MAX_PRESETS_PER_PACK presets.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        val parsedPresets = ArrayList<StudioLookPreset>(rawPresets.size)
        for (idx in rawPresets.indices) {
            val itemMap = rawPresets[idx] as? Map<*, *>
                ?: return AppResult.Error(
                    message = "Corrupted preset entry at index $idx.",
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
            val decoded = when (val res = StudioLookCodec.decodeFromMap(itemMap, requireFormatHeader = false)) {
                is AppResult.Success -> if (preserveBuiltInCategory) {
                    res.data.copy(isBuiltIn = true)
                } else {
                    res.data.copy(isBuiltIn = false, category = LookPackCategory.CUSTOM)
                }
                is AppResult.Error -> return AppResult.Error(
                    message = "Preset #${idx + 1} invalid: ${res.message}",
                    cause = res.cause,
                    reason = res.reason
                )
                AppResult.Loading -> return AppResult.Error("Unexpected loading state.", reason = ErrorReason.UNKNOWN)
            }
            parsedPresets.add(decoded)
        }

        val packName = (root["packName"] as? String)?.trim()?.take(64)?.ifBlank { null }
            ?: "Imported Style Pack"
        val packDescription = (root["packDescription"] as? String)?.trim()?.take(160).orEmpty()
        val exportedAt = (root["exportedAtMillis"] as? Number)?.toLong() ?: 0L

        return AppResult.Success(
            StudioLookPackDocument(
                formatTag = FORMAT_TAG,
                packVersion = packVersion,
                minAppSchemaVersion = minAppSchema,
                packName = packName,
                packDescription = packDescription,
                exportedAtMillis = exportedAt,
                presets = parsedPresets
            )
        )
    }

    fun buildPreview(
        document: StudioLookPackDocument,
        existing: List<StudioLookPreset>
    ): PresetImportPreview {
        var newCount = 0
        var exactDuplicates = 0
        var conflicts = 0
        val existingById = existing.associateBy { it.id }
        val existingByName = existing.associateBy { normalizeNameKey(it.name) }
        val seenInFileNames = HashSet<String>()

        for (candidate in document.presets) {
            val nameKey = normalizeNameKey(candidate.name)
            val matched = existingById[candidate.id] ?: existingByName[nameKey]
            when {
                matched != null && hasEquivalentRecipe(candidate, matched) &&
                    normalizeNameKey(matched.name) == nameKey -> exactDuplicates++
                matched != null || !seenInFileNames.add(nameKey) -> conflicts++
                else -> newCount++
            }
        }

        return PresetImportPreview(
            document = document,
            isSinglePresetFile = document.formatTag == StudioLookCodec.FORMAT_TAG,
            totalInFile = document.presets.size,
            newCount = newCount,
            exactDuplicateCount = exactDuplicates,
            conflictCount = conflicts
        )
    }

    fun planImport(
        incoming: List<StudioLookPreset>,
        existing: List<StudioLookPreset>,
        strategy: PresetImportConflictStrategy,
        nowMillis: Long = System.currentTimeMillis(),
        idGenerator: () -> String = {
            "custom_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        }
    ): PresetCollisionPlan {
        val existingIds = existing.mapTo(HashSet()) { it.id }
        val workingById = existing.associateByTo(LinkedHashMap()) { it.id }
        val workingByName = LinkedHashMap<String, StudioLookPreset>()
        existing.forEach { preset ->
            workingByName[normalizeNameKey(preset.name)] = preset
        }

        val toUpsert = LinkedHashMap<String, StudioLookPreset>()
        val toDeleteIds = LinkedHashSet<String>()
        var importedCount = 0
        var updatedCount = 0
        var renamedCount = 0
        var skippedCount = 0

        for (rawCandidate in incoming) {
            val cleanBaseName = rawCandidate.name.trim().take(36).ifBlank { "Custom Preset" }
            val candidate = rawCandidate.copy(
                name = cleanBaseName,
                subtitle = rawCandidate.subtitle.trim().take(60).ifBlank { "Imported Style Preset" },
                category = LookPackCategory.CUSTOM,
                isBuiltIn = false
            )
            val nameKey = normalizeNameKey(candidate.name)
            val existingById = workingById[candidate.id]
            val existingByName = workingByName[nameKey]
            val matchedExisting = existingById ?: existingByName
            val hasSplitCollision = existingById != null && existingByName != null && existingById.id != existingByName.id

            // Exact same name + recipe already exists and user isn't explicitly forcing overwrite: skip duplicate
            if (matchedExisting != null &&
                !hasSplitCollision &&
                strategy != PresetImportConflictStrategy.OVERWRITE_EXISTING &&
                normalizeNameKey(matchedExisting.name) == nameKey &&
                hasEquivalentRecipe(candidate, matchedExisting)
            ) {
                skippedCount++
                continue
            }

            when (strategy) {
                PresetImportConflictStrategy.SKIP_DUPLICATES -> {
                    if (matchedExisting != null) {
                        skippedCount++
                    } else {
                        val finalId = allocateUniqueId(candidate.id, workingById.keys, idGenerator)
                        val finalized = candidate.copy(
                            id = finalId,
                            createdAtMillis = candidate.createdAtMillis.takeIf { it > 0L } ?: nowMillis,
                            updatedAtMillis = nowMillis
                        )
                        workingById[finalId] = finalized
                        workingByName[normalizeNameKey(finalized.name)] = finalized
                        toUpsert[finalId] = finalized
                        importedCount++
                    }
                }

                PresetImportConflictStrategy.OVERWRITE_EXISTING -> {
                    if (matchedExisting != null) {
                        val updated = candidate.copy(
                            id = matchedExisting.id,
                            createdAtMillis = matchedExisting.createdAtMillis.takeIf { it > 0L }
                                ?: candidate.createdAtMillis.takeIf { it > 0L }
                                ?: nowMillis,
                            updatedAtMillis = nowMillis
                        )
                        if (hasSplitCollision) {
                            workingById.remove(existingByName.id)
                            workingByName.remove(normalizeNameKey(existingByName.name))
                            toUpsert.remove(existingByName.id)
                            if (existingByName.id in existingIds) {
                                toDeleteIds.add(existingByName.id)
                            }
                        }
                        workingById[updated.id] = updated
                        workingByName.remove(normalizeNameKey(matchedExisting.name))
                        workingByName[normalizeNameKey(updated.name)] = updated
                        toUpsert[updated.id] = updated
                        toDeleteIds.remove(updated.id)
                        updatedCount++
                    } else {
                        val finalId = allocateUniqueId(candidate.id, workingById.keys, idGenerator)
                        val finalized = candidate.copy(
                            id = finalId,
                            createdAtMillis = candidate.createdAtMillis.takeIf { it > 0L } ?: nowMillis,
                            updatedAtMillis = nowMillis
                        )
                        workingById[finalId] = finalized
                        workingByName[normalizeNameKey(finalized.name)] = finalized
                        toUpsert[finalId] = finalized
                        importedCount++
                    }
                }

                PresetImportConflictStrategy.KEEP_BOTH_RENAME -> {
                    val hasNameCollision = workingByName.containsKey(nameKey)
                    val resolvedName = if (hasNameCollision) {
                        allocateUniqueName(candidate.name, workingByName.keys)
                    } else {
                        candidate.name
                    }
                    val finalId = if (workingById.containsKey(candidate.id) || hasNameCollision) {
                        allocateUniqueId("", workingById.keys, idGenerator)
                    } else {
                        allocateUniqueId(candidate.id, workingById.keys, idGenerator)
                    }
                    val finalized = candidate.copy(
                        id = finalId,
                        name = resolvedName,
                        createdAtMillis = candidate.createdAtMillis.takeIf { it > 0L } ?: nowMillis,
                        updatedAtMillis = nowMillis
                    )
                    workingById[finalId] = finalized
                    workingByName[normalizeNameKey(resolvedName)] = finalized
                    toUpsert[finalId] = finalized
                    importedCount++
                    if (hasNameCollision) renamedCount++
                }
            }
        }

        return PresetCollisionPlan(
            toUpsert = toUpsert.values.toList(),
            importedCount = importedCount,
            updatedCount = updatedCount,
            renamedCount = renamedCount,
            skippedCount = skippedCount,
            toDeleteIds = toDeleteIds.toList()
        )
    }

    fun hasEquivalentRecipe(a: StudioLookPreset, b: StudioLookPreset): Boolean {
        if (a.swatch != b.swatch) return false
        if (a.nodeRecipes.keys != b.nodeRecipes.keys) return false
        for ((kind, recipeA) in a.nodeRecipes) {
            val recipeB = b.nodeRecipes[kind] ?: return false
            if (recipeA.sanitized() != recipeB.sanitized()) return false
        }
        return true
    }

    private fun allocateUniqueId(
        preferredId: String,
        usedIds: Set<String>,
        idGenerator: () -> String
    ): String {
        val clean = preferredId.trim()
        if (clean.startsWith("custom_") && clean.length in 8..48 && clean !in usedIds) {
            return clean
        }
        var candidate = idGenerator()
        while (candidate in usedIds || candidate.isBlank()) {
            candidate = idGenerator()
        }
        return candidate
    }

    private fun allocateUniqueName(baseName: String, usedNameKeys: Set<String>): String {
        val stripped = baseName.trim().ifBlank { "Custom Preset" }
        var index = 2
        while (index < 10_000) {
            val suffix = " ($index)"
            val candidate = (stripped.take(36 - suffix.length).trimEnd() + suffix)
            if (normalizeNameKey(candidate) !in usedNameKeys) {
                return candidate
            }
            index++
        }
        return stripped.take(30) + " Copy"
    }

    private fun normalizeNameKey(name: String): String =
        name.trim().replace(Regex("\\s+"), " ").lowercase(Locale.US)
}
