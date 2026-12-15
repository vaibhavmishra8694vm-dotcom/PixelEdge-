package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.HardwareProfileInspector
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AppSettings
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
    val cacheSizeBytes: Long = 0L,
    val isClearingCache: Boolean = false,
    val savedDraftCount: Int = 0,
    val hardwareProfile: DeviceHardwareProfile? = null,
    val isProbingHardware: Boolean = false
)

sealed interface SettingsEffect {
    data class ShowMessage(val message: String) : SettingsEffect
}

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val mediaRepository: MediaRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val hardwareProfileInspector: HardwareProfileInspector
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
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
            hardwareProfileInspector.profile.collectLatest { hw ->
                _uiState.update { it.copy(hardwareProfile = hw) }
            }
        }
        refreshCacheSize()
        ensureHardwareProfile()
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

    fun refreshCacheSize() {
        viewModelScope.launch {
            val size = mediaRepository.getCacheSizeBytes()
            _uiState.update { it.copy(cacheSizeBytes = size) }
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingCache = true) }
            val remaining = mediaRepository.clearCaches()
            _uiState.update { it.copy(cacheSizeBytes = remaining, isClearingCache = false) }
            _effects.emit(SettingsEffect.ShowMessage("Local cache cleared"))
        }
    }

    fun refreshHardwareProbe() {
        viewModelScope.launch {
            _uiState.update { it.copy(isProbingHardware = true) }
            val profile = hardwareProfileInspector.refreshMemoryAndProbe()
            _uiState.update { it.copy(hardwareProfile = profile, isProbingHardware = false) }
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
        fun provideFactory(
            settingsRepository: SettingsRepository,
            mediaRepository: MediaRepository,
            projectDraftRepository: ProjectDraftRepository,
            hardwareProfileInspector: HardwareProfileInspector
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(
                    settingsRepository = settingsRepository,
                    mediaRepository = mediaRepository,
                    projectDraftRepository = projectDraftRepository,
                    hardwareProfileInspector = hardwareProfileInspector
                ) as T
            }
        }
    }
}
