package com.example.core.storage

import android.content.Context
import android.net.Uri
import com.example.core.common.AppResult
import com.example.core.common.BoundedStreamReader
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.common.StreamSizeLimitExceededException
import kotlinx.coroutines.withContext

/**
 * 100% offline SAF document reader/writer for custom presets (`.pxlook.json`) and
 * style pack backup archives (`.pxpack.json`). Reads are bounded to prevent OOM if a
 * user selects an unexpected large binary file.
 */
class PresetDocumentStorage(
    private val appContext: Context,
    private val dispatchers: DispatcherProvider
) {

    suspend fun readUtf8Text(uri: Uri): AppResult<String> = withContext(dispatchers.io) {
        try {
            val bytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                BoundedStreamReader.readAllBounded(input, MAX_DOCUMENT_BYTES)
            } ?: return@withContext AppResult.Error(
                message = "Unable to open selected preset file.",
                reason = ErrorReason.FILE_NOT_FOUND
            )
            AppResult.Success(bytes.toString(Charsets.UTF_8))
        } catch (e: StreamSizeLimitExceededException) {
            AppResult.Error(
                message = "Selected preset file exceeds the 4 MB size limit.",
                cause = e,
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Failed to read preset file: ${t.localizedMessage ?: "I/O error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        }
    }

    suspend fun writeUtf8Text(uri: Uri, json: String): AppResult<Int> = withContext(dispatchers.io) {
        try {
            val bytes = json.toByteArray(Charsets.UTF_8)
            appContext.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: return@withContext AppResult.Error(
                message = "Unable to open destination file for preset export.",
                reason = ErrorReason.IO_FAILURE
            )
            AppResult.Success(bytes.size)
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Failed to write preset file: ${t.localizedMessage ?: "I/O error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        }
    }

    companion object {
        const val MAX_DOCUMENT_BYTES = 4 * 1024 * 1024 // 4 MB safety cap
    }
}
