package com.example.core.common

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import com.example.domain.model.ImageFormat
import java.io.File
import java.text.DecimalFormat
import java.util.Locale

data class ValidatedUriDescriptor(
    val uri: Uri,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val format: ImageFormat
)

object UriFileHelper {

    private val sizeFormatterThreadLocal = ThreadLocal.withInitial { DecimalFormat("#,##0.#") }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024.0 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        val formatter = sizeFormatterThreadLocal.get() ?: DecimalFormat("#,##0.#")
        return "${formatter.format(value)} ${units[index]}"
    }

    fun formatMegapixels(width: Int, height: Int): String {
        if (width <= 0 || height <= 0) return "—"
        val mp = (width.toLong() * height.toLong()) / 1_000_000.0
        return String.format(Locale.US, "%.1f MP", mp)
    }

    fun sanitizeDisplayName(rawName: String?): String {
        if (rawName.isNullOrBlank()) return "Untitled"
        val leaf = rawName.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = buildString(leaf.length) {
            for (ch in leaf) {
                if (!Character.isISOControl(ch)) {
                    append(ch)
                }
            }
        }.trim()
        return cleaned.ifEmpty { "Untitled" }
    }

    fun extractExtension(nameOrPath: String?): String {
        if (nameOrPath.isNullOrBlank()) return ""
        val leaf = nameOrPath.substringAfterLast('/').substringAfterLast('\\')
        val dotIndex = leaf.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex >= leaf.lastIndex) return ""
        return leaf.substring(dotIndex + 1).lowercase(Locale.ROOT)
    }

    fun isExternalStorageReadable(): Boolean {
        val state = Environment.getExternalStorageState()
        return state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
    }

    fun validateMetadata(
        scheme: String?,
        displayName: String?,
        mimeType: String?,
        sizeBytes: Long,
        exists: Boolean
    ): AppResult<ImageFormat> {
        if (scheme == null || scheme.lowercase(Locale.ROOT) !in AppConstants.SUPPORTED_URI_SCHEMES) {
            return AppResult.Error(
                message = "Unsupported URI scheme: ${scheme ?: "none"}",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
        if (!exists) {
            return AppResult.Error(
                message = "Image file no longer exists or was moved.",
                reason = ErrorReason.FILE_NOT_FOUND
            )
        }
        if (sizeBytes <= 0L) {
            return AppResult.Error(
                message = "Image file is empty (0 bytes).",
                reason = ErrorReason.ZERO_BYTE_FILE
            )
        }

        val format = ImageFormat.detect(mimeType = mimeType, fileName = displayName)
        val isGenericImageMime = mimeType?.lowercase(Locale.ROOT)?.startsWith("image/") == true
        if (format == ImageFormat.UNKNOWN && !isGenericImageMime) {
            return AppResult.Error(
                message = "Unsupported file format (${mimeType ?: "unknown"}).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
        return AppResult.Success(format)
    }

    fun validateImageUri(context: Context, uri: Uri): AppResult<ValidatedUriDescriptor> {
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme == null || scheme !in AppConstants.SUPPORTED_URI_SCHEMES) {
            return AppResult.Error(
                message = "Unsupported URI scheme.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        return when (scheme) {
            ContentResolver.SCHEME_FILE -> validateFileUri(context, uri)
            ContentResolver.SCHEME_CONTENT -> validateContentUri(context.contentResolver, uri)
            else -> AppResult.Error(
                message = "Unsupported URI scheme.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
    }

    /**
     * Returns true when [uri] is a `file://` URI whose canonical target lies inside this app's
     * private storage (`dataDir`, `filesDir`, `cacheDir`, or `noBackupFilesDir`).
     */
    fun isAppPrivateFileUri(context: Context, uri: Uri): Boolean {
        if (!uri.scheme.equals(ContentResolver.SCHEME_FILE, ignoreCase = true)) return false
        val path = uri.path ?: return false
        val canonicalTarget = runCatching { File(path).canonicalFile }.getOrNull() ?: return true
        val privateRoots = buildList {
            context.applicationInfo?.dataDir?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
            context.filesDir?.let { add(it) }
            context.cacheDir?.let { add(it) }
            context.noBackupFilesDir?.let { add(it) }
        }
        return privateRoots.any { root ->
            val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return@any false
            val rootPath = canonicalRoot.path.trimEnd(File.separatorChar)
            canonicalTarget.path == rootPath ||
                canonicalTarget.path.startsWith("$rootPath${File.separatorChar}")
        }
    }

    private fun validateFileUri(context: Context, uri: Uri): AppResult<ValidatedUriDescriptor> {
        val path = uri.path ?: return AppResult.Error(
            message = "Invalid file URI.",
            reason = ErrorReason.FILE_NOT_FOUND
        )
        if (isAppPrivateFileUri(context, uri)) {
            return AppResult.Error(
                message = "Access to private app files is not allowed.",
                reason = ErrorReason.PERMISSION_DENIED
            )
        }
        val file = File(path)
        val exists = runCatching { file.exists() && file.isFile && file.canRead() }.getOrDefault(false)
        val sizeBytes = if (exists) file.length() else 0L
        val displayName = sanitizeDisplayName(file.name)
        val format = ImageFormat.detect(mimeType = null, fileName = displayName)
        val mimeGuess = format.canonicalMimeType

        return when (val result = validateMetadata(uri.scheme, displayName, mimeGuess, sizeBytes, exists)) {
            is AppResult.Success -> AppResult.Success(
                ValidatedUriDescriptor(
                    uri = uri,
                    displayName = displayName,
                    mimeType = mimeGuess,
                    sizeBytes = sizeBytes,
                    format = result.data
                )
            )
            is AppResult.Error -> result
            AppResult.Loading -> AppResult.Loading
        }
    }

    private fun validateContentUri(
        resolver: ContentResolver,
        uri: Uri
    ): AppResult<ValidatedUriDescriptor> {
        var displayName = sanitizeDisplayName(uri.lastPathSegment)
        var sizeBytes = -1L

        val queried = runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) {
                        displayName = sanitizeDisplayName(cursor.getString(nameIdx))
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                    true
                } else {
                    false
                }
            } ?: false
        }

        if (queried.isFailure) {
            val ex = queried.exceptionOrNull()
            return if (ex is SecurityException) {
                AppResult.Error(
                    message = "Permission to read this image was revoked.",
                    cause = ex,
                    reason = ErrorReason.PERMISSION_DENIED
                )
            } else {
                AppResult.Error(
                    message = "Unable to inspect image URI.",
                    cause = ex,
                    reason = ErrorReason.IO_FAILURE
                )
            }
        }

        val mimeType = runCatching { resolver.getType(uri) }.getOrNull()

        val fdCheck = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (sizeBytes < 0L && afd.length >= 0L) {
                    sizeBytes = afd.length
                }
                true
            } ?: false
        }

        val exists = fdCheck.getOrElse { ex ->
            if (ex is SecurityException) {
                return AppResult.Error(
                    message = "Permission to read this image was revoked.",
                    cause = ex,
                    reason = ErrorReason.PERMISSION_DENIED
                )
            }
            false
        }

        if (exists && sizeBytes < 0L) {
            val hasBytes = runCatching {
                resolver.openInputStream(uri)?.use { it.read() != -1 } ?: false
            }.getOrDefault(false)
            sizeBytes = if (hasBytes) 1L else 0L
        }

        return when (val check = validateMetadata(uri.scheme, displayName, mimeType, sizeBytes, exists)) {
            is AppResult.Success -> AppResult.Success(
                ValidatedUriDescriptor(
                    uri = uri,
                    displayName = displayName,
                    mimeType = mimeType,
                    sizeBytes = sizeBytes,
                    format = check.data
                )
            )
            is AppResult.Error -> check
            AppResult.Loading -> AppResult.Loading
        }
    }
}
