package com.example.ui.settings

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.core.ai.AiRuntimeManager
import com.example.core.ai.InstalledAiModelInfo
import com.example.core.common.AppResult
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.graph.PresetImportPreview
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.HardwareProfileInspector
import com.example.core.storage.CacheCleanupScope
import com.example.core.storage.PresetDocumentStorage
import com.example.core.storage.StorageCacheReport
import com.example.data.repository.CustomPresetRepository
import com.example.data.repository.LibraryOrganizationRepository
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.domain.model.GallerySortOrder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val storageReport: StorageCacheReport = StorageCacheReport(),
    val lastCleanedMillis: Long = 0L,
    val isClearingCache: Boolean = false,
    val savedDraftCount: Int = 0,
    val customPresetCount: Int = 0,
    val isTransferringPresets: Boolean = false,
    val pendingPresetImportPreview: PresetImportPreview? = null,
    val selectedImportStrategy: PresetImportConflictStrategy = PresetImportConflictStrategy.KEEP_BOTH_RENAME,
    val hardwareProfile: DeviceHardwareProfile? = null,
    val isProbingHardware: Boolean = false,
    val isTransferringLibraryBackup: Boolean = false,
    val installedAiModels: List<InstalledAiModelInfo> = emptyList()
) {
    val cacheSizeBytes: Long
        get() = storageReport.totalReclaimableBytes
}

