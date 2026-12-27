package com.example.data.repository

import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.graph.EditGraph
import com.example.core.graph.PresetCollisionPlan
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.graph.PresetImportPreview
import com.example.core.graph.StudioLookCodec
import com.example.core.graph.StudioLookPackCodec
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.data.local.CustomPresetDao
import com.example.data.local.CustomPresetEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

class CustomPresetRepository(
    private val presetDao: CustomPresetDao,
    private val dispatchers: DispatcherProvider
) {
    private val writeMutex = Mutex()

    fun observeCustomPresets(): Flow<List<StudioLookPreset>> =
        presetDao.observeAll().map { entities ->
            entities.mapNotNull { it.toDomainOrNull() }
        }

    fun observePresetCount(): Flow<Int> = presetDao.observeCount()

    suspend fun getAllCustomPresets(): List<StudioLookPreset> = withContext(dispatchers.io) {
        presetDao.getAllOnce().mapNotNull { it.toDomainOrNull() }
    }

    suspend fun createFromGraph(
        graph: EditGraph,
        name: String,
        subtitle: String = ""
    ): AppResult<StudioLookPreset> = withContext(dispatchers.io) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return@withContext AppResult.Error("Preset name cannot be empty.", reason = ErrorReason.UNKNOWN)
        }
        val now = System.currentTimeMillis()
        val id = "custom_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val preset = StudioLookEngine.captureCustomPreset(
            graph = graph,
            id = id,
            name = trimmedName,
            subtitle = subtitle,
            timestampMillis = now
        )
        if (preset.nodeRecipes.isEmpty()) {
            return@withContext AppResult.Error(
                "Adjust at least one tone, color, detail, grain, or optical setting before saving a preset.",
                reason = ErrorReason.UNKNOWN
            )
        }
        val encoded = StudioLookCodec.encode(preset, pretty = false)
        writeMutex.withLock {
            presetDao.upsert(
                CustomPresetEntity(
                    presetId = preset.id,
                    name = preset.name,
                    subtitle = preset.subtitle,
                    recipeJson = encoded,
                    createdAtMillis = now,
                    updatedAtMillis = now
                )
            )
        }
        AppResult.Success(preset)
    }

    suspend fun updateFromGraph(
        presetId: String,
        graph: EditGraph
    ): AppResult<StudioLookPreset> = withContext(dispatchers.io) {
        writeMutex.withLock {
            val existing = presetDao.getById(presetId)
                ?: return@withLock AppResult.Error("Custom preset not found.", reason = ErrorReason.UNKNOWN)
            val now = System.currentTimeMillis()
            val updated = StudioLookEngine.captureCustomPreset(
                graph = graph,
                id = existing.presetId,
                name = existing.name,
                subtitle = existing.subtitle,
                timestampMillis = now
            ).copy(createdAtMillis = existing.createdAtMillis, updatedAtMillis = now)
            if (updated.nodeRecipes.isEmpty()) {
                return@withLock AppResult.Error(
                    "Adjust at least one tone, color, detail, grain, or optical setting before updating this preset.",
                    reason = ErrorReason.UNKNOWN
                )
            }
            presetDao.upsert(
                existing.copy(
                    recipeJson = StudioLookCodec.encode(updated, pretty = false),
                    updatedAtMillis = now
                )
            )
            AppResult.Success(updated)
        }
    }

    suspend fun renamePreset(presetId: String, newName: String): AppResult<StudioLookPreset> =
        withContext(dispatchers.io) {
            val trimmed = newName.trim().take(36)
            if (trimmed.isEmpty()) {
                return@withContext AppResult.Error("Preset name cannot be empty.", reason = ErrorReason.UNKNOWN)
            }
            writeMutex.withLock {
                val existing = presetDao.getById(presetId)
                    ?: return@withLock AppResult.Error("Custom preset not found.", reason = ErrorReason.UNKNOWN)
                val decoded = when (val res = StudioLookCodec.decode(existing.recipeJson)) {
                    is AppResult.Success -> res.data
                    is AppResult.Error -> return@withLock AppResult.Error(res.message, reason = res.reason)
                    AppResult.Loading -> return@withLock AppResult.Error("Unexpected loading state.", reason = ErrorReason.UNKNOWN)
                }
                val now = System.currentTimeMillis()
                val updated = decoded.copy(
                    name = trimmed,
                    updatedAtMillis = now
                )
                presetDao.upsert(
                    existing.copy(
                        name = trimmed,
                        recipeJson = StudioLookCodec.encode(updated, pretty = false),
                        updatedAtMillis = now
                    )
                )
                AppResult.Success(updated)
            }
        }

    suspend fun deletePreset(presetId: String) = withContext(dispatchers.io) {
        writeMutex.withLock {
            presetDao.deleteById(presetId)
        }
    }

    suspend fun exportSinglePresetJson(presetId: String): AppResult<Pair<String, String>> =
        withContext(dispatchers.io) {
            val entity = presetDao.getById(presetId)
                ?: return@withContext AppResult.Error("Custom preset not found.", reason = ErrorReason.FILE_NOT_FOUND)
            val preset = entity.toDomainOrNull()
                ?: return@withContext AppResult.Error("Stored preset data is corrupted.", reason = ErrorReason.CORRUPTED_IMAGE)
            val safeName = sanitizeFileStem(preset.name, fallback = "pixeledge_preset")
            val json = StudioLookCodec.encode(preset, pretty = true)
            AppResult.Success("${safeName}.pxlook.json" to json)
        }

    suspend fun exportBackupPackJson(
        packName: String = "PixelEdge Custom Presets"
    ): AppResult<Pair<String, String>> = withContext(dispatchers.io) {
        val presets = presetDao.getAllOnce().mapNotNull { it.toDomainOrNull() }
        if (presets.isEmpty()) {
            return@withContext AppResult.Error(
                message = "No custom presets saved yet to back up.",
                reason = ErrorReason.UNKNOWN
            )
        }
        val json = StudioLookPackCodec.encodePack(
            presets = presets,
            packName = packName,
            pretty = true
        )
        AppResult.Success("PixelEdge_Presets_Backup.pxpack.json" to json)
    }

    suspend fun previewIncomingJson(json: String): AppResult<PresetImportPreview> =
        withContext(dispatchers.io) {
            val docResult = StudioLookPackCodec.decodePackOrSinglePreset(json)
            val document = when (docResult) {
                is AppResult.Success -> docResult.data
                is AppResult.Error -> return@withContext AppResult.Error(docResult.message, docResult.cause, docResult.reason)
                AppResult.Loading -> return@withContext AppResult.Error("Unexpected loading state.", reason = ErrorReason.UNKNOWN)
            }
            val existing = presetDao.getAllOnce().mapNotNull { it.toDomainOrNull() }
            AppResult.Success(StudioLookPackCodec.buildPreview(document, existing))
        }

    suspend fun importFromJson(
        json: String,
        strategy: PresetImportConflictStrategy
    ): AppResult<PresetCollisionPlan> = withContext(dispatchers.io) {
        val docResult = StudioLookPackCodec.decodePackOrSinglePreset(json)
        val document = when (docResult) {
            is AppResult.Success -> docResult.data
            is AppResult.Error -> return@withContext AppResult.Error(docResult.message, docResult.cause, docResult.reason)
            AppResult.Loading -> return@withContext AppResult.Error("Unexpected loading state.", reason = ErrorReason.UNKNOWN)
        }
        writeMutex.withLock {
            val existing = presetDao.getAllOnce().mapNotNull { it.toDomainOrNull() }
            val now = System.currentTimeMillis()
            val plan = StudioLookPackCodec.planImport(
                incoming = document.presets,
                existing = existing,
                strategy = strategy,
                nowMillis = now
            )
            plan.toDeleteIds.forEach { presetDao.deleteById(it) }
            if (plan.toUpsert.isNotEmpty()) {
                val entities = plan.toUpsert.map { preset ->
                    CustomPresetEntity(
                        presetId = preset.id,
                        name = preset.name,
                        subtitle = preset.subtitle,
                        recipeJson = StudioLookCodec.encode(preset, pretty = false),
                        createdAtMillis = preset.createdAtMillis,
                        updatedAtMillis = preset.updatedAtMillis
                    )
                }
                presetDao.upsertAll(entities)
            }
            AppResult.Success(plan)
        }
    }

    private fun CustomPresetEntity.toDomainOrNull(): StudioLookPreset? =
        when (val decoded = StudioLookCodec.decode(recipeJson)) {
            is AppResult.Success -> decoded.data.copy(
                id = presetId,
                name = name,
                subtitle = subtitle,
                category = LookPackCategory.CUSTOM,
                isBuiltIn = false,
                createdAtMillis = createdAtMillis,
                updatedAtMillis = updatedAtMillis
            )
            is AppResult.Error, AppResult.Loading -> null
        }

    private fun sanitizeFileStem(raw: String, fallback: String): String =
        raw.trim()
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .take(48)
            .ifBlank { fallback }
}
