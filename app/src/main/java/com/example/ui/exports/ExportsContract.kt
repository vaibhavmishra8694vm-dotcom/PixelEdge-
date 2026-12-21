package com.example.ui.exports

import android.content.IntentSender
import com.example.domain.model.MediaPermissionState

data class ExportsUiState(
    val permissionState: MediaPermissionState = MediaPermissionState.DENIED,
    val isLoading: Boolean = false,
    val items: List<ExportedPhotoItem> = emptyList(),
    val isSelectionMode: Boolean = false,
    val selectedUris: Set<String> = emptySet(),
    val errorMessage: String? = null
) {
    val exportedCount: Int get() = items.count { !it.isFileMissing }
}

sealed interface ExportsEffect {
    data class RequestDeleteConfirmation(val intentSender: IntentSender) : ExportsEffect
    data class ShowMessage(val message: String) : ExportsEffect
    data class Deleted(val count: Int) : ExportsEffect
}