sealed interface SettingsEffect {
    data class ShowMessage(val message: String) : SettingsEffect
}

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val mediaRepository: MediaRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val customPresetRepository: CustomPresetRepository,
    private val presetDocumentStorage: PresetDocumentStorage,
    private val hardwareProfileInspector: HardwareProfileInspector,
    private val savedStateHandle: SavedStateHandle,
    private val libraryOrganizationRepository: LibraryOrganizationRepository? = null,
    private val aiRuntimeManager: AiRuntimeManager? = null
) : ViewModel() {

    private var pendingImportJson: String?
        get() = savedStateHandle.get<String>(KEY_PENDING_IMPORT_JSON)
        set(value) {
            savedStateHandle[KEY_PENDING_IMPORT_JSON] = value
        }

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            selectedImportStrategy = PresetImportConflictStrategy.fromStoredName(
                savedStateHandle.get<String>(KEY_IMPORT_STRATEGY)
            )
        )
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<SettingsEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<SettingsEffect> = _effects.asSharedFlow()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collectLatest { settings ->
                _uiState.update { it.copy(settings = settings) }
            }
        }
        viewModelScope.launch {
            projectDraftRepository.observeDraftCount().collectLatest { count ->
                _uiState.update { it.copy(savedDraftCount = count) }
            }
        }
        viewModelScope.launch {
            customPresetRepository.observePresetCount().collectLatest { count ->
                _uiState.update { it.copy(customPresetCount = count) }
            }
        }
        viewModelScope.launch {
            settingsRepository.lastCacheCleanedMillis.collectLatest { ts ->
                _uiState.update { state ->
                    state.copy(
                        lastCleanedMillis = ts,
                        storageReport = state.storageReport.copy(lastCleanedMillis = ts)
                    )
                }
            }
        }
        viewModelScope.launch {
            hardwareProfileInspector.profile.collectLatest { hw ->
                _uiState.update { it.copy(hardwareProfile = hw) }
            }
        }
        restorePendingImportPreviewIfAny()
        refreshCacheSize()
        ensureHardwareProfile()
        loadInstalledAiModels()
    }

    private fun restorePendingImportPreviewIfAny() {
        val raw = pendingImportJson ?: return
        viewModelScope.launch {
            when (val res = customPresetRepository.previewIncomingJson(raw)) {
                is AppResult.Success -> _uiState.update { it.copy(pendingPresetImportPreview = res.data) }
                is AppResult.Error, AppResult.Loading -> pendingImportJson = null
            }
        }
    }

    fun updateSortOrder(sortOrder: GallerySortOrder) {
        viewModelScope.launch {
            settingsRepository.updateSortOrder(sortOrder)
        }
    }

    fun updateGridColumns(columns: Int) {
        viewModelScope.launch {
            settingsRepository.updateGridColumns(columns)
        }
    }

    fun updateThemeMode(themeMode: AppThemeMode) {
        viewModelScope.launch {
            settingsRepository.updateThemeMode(themeMode)
        }
    }

    fun updateLanguageTag(tag: String) {
        viewModelScope.launch {
            settingsRepository.updateLanguageTag(tag)
        }
    }

    fun updateShowGridBadges(show: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateShowGridBadges(show)
        }
    }

    fun updateHideRejectedPhotos(hide: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateHideRejectedPhotos(hide)
        }
    }

    fun backupLibraryDataToUri(destinationUri: Uri) {
        val repo = libraryOrganizationRepository ?: return
        if (_uiState.value.isTransferringLibraryBackup) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringLibraryBackup = true) }
            val json = repo.buildBackupJson()
            when (val writeRes = presetDocumentStorage.writeUtf8Text(destinationUri, json)) {
                is AppResult.Success -> {
                    _uiState.update { it.copy(isTransferringLibraryBackup = false) }
                    _effects.emit(SettingsEffect.ShowMessage("Library data backed up (${writeRes.data} bytes)"))
                }
                is AppResult.Error -> {
                    _uiState.update { it.copy(isTransferringLibraryBackup = false) }
                    _effects.emit(SettingsEffect.ShowMessage(writeRes.message))
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun restoreLibraryDataFromUri(sourceUri: Uri) {
        val repo = libraryOrganizationRepository ?: return
        if (_uiState.value.isTransferringLibraryBackup) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringLibraryBackup = true) }
            when (val readRes = presetDocumentStorage.readUtf8Text(sourceUri)) {
                is AppResult.Error -> {
                    _uiState.update { it.copy(isTransferringLibraryBackup = false) }
                    _effects.emit(SettingsEffect.ShowMessage(readRes.message))
                }
                is AppResult.Success -> {
                    val result = repo.restoreBackupJson(readRes.data)
                    _uiState.update { it.copy(isTransferringLibraryBackup = false) }
                    result.fold(
                        onSuccess = { stats ->
                            _effects.emit(
                                SettingsEffect.ShowMessage(
                                    "Restored: ${stats.metadataRestored} ratings/flags, ${stats.favoritesRestored} favorites, ${stats.albumsRestored} albums"
                                )
                            )
                        },
                        onFailure = { err ->
                            _effects.emit(
                                SettingsEffect.ShowMessage(
                                    err.message ?: "Invalid library backup file"
                                )
                            )
                        }
                    )
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun refreshCacheSize() {
        viewModelScope.launch {
            val report = mediaRepository.getStorageCacheReport(_uiState.value.lastCleanedMillis)
            _uiState.update { it.copy(storageReport = report) }
        }
    }

    fun clearTempAndScratch() = clearCacheWithScope(CacheCleanupScope.TEMP_AND_SCRATCH_ONLY)

    fun clearCache() = clearCacheWithScope(CacheCleanupScope.ALL_RECLAIMABLE)

    private fun clearCacheWithScope(scope: CacheCleanupScope) {
        if (_uiState.value.isClearingCache) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingCache = true) }
            val now = System.currentTimeMillis()
            val result = mediaRepository.clearStorageCaches(scope = scope, cleanedAtMillis = now)
            settingsRepository.updateLastCacheCleanedMillis(now)
            _uiState.update {
                it.copy(
                    storageReport = result.reportAfterCleanup,
                    lastCleanedMillis = now,
                    isClearingCache = false
                )
            }
            val msg = if (result.removedFileCount > 0) {
                "Cleaned ${result.removedFileCount} temp/cache file(s) • ${com.example.core.common.UriFileHelper.formatFileSize(result.reclaimedBytes)} freed"
            } else {
                "Local caches already clean"
            }
            _effects.emit(SettingsEffect.ShowMessage(msg))
        }
    }

    fun backupAllPresetsToUri(destinationUri: Uri) {
        if (_uiState.value.isTransferringPresets) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringPresets = true) }
            when (val packRes = customPresetRepository.exportBackupPackJson()) {
                is AppResult.Error -> {
                    _uiState.update { it.copy(isTransferringPresets = false) }
                    _effects.emit(SettingsEffect.ShowMessage(packRes.message))
                }
                is AppResult.Success -> {
                    val (_, json) = packRes.data
                    when (val writeRes = presetDocumentStorage.writeUtf8Text(destinationUri, json)) {
                        is AppResult.Success -> {
                            _uiState.update { it.copy(isTransferringPresets = false) }
                            _effects.emit(
                                SettingsEffect.ShowMessage(
                                    "Backed up ${_uiState.value.customPresetCount} preset(s) (${writeRes.data} bytes)"
                                )
                            )
                        }
                        is AppResult.Error -> {
                            _uiState.update { it.copy(isTransferringPresets = false) }
                            _effects.emit(SettingsEffect.ShowMessage(writeRes.message))
                        }
                        AppResult.Loading -> Unit
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun inspectPresetFileUri(sourceUri: Uri) {
        if (_uiState.value.isTransferringPresets) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringPresets = true) }
            when (val readRes = presetDocumentStorage.readUtf8Text(sourceUri)) {
                is AppResult.Error -> {
                    _uiState.update { it.copy(isTransferringPresets = false) }
                    _effects.emit(SettingsEffect.ShowMessage(readRes.message))
                }
                is AppResult.Success -> {
                    val json = readRes.data
                    when (val previewRes = customPresetRepository.previewIncomingJson(json)) {
                        is AppResult.Success -> {
                            pendingImportJson = json
                            _uiState.update {
                                it.copy(
                                    isTransferringPresets = false,
                                    pendingPresetImportPreview = previewRes.data
                                )
                            }
                        }
                        is AppResult.Error -> {
                            _uiState.update { it.copy(isTransferringPresets = false) }
                            _effects.emit(SettingsEffect.ShowMessage(previewRes.message))
                        }
                        AppResult.Loading -> Unit
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun selectImportStrategy(strategy: PresetImportConflictStrategy) {
        savedStateHandle[KEY_IMPORT_STRATEGY] = strategy.name
        _uiState.update { it.copy(selectedImportStrategy = strategy) }
    }

    fun confirmPresetImport() {
        val json = pendingImportJson ?: return
        val strategy = _uiState.value.selectedImportStrategy
        viewModelScope.launch {
            _uiState.update { it.copy(isTransferringPresets = true) }
            when (val res = customPresetRepository.importFromJson(json, strategy)) {
                is AppResult.Success -> {
                    val plan = res.data
                    pendingImportJson = null
                    _uiState.update {
                        it.copy(
                            isTransferringPresets = false,
                            pendingPresetImportPreview = null
                        )
                    }
                    _effects.emit(
                        SettingsEffect.ShowMessage(
                            buildString {
                                append("Preset import: ${plan.importedCount} added")
                                if (plan.updatedCount > 0) append(", ${plan.updatedCount} updated")
                                if (plan.renamedCount > 0) append(", ${plan.renamedCount} renamed")
                                if (plan.skippedCount > 0) append(", ${plan.skippedCount} skipped")
                            }
                        )
                    )
                }
                is AppResult.Error -> {
                    _uiState.update { it.copy(isTransferringPresets = false) }
                    _effects.emit(SettingsEffect.ShowMessage(res.message))
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun cancelPresetImport() {
        pendingImportJson = null
        _uiState.update { it.copy(pendingPresetImportPreview = null) }
    }

    fun refreshHardwareProbe() {
        viewModelScope.launch {
            _uiState.update { it.copy(isProbingHardware = true) }
            val profile = hardwareProfileInspector.refreshMemoryAndProbe()
            _uiState.update { it.copy(hardwareProfile = profile, isProbingHardware = false) }
        }
    }

    private fun loadInstalledAiModels() {
        val manager = aiRuntimeManager ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val models = runCatching { manager.inspectInstalledModels() }.getOrDefault(emptyList())
            _uiState.update { it.copy(installedAiModels = models) }
        }
    }

    private fun ensureHardwareProfile() {
        viewModelScope.launch {
            if (_uiState.value.hardwareProfile == null) {
                _uiState.update { it.copy(isProbingHardware = true) }
                val profile = hardwareProfileInspector.ensureProbed()
                _uiState.update { it.copy(hardwareProfile = profile, isProbingHardware = false) }
            }
        }
    }

    companion object {
        private const val KEY_PENDING_IMPORT_JSON = "settings_pending_preset_import_json"
        private const val KEY_IMPORT_STRATEGY = "settings_preset_import_strategy"

        fun provideFactory(
            settingsRepository: SettingsRepository,
            mediaRepository: MediaRepository,
            projectDraftRepository: ProjectDraftRepository,
            customPresetRepository: CustomPresetRepository,
            presetDocumentStorage: PresetDocumentStorage,
            hardwareProfileInspector: HardwareProfileInspector,
            libraryOrganizationRepository: LibraryOrganizationRepository? = null,
            aiRuntimeManager: AiRuntimeManager? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                return SettingsViewModel(
                    settingsRepository = settingsRepository,
                    mediaRepository = mediaRepository,
                    projectDraftRepository = projectDraftRepository,
                    customPresetRepository = customPresetRepository,
                    presetDocumentStorage = presetDocumentStorage,
                    hardwareProfileInspector = hardwareProfileInspector,
                    savedStateHandle = extras.createSavedStateHandle(),
                    libraryOrganizationRepository = libraryOrganizationRepository,
                    aiRuntimeManager = aiRuntimeManager
                ) as T
            }
        }
    }
}
