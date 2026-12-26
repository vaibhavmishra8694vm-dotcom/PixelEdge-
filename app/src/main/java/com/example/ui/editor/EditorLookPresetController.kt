package com.example.ui.editor

import android.net.Uri
import com.example.core.common.AppResult
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.core.storage.PresetDocumentStorage
import com.example.data.repository.CustomPresetRepository
import com.example.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates studio film simulations, look packs, custom user presets,
 * and SAF preset pack backup/restore flows.
 */
internal class EditorLookPresetController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val customPresetRepository: CustomPresetRepository,
    private val presetDocumentStorage: PresetDocumentStorage,
    private val settingsRepository: SettingsRepository,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit
) {
    private var lastAppliedLookPreset: StudioLookPreset? = null

    fun startObserving() {
        scope.launch {
            customPresetRepository.observeCustomPresets().collectLatest { presets ->
                val pendingManageId = stateStore.restoreManagingCustomPresetId()
                val restoredManaged = pendingManageId?.let { targetId ->
                    presets.firstOrNull { it.id == targetId }
                }
                if (pendingManageId != null && restoredManaged == null) {
                    stateStore.saveManagingCustomPresetId(null)
                }
                uiState.update { state ->
                    state.copy(
                        customPresets = presets,
                        managingCustomPreset = state.managingCustomPreset
                            ?.let { current -> presets.firstOrNull { it.id == current.id } }
                            ?: restoredManaged
                    )
                }
            }
        }
        scope.launch {
            settingsRepository.favoriteLookIds.collectLatest { favs ->
                uiState.update { it.copy(favoriteLookIds = favs) }
            }
        }
        scope.launch {
            settingsRepository.recentLookIds.collectLatest { recents ->
                uiState.update { it.copy(recentLookIds = recents) }
            }
        }
        val pendingJson = stateStore.restorePendingPresetImportJson() ?: return
        scope.launch {
            when (val preview = customPresetRepository.previewIncomingJson(pendingJson)) {
                is AppResult.Success -> uiState.update { it.copy(pendingPresetImportPreview = preview.data) }
                is AppResult.Error, AppResult.Loading -> stateStore.savePendingPresetImportJson(null)
            }
        }
    }

    fun toggleLooksMode() {
        if (uiState.value.isLooksMode) exitLooksMode() else enterLooksMode()
    }

    fun enterLooksMode() {
        stateStore.saveIsMaskEditingMode(false)
        stateStore.saveIsLooksMode(true)
        stateStore.saveActiveSheet(EditorActiveSheet.NONE)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        uiState.update { state ->
            state.copy(
                isMaskEditingMode = false,
                isLooksMode = true,
                activeSheet = EditorActiveSheet.NONE,
                interactionMode = EditorInteractionMode.TUNE,
                gestureOverlay = state.gestureOverlay.copy(
                    isDragging = false,
                    axisLock = GestureAxisLock.NONE,
                    showParamHud = state.historyState.currentGraph.activeLook != null
                )
            )
        }
    }

    fun exitLooksMode() {
        if (!uiState.value.isLooksMode) return
        stateStore.saveIsLooksMode(false)
        uiState.update { state ->
            state.copy(
                isLooksMode = false,
                gestureOverlay = state.gestureOverlay.copy(
                    isDragging = false,
                    axisLock = GestureAxisLock.NONE
                )
            )
        }
    }

    fun selectLookPackCategory(category: LookPackCategory) {
        stateStore.saveSelectedLookCategory(category)
        uiState.update { it.copy(selectedLookCategory = category) }
    }

    private fun resolveLookPreset(lookId: String): StudioLookPreset? =
        StudioLookCatalog.findBuiltIn(lookId)
            ?: uiState.value.customPresets.firstOrNull { it.id == lookId }
            ?: lastAppliedLookPreset?.takeIf { it.id == lookId }

    fun applyStudioLook(look: StudioLookPreset, strength: Float) {
        lastAppliedLookPreset = look
        val current = historyManager.state().currentGraph
        val next = StudioLookEngine.applyLook(
            graph = current,
            look = look,
            strength = strength,
            targetLayerId = uiState.value.activeLayerId
        )
        historyManager.commit(next, actionLabel = "Look: ${look.name}")
        syncHistoryToUiState(true)
        scope.launch { settingsRepository.recordRecentLookId(look.id) }
        uiState.update {
            it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true))
        }
    }

    fun toggleFavoriteLook(lookId: String) {
        scope.launch {
            settingsRepository.toggleFavoriteLookId(lookId)
        }
    }

    fun adjustActiveLookStrength(strength: Float) {
        val current = historyManager.state().currentGraph
        val activeMeta = current.activeLook
        val resolvedLook = activeMeta?.let { resolveLookPreset(it.lookId) }
            ?: StudioLookCatalog.filterLooks(
                category = uiState.value.selectedLookCategory,
                customPresets = uiState.value.customPresets,
                favoriteIds = uiState.value.favoriteLookIds,
                recentIds = uiState.value.recentLookIds
            ).firstOrNull()
            ?: StudioLookCatalog.builtInLooks.firstOrNull()
            ?: return

        lastAppliedLookPreset = resolvedLook
        val cleanStrength = StudioLookEngine.clampLookStrength(strength)
        val next = StudioLookEngine.applyLook(
            graph = current,
            look = resolvedLook,
            strength = cleanStrength,
            targetLayerId = uiState.value.activeLayerId
        )
        historyManager.commit(
            next,
            actionLabel = "Look Strength: ${resolvedLook.name}",
            coalesceSameAction = true
        )
        syncHistoryToUiState(true)
        uiState.update {
            it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true))
        }
    }

    fun stepLookFromCanvasGesture(menuIndex: Int) {
        if (menuIndex <= 0) {
            clearActiveLook(emitMessage = false)
            return
        }
        val visibleLooks = StudioLookCatalog.filterLooks(
            category = uiState.value.selectedLookCategory,
            customPresets = uiState.value.customPresets,
            favoriteIds = uiState.value.favoriteLookIds,
            recentIds = uiState.value.recentLookIds
        )
        val target = visibleLooks.getOrNull(menuIndex - 1) ?: return
        applyStudioLook(target, StudioLookEngine.DEFAULT_LOOK_STRENGTH)
    }

    fun clearActiveLook(emitMessage: Boolean) {
        lastAppliedLookPreset = null
        val current = historyManager.state().currentGraph
        val next = StudioLookEngine.clearLook(current, targetLayerId = uiState.value.activeLayerId)
        if (next != current) {
            historyManager.commit(next, actionLabel = "Clear Look")
            syncHistoryToUiState(true)
            if (emitMessage) {
                scope.launch { effects.emit(EditorEffect.ShowMessage("Look reset to neutral")) }
            }
        }
    }

    fun openSavePresetDialog() {
        stateStore.saveIsSavePresetDialogVisible(true)
        uiState.update { it.copy(isSavePresetDialogVisible = true) }
    }

    fun dismissSavePresetDialog() {
        stateStore.saveIsSavePresetDialogVisible(false)
        uiState.update { it.copy(isSavePresetDialogVisible = false) }
    }

    fun saveCurrentAsCustomPreset(name: String, subtitle: String) {
        val current = historyManager.state().currentGraph
        scope.launch {
            when (val res = customPresetRepository.createFromGraph(current, name, subtitle)) {
                is AppResult.Success -> {
                    val created = res.data
                    lastAppliedLookPreset = created
                    val latest = historyManager.state().currentGraph
                    val attributed = latest.withActiveLook(
                        ActiveLookMetadata(
                            lookId = created.id,
                            lookName = created.name,
                            strength = 1.0f
                        )
                    )
                    historyManager.commit(attributed, actionLabel = "Save Preset: ${created.name}")
                    syncHistoryToUiState(true)
                    stateStore.saveIsSavePresetDialogVisible(false)
                    stateStore.saveSelectedLookCategory(LookPackCategory.CUSTOM)
                    uiState.update {
                        it.copy(
                            isSavePresetDialogVisible = false,
                            selectedLookCategory = LookPackCategory.CUSTOM
                        )
                    }
                    effects.emit(EditorEffect.ShowMessage("Saved custom preset \"${created.name}\""))
                }
                is AppResult.Error -> effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun openManageCustomPreset(preset: StudioLookPreset) {
        if (preset.isBuiltIn) return
        stateStore.saveManagingCustomPresetId(preset.id)
        uiState.update { it.copy(managingCustomPreset = preset) }
    }

    fun dismissManageCustomPreset() {
        stateStore.saveManagingCustomPresetId(null)
        uiState.update { it.copy(managingCustomPreset = null) }
    }

    fun renameCustomPreset(presetId: String, newName: String) {
        scope.launch {
            when (val res = customPresetRepository.renamePreset(presetId, newName)) {
                is AppResult.Success -> {
                    val renamed = res.data
                    if (lastAppliedLookPreset?.id == presetId) {
                        lastAppliedLookPreset = renamed
                    }
                    val current = historyManager.state().currentGraph
                    if (current.activeLook?.lookId == presetId) {
                        historyManager.commit(
                            current.withActiveLook(
                                current.activeLook.copy(lookName = renamed.name)
                            ),
                            actionLabel = "Rename Preset"
                        )
                        syncHistoryToUiState(true)
                    }
                    stateStore.saveManagingCustomPresetId(null)
                    uiState.update { it.copy(managingCustomPreset = null) }
                    effects.emit(EditorEffect.ShowMessage("Renamed preset to \"${renamed.name}\""))
                }
                is AppResult.Error -> effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun updateCustomPresetFromCurrent(presetId: String) {
        val current = historyManager.state().currentGraph
        scope.launch {
            when (val res = customPresetRepository.updateFromGraph(presetId, current)) {
                is AppResult.Success -> {
                    val updated = res.data
                    lastAppliedLookPreset = updated
                    val latest = historyManager.state().currentGraph
                    historyManager.commit(
                        latest.withActiveLook(
                            ActiveLookMetadata(
                                lookId = updated.id,
                                lookName = updated.name,
                                strength = 1.0f
                            )
                        ),
                        actionLabel = "Update Preset: ${updated.name}"
                    )
                    syncHistoryToUiState(true)
                    stateStore.saveManagingCustomPresetId(null)
                    uiState.update { it.copy(managingCustomPreset = null) }
                    effects.emit(EditorEffect.ShowMessage("Updated custom preset \"${updated.name}\""))
                }
                is AppResult.Error -> effects.emit(EditorEffect.ShowMessage(res.message))
                AppResult.Loading -> Unit
            }
        }
    }

    fun deleteCustomPreset(presetId: String) {
        val targetName = uiState.value.customPresets.firstOrNull { it.id == presetId }?.name ?: "Preset"
        scope.launch {
            customPresetRepository.deletePreset(presetId)
            if (lastAppliedLookPreset?.id == presetId) {
                lastAppliedLookPreset = null
            }
            if (stateStore.restorePendingExportPresetId() == presetId) {
                stateStore.savePendingExportPresetId(null)
            }
            if (stateStore.restoreManagingCustomPresetId() == presetId) {
                stateStore.saveManagingCustomPresetId(null)
            }
            val current = historyManager.state().currentGraph
            if (current.activeLook?.lookId == presetId) {
                historyManager.commit(current.withActiveLook(null), actionLabel = "Unlink Deleted Preset")
                syncHistoryToUiState(true)
            }
            uiState.update { it.copy(managingCustomPreset = null) }
            effects.emit(EditorEffect.ShowMessage("Deleted custom preset \"$targetName\""))
        }
    }

    fun openPresetPackDialog() {
        stateStore.saveIsPresetPackDialogVisible(true)
        uiState.update { it.copy(isPresetPackDialogVisible = true) }
    }

    fun dismissPresetPackDialog() {
        stateStore.saveIsPresetPackDialogVisible(false)
        uiState.update { it.copy(isPresetPackDialogVisible = false) }
    }

    fun prepareSinglePresetExport(preset: StudioLookPreset) {
        stateStore.savePendingExportPresetId(preset.id)
    }

    fun completeSinglePresetExport(destinationUri: Uri) {
        val presetId = stateStore.restorePendingExportPresetId() ?: return
        stateStore.savePendingExportPresetId(null)
        scope.launch {
            uiState.update { it.copy(isTransferringPresets = true) }
            when (val res = customPresetRepository.exportSinglePresetJson(presetId)) {
                is AppResult.Error -> {
                    uiState.update { it.copy(isTransferringPresets = false) }
                    effects.emit(EditorEffect.ShowMessage(res.message))
                }
                is AppResult.Success -> {
                    val (fileName, json) = res.data
                    when (val write = presetDocumentStorage.writeUtf8Text(destinationUri, json)) {
                        is AppResult.Success -> {
                            uiState.update { it.copy(isTransferringPresets = false, managingCustomPreset = null) }
                            effects.emit(EditorEffect.ShowMessage("Exported $fileName (${write.data} bytes)"))
                        }
                        is AppResult.Error -> {
                            uiState.update { it.copy(isTransferringPresets = false) }
                            effects.emit(EditorEffect.ShowMessage(write.message))
                        }
                        AppResult.Loading -> Unit
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun exportPresetBackupPack(destinationUri: Uri) {
        if (uiState.value.isTransferringPresets) return
        scope.launch {
            uiState.update { it.copy(isTransferringPresets = true) }
            when (val packRes = customPresetRepository.exportBackupPackJson()) {
                is AppResult.Error -> {
                    uiState.update { it.copy(isTransferringPresets = false) }
                    effects.emit(EditorEffect.ShowMessage(packRes.message))
                }
                is AppResult.Success -> {
                    val (fileName, json) = packRes.data
                    when (val write = presetDocumentStorage.writeUtf8Text(destinationUri, json)) {
                        is AppResult.Success -> {
                            stateStore.saveIsPresetPackDialogVisible(false)
                            uiState.update {
                                it.copy(
                                    isTransferringPresets = false,
                                    isPresetPackDialogVisible = false
                                )
                            }
                            effects.emit(
                                EditorEffect.ShowMessage(
                                    "Backed up ${uiState.value.customPresets.size} preset(s) to $fileName"
                                )
                            )
                        }
                        is AppResult.Error -> {
                            uiState.update { it.copy(isTransferringPresets = false) }
                            effects.emit(EditorEffect.ShowMessage(write.message))
                        }
                        AppResult.Loading -> Unit
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun inspectPresetPackUri(sourceUri: Uri) {
        if (uiState.value.isTransferringPresets) return
        scope.launch {
            uiState.update { it.copy(isTransferringPresets = true) }
            when (val readRes = presetDocumentStorage.readUtf8Text(sourceUri)) {
                is AppResult.Error -> {
                    uiState.update { it.copy(isTransferringPresets = false) }
                    effects.emit(EditorEffect.ShowMessage(readRes.message))
                }
                is AppResult.Success -> {
                    val json = readRes.data
                    when (val previewRes = customPresetRepository.previewIncomingJson(json)) {
                        is AppResult.Success -> {
                            stateStore.savePendingPresetImportJson(json)
                            stateStore.saveIsPresetPackDialogVisible(false)
                            uiState.update {
                                it.copy(
                                    isTransferringPresets = false,
                                    isPresetPackDialogVisible = false,
                                    pendingPresetImportPreview = previewRes.data
                                )
                            }
                        }
                        is AppResult.Error -> {
                            uiState.update { it.copy(isTransferringPresets = false) }
                            effects.emit(EditorEffect.ShowMessage(previewRes.message))
                        }
                        AppResult.Loading -> Unit
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun selectPresetImportStrategy(strategy: PresetImportConflictStrategy) {
        stateStore.savePresetImportStrategy(strategy)
        uiState.update { it.copy(selectedPresetImportStrategy = strategy) }
    }

    fun confirmPresetImport() {
        val json = stateStore.restorePendingPresetImportJson() ?: return
        val strategy = uiState.value.selectedPresetImportStrategy
        scope.launch {
            uiState.update { it.copy(isTransferringPresets = true) }
            when (val res = customPresetRepository.importFromJson(json, strategy)) {
                is AppResult.Success -> {
                    val plan = res.data
                    stateStore.savePendingPresetImportJson(null)
                    stateStore.saveSelectedLookCategory(LookPackCategory.CUSTOM)
                    val current = historyManager.state().currentGraph
                    val updatedMatch = current.activeLook?.let { active ->
                        plan.toUpsert.firstOrNull { it.id == active.lookId }
                    }
                    if (updatedMatch != null) {
                        lastAppliedLookPreset = updatedMatch
                        historyManager.commit(
                            StudioLookEngine.applyLook(current, updatedMatch, current.activeLook?.strength ?: 1f),
                            actionLabel = "Refresh Updated Preset: ${updatedMatch.name}"
                        )
                        syncHistoryToUiState(true)
                    }
                    uiState.update {
                        it.copy(
                            isTransferringPresets = false,
                            pendingPresetImportPreview = null,
                            selectedLookCategory = LookPackCategory.CUSTOM
                        )
                    }
                    effects.emit(
                        EditorEffect.ShowMessage(
                            buildString {
                                append("Imported ${plan.importedCount} preset(s)")
                                if (plan.updatedCount > 0) append(", updated ${plan.updatedCount}")
                                if (plan.renamedCount > 0) append(", renamed ${plan.renamedCount}")
                                if (plan.skippedCount > 0) append(", skipped ${plan.skippedCount} duplicate(s)")
                            }
                        )
                    )
                }
                is AppResult.Error -> {
                    uiState.update { it.copy(isTransferringPresets = false) }
                    effects.emit(EditorEffect.ShowMessage(res.message))
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun dismissPresetImportPreview() {
        stateStore.savePendingPresetImportJson(null)
        uiState.update { it.copy(pendingPresetImportPreview = null) }
    }

    /**
     * Persists a single decoded look share payload through the repository's existing JSON
     * validation pipeline. Duplicate names are skipped without overwriting existing looks.
     */
    fun importLookFromVerifiedJson(json: String, displayName: String) {
        if (uiState.value.isTransferringPresets) return
        scope.launch {
            uiState.update { it.copy(isTransferringPresets = true) }
            when (val res = customPresetRepository.importFromJson(json, PresetImportConflictStrategy.SKIP_DUPLICATES)) {
                is AppResult.Success -> {
                    val plan = res.data
                    uiState.update {
                        it.copy(
                            isTransferringPresets = false,
                            selectedLookCategory = if (plan.importedCount > 0) LookPackCategory.CUSTOM else it.selectedLookCategory
                        )
                    }
                    if (plan.importedCount > 0) {
                        stateStore.saveSelectedLookCategory(LookPackCategory.CUSTOM)
                        val importedName = plan.toUpsert.firstOrNull()?.name ?: displayName
                        effects.emit(EditorEffect.ShowMessage("Imported custom look \"$importedName\""))
                    } else {
                        effects.emit(EditorEffect.ShowMessage("A custom look named \"$displayName\" already exists."))
                    }
                }
                is AppResult.Error -> {
                    uiState.update { it.copy(isTransferringPresets = false) }
                    effects.emit(EditorEffect.ShowMessage(res.message))
                }
                AppResult.Loading -> Unit
            }
        }
    }
}
