package com.example.core.storage

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.app.RecoverableSecurityException
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.common.UriFileHelper
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

sealed interface DeleteMediaResult {
    data class Deleted(val count: Int) : DeleteMediaResult
    data class NeedsConfirmation(val intentSender: IntentSender) : DeleteMediaResult
    data class Failed(val message: String) : DeleteMediaResult
}

class MediaStoreDataSource(
    private val context: Context,
    private val dispatchers: DispatcherProvider
) {

    @OptIn(FlowPreview::class)
    fun observeMediaChanges(): Flow<Unit> = callbackFlow {
        val resolver: ContentResolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                trySend(Unit)
            }
        }

        val registered = runCatching {
            resolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                observer
            )
            true
        }.getOrDefault(false)

        awaitClose {
            if (registered) {
                runCatching { resolver.unregisterContentObserver(observer) }
            }
        }
    }
        .debounce(250L)
        .flowOn(dispatchers.io)

    suspend fun queryAllPhotos(): AppResult<List<PhotoAsset>> = withContext(dispatchers.io) {
        if (!UriFileHelper.isExternalStorageReadable()) {
            return@withContext AppResult.Error(
                message = "External storage is unmounted or unavailable.",
                reason = ErrorReason.STORAGE_UNAVAILABLE
            )
        }

        val collectionUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val projection = buildList {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DISPLAY_NAME)
            add(MediaStore.Images.Media.MIME_TYPE)
            add(MediaStore.Images.Media.SIZE)
            add(MediaStore.Images.Media.WIDTH)
            add(MediaStore.Images.Media.HEIGHT)
            add(MediaStore.Images.Media.DATE_MODIFIED)
            add(MediaStore.Images.Media.DATE_ADDED)
            add(MediaStore.Images.Media.DATE_TAKEN)
            add(MediaStore.Images.Media.BUCKET_ID)
            add(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Images.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Images.Media.DATA)
            }
        }.toTypedArray()

        val selectionParts = mutableListOf("${MediaStore.Images.Media.SIZE} > 0")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selectionParts.add("${MediaStore.Images.Media.IS_PENDING} = 0")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            selectionParts.add("${MediaStore.Images.Media.IS_TRASHED} = 0")
        }
        val selection = selectionParts.joinToString(" AND ")
        val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} DESC"

        val results = ArrayList<PhotoAsset>(256)
        try {
            context.contentResolver.query(
                collectionUri,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                val widthCol = cursor.getColumnIndex(MediaStore.Images.Media.WIDTH)
                val heightCol = cursor.getColumnIndex(MediaStore.Images.Media.HEIGHT)
                val dateModCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
                val dateAddedCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                val dateTakenCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
                val bucketIdCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_ID)
                val bucketNameCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                }

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val sizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                    if (sizeBytes <= 0L) continue

                    val rawName = if (nameCol >= 0) cursor.getString(nameCol) else null
                    val displayName = UriFileHelper.sanitizeDisplayName(rawName)
                    val mimeType = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
                    val format = ImageFormat.detect(mimeType = mimeType, fileName = displayName)

                    val width = if (widthCol >= 0) cursor.getInt(widthCol).coerceAtLeast(0) else 0
                    val height = if (heightCol >= 0) cursor.getInt(heightCol).coerceAtLeast(0) else 0
                    val dateMod = if (dateModCol >= 0) cursor.getLong(dateModCol) else 0L
                    val dateAdded = if (dateAddedCol >= 0 && !cursor.isNull(dateAddedCol)) {
                        cursor.getLong(dateAddedCol).takeIf { it > 0L } ?: dateMod
                    } else {
                        dateMod
                    }
                    val dateTaken = if (dateTakenCol >= 0 && !cursor.isNull(dateTakenCol)) {
                        cursor.getLong(dateTakenCol)
                    } else {
                        null
                    }
                    val bucketId = if (bucketIdCol >= 0) {
                        cursor.getString(bucketIdCol).orEmpty().ifBlank { "default_bucket" }
                    } else {
                        "default_bucket"
                    }
                    val bucketName = if (bucketNameCol >= 0) {
                        UriFileHelper.sanitizeDisplayName(cursor.getString(bucketNameCol))
                    } else {
                        "Pictures"
                    }
                    val relPath = if (pathCol >= 0) cursor.getString(pathCol) else null
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        id
                    )

                    results.add(
                        PhotoAsset(
                            id = id,
                            uriString = contentUri.toString(),
                            displayName = displayName,
                            mimeType = mimeType,
                            format = format,
                            sizeBytes = sizeBytes,
                            width = width,
                            height = height,
                            dateModifiedSeconds = dateMod,
                            dateTakenMillis = dateTaken,
                            bucketId = bucketId,
                            bucketDisplayName = bucketName,
                            relativePath = relPath,
                            dateAddedSeconds = dateAdded
                        )
                    )
                }
            }
            AppResult.Success(results)
        } catch (se: SecurityException) {
            AppResult.Error(
                message = "Photo library permission is missing or was revoked.",
                cause = se,
                reason = ErrorReason.PERMISSION_DENIED
            )
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Failed to query device photo library.",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        }
    }

    suspend fun queryPhotosInFolders(folderPrefixes: List<String>): AppResult<List<PhotoAsset>> =
        withContext(dispatchers.io) {
            when (val all = queryAllPhotos()) {
                is AppResult.Success -> {
                    val filtered = all.data.filter { photo ->
                        com.example.ui.exports.ExportedPhotosEngine.isInExportFolders(
                            relativePathOrFilePath = photo.relativePath,
                            folderPrefixes = folderPrefixes
                        )
                    }.sortedWith(
                        compareByDescending<PhotoAsset> { it.dateAddedSeconds }
                            .thenByDescending { it.dateModifiedSeconds }
                    )
                    AppResult.Success(filtered)
                }
                is AppResult.Error -> all
                AppResult.Loading -> AppResult.Loading
            }
        }

    suspend fun deletePhotos(uris: List<Uri>): DeleteMediaResult = withContext(dispatchers.io) {
        if (uris.isEmpty()) return@withContext DeleteMediaResult.Deleted(0)
        val resolver = context.contentResolver

        // Try direct deletion first (succeeds for files owned by PixelEdge on Q+/R+).
        var deletedCount = 0
        val remaining = mutableListOf<Uri>()
        for (uri in uris) {
            try {
                val rows = resolver.delete(uri, null, null)
                if (rows > 0) {
                    deletedCount++
                } else {
                    remaining.add(uri)
                }
            } catch (se: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    remaining.add(uri)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && se is RecoverableSecurityException) {
                    return@withContext DeleteMediaResult.NeedsConfirmation(se.userAction.actionIntent.intentSender)
                } else {
                    return@withContext DeleteMediaResult.Failed(se.message ?: "Permission denied")
                }
            } catch (t: Throwable) {
                return@withContext DeleteMediaResult.Failed(t.message ?: "Delete failed")
            }
        }

        if (remaining.isEmpty()) {
            return@withContext DeleteMediaResult.Deleted(deletedCount)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return@withContext try {
                val pending = MediaStore.createDeleteRequest(resolver, remaining)
                DeleteMediaResult.NeedsConfirmation(pending.intentSender)
            } catch (t: Throwable) {
                if (deletedCount > 0) DeleteMediaResult.Deleted(deletedCount)
                else DeleteMediaResult.Failed(t.message ?: "Could not request delete confirmation")
            }
        }

        if (deletedCount > 0) DeleteMediaResult.Deleted(deletedCount)
        else DeleteMediaResult.Failed("Could not delete selected file(s)")
    }
}
