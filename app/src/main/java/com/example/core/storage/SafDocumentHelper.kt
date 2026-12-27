package com.example.core.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.UriFileHelper
import com.example.domain.model.PhotoAsset
import kotlinx.coroutines.withContext

class SafDocumentHelper(
    private val context: Context,
    private val dispatchers: DispatcherProvider
) {

    fun extractExternalImageUri(intent: Intent?): Uri? {
        if (intent == null) return null
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }

        if (uri != null && UriFileHelper.isAppPrivateFileUri(context, uri)) {
            return null
        }

        if (uri != null && (intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) {
            tryPersistReadPermission(uri)
        }
        return uri
    }

    fun tryPersistReadPermission(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    suspend fun resolveDocumentAsPhotoAsset(uri: Uri): AppResult<PhotoAsset> = withContext(dispatchers.io) {
        when (val validated = UriFileHelper.validateImageUri(context, uri)) {
            is AppResult.Success -> {
                val desc = validated.data
                AppResult.Success(
                    PhotoAsset(
                        id = uri.toString().hashCode().toLong(),
                        uriString = uri.toString(),
                        displayName = desc.displayName,
                        mimeType = desc.mimeType.orEmpty(),
                        format = desc.format,
                        sizeBytes = desc.sizeBytes,
                        width = 0,
                        height = 0,
                        dateModifiedSeconds = System.currentTimeMillis() / 1000L,
                        dateTakenMillis = null,
                        bucketId = "external_saf",
                        bucketDisplayName = "External Document",
                        relativePath = uri.path
                    )
                )
            }
            is AppResult.Error -> validated
            AppResult.Loading -> AppResult.Loading
        }
    }

    fun isUriReadable(uriString: String): Boolean {
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return UriFileHelper.validateImageUri(context, parsed) is AppResult.Success
    }
}
