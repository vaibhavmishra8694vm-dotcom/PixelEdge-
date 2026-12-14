package com.example.ui.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.core.common.AppConstants
import com.example.core.common.AppResult
import com.example.core.graph.EditGraphSnapshot
import com.example.core.imaging.ImageDecoderContract
import com.example.core.imaging.ImageMetadataDescriptor
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.HardwareProfileInspector
import com.example.data.repository.MediaRepository
import com.example.data.repository.ProjectDraftRepository
import com.example.domain.model.ExifSummary
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import com.example.ui.gallery.ExifInspectorState
import com.example.ui.navigation.PixelEdgeRoutes
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface EditorCanvasState {
    data object Loading : EditorCanvasState
    data class Ready(
        val bitmap: Bitmap,
        val descriptor: ImageMetadataDescriptor,
        val displayName: String,
        val graph: EditGraphSnapshot
    ) : EditorCanvasState

    data class Error(val message: String) : EditorCanvasState
}

data class EditorUiState(
    val uriString: String = "",
    val canvasState: EditorCanvasState = EditorCanvasState.Loading,
    val hardwareProfile: DeviceHardwareProfile? = null,
    val showGridOverlay: Boolean = false,
    val showTelemetryHud: Boolean = true,
    val isDraftPinned: Boolean = false,
    val exifInspector: ExifInspectorState = ExifInspectorState.Hidden
)

sealed interface EditorEffect {
    data class ShowMessage(val message: String) : EditorEffect
}

class EditorViewModel(
    private val imageDecoder: ImageDecoderContract,
    private val mediaRepository: MediaRepository,
    private val projectDraftRepository: ProjectDraftRepository,
    private val hardwareProfileInspector: HardwareProfileInspector,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val photoUriString: String = savedStateHandle
        .get<String>(PixelEdgeRoutes.ARG_PHOTO_URI)
        .orEmpty()

    private val _uiState = MutableStateFlow(EditorUiState(uriString = photoUriString))
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<EditorEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<EditorEffect> = _effects.asSharedFlow()

    private var cachedExif: ExifSummary? = null

    init {
        observeHardwareProfile()
        observeDraftStatus()
        loadFullResolutionPreview()
    }

    private fun observeHardwareProfile() {
        viewModelScope.launch {
            hardwareProfileInspector.profile.collectLatest { profile ->
                _uiState.update { it.copy(hardwareProfile = profile) }
            }
        }
    }

    private fun observeDraftStatus() {
        if (photoUriString.isBlank()) return
        viewModelScope.launch {
            projectDraftRepository.observeDraftByUri(photoUriString).collectLatest { draft ->
                _uiState.update { it.copy(isDraftPinned = draft != null) }
            }
        }
    }

    fun loadFullResolutionPreview() {
        if (photoUriString.isBlank()) {
            _uiState.update {
                it.copy(canvasState = EditorCanvasState.Error("No image URI was provided."))
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(canvasState = EditorCanvasState.Loading) }
            val hw = hardwareProfileInspector.ensureProbed()
            val uri = Uri.parse(photoUriString)

            val resolvedMeta = mediaRepository.resolveExternalUri(uri)
            val displayName = when (resolvedMeta) {
                is AppResult.Success -> resolvedMeta.data.displayName
                is AppResult.Error -> {
                    _uiState.update {
                        it.copy(canvasState = EditorCanvasState.Error(resolvedMeta.message))
                    }
                    return@launch
                }
                AppResult.Loading -> "Image"
            }

            val maxTex = hw.gpu.maxTextureSize.takeIf { it > 0 }
                ?: AppConstants.DEFAULT_SAFE_MAX_TEXTURE_SIZE

            when (val decoded = imageDecoder.decodePreview(uri, maxTex, hw.memory.isLowMemory)) {
                is AppResult.Success -> {
                    val data = decoded.data
                    _uiState.update {
                        it.copy(
                            hardwareProfile = hw,
                            canvasState = EditorCanvasState.Ready(
                                bitmap = data.bitmap,
                                descriptor = data.descriptor,
                                displayName = displayName,
                                graph = EditGraphSnapshot(sourceUri = photoUriString)
                            )
                        )
                    }
                }
                is AppResult.Error -> {
                    _uiState.update {
                        it.copy(canvasState = EditorCanvasState.Error(decoded.message))
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun toggleGridOverlay() {
        _uiState.update { it.copy(showGridOverlay = !it.showGridOverlay) }
    }

    fun toggleTelemetryHud() {
        _uiState.update { it.copy(showTelemetryHud = !it.showTelemetryHud) }
    }

    fun togglePinDraft() {
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        viewModelScope.launch {
            if (_uiState.value.isDraftPinned) {
                projectDraftRepository.deleteDraftByUri(photoUriString)
                _effects.emit(EditorEffect.ShowMessage("Draft removed from local library"))
            } else {
                val draft = ProjectDraft(
                    photoUri = photoUriString,
                    displayName = ready.displayName,
                    formatName = ready.descriptor.format.name,
                    width = ready.descriptor.width,
                    height = ready.descriptor.height,
                    graphJson = ready.graph.toCompactJson(),
                    updatedAtMillis = System.currentTimeMillis()
                )
                projectDraftRepository.saveDraft(draft)
                _effects.emit(EditorEffect.ShowMessage("Draft registered locally"))
            }
        }
    }

    fun openExifInspector() {
        val ready = _uiState.value.canvasState as? EditorCanvasState.Ready
        val syntheticPhoto = PhotoAsset(
            id = photoUriString.hashCode().toLong(),
            uriString = photoUriString,
            displayName = ready?.displayName ?: "Image",
            mimeType = ready?.descriptor?.format?.canonicalMimeType.orEmpty(),
            format = ready?.descriptor?.format ?: ImageFormat.UNKNOWN,
            sizeBytes = 0L,
            width = ready?.descriptor?.width ?: 0,
            height = ready?.descriptor?.height ?: 0,
            dateModifiedSeconds = System.currentTimeMillis() / 1000L,
            dateTakenMillis = null,
            bucketId = "editor",
            bucketDisplayName = "Studio",
            relativePath = null
        )

        val existing = cachedExif
        if (existing != null) {
            _uiState.update {
                it.copy(exifInspector = ExifInspectorState.Loaded(syntheticPhoto, existing))
            }
            return
        }

        _uiState.update { it.copy(exifInspector = ExifInspectorState.Loading(syntheticPhoto)) }
        viewModelScope.launch {
            val uri = Uri.parse(photoUriString)
            when (val result = mediaRepository.readExifForUri(uri)) {
                is AppResult.Success -> {
                    cachedExif = result.data
                    _uiState.update {
                        it.copy(exifInspector = ExifInspectorState.Loaded(syntheticPhoto, result.data))
                    }
                }
                is AppResult.Error -> {
                    _uiState.update {
                        it.copy(exifInspector = ExifInspectorState.Error(syntheticPhoto, result.message))
                    }
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun dismissExifInspector() {
        _uiState.update { it.copy(exifInspector = ExifInspectorState.Hidden) }
    }

    companion object {
        fun provideFactory(
            imageDecoder: ImageDecoderContract,
            mediaRepository: MediaRepository,
            projectDraftRepository: ProjectDraftRepository,
            hardwareProfileInspector: HardwareProfileInspector
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                return EditorViewModel(
                    imageDecoder = imageDecoder,
                    mediaRepository = mediaRepository,
                    projectDraftRepository = projectDraftRepository,
                    hardwareProfileInspector = hardwareProfileInspector,
                    savedStateHandle = extras.createSavedStateHandle()
                ) as T
            }
        }
    }
}
