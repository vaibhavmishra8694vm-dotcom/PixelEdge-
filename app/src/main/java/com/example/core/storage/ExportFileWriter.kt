package com.example.core.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.imaging.ExportDestinationMode
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportSuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * 100% offline image encoder and atomic destination writer for MediaStore (`Pictures/PixelEdge`)
 * and Storage Access Framework (`CreateDocument`) URIs across API 26–35+.
 *
 * Uses `IS_PENDING = 1 -> 0` on API 29+ with automatic row deletion on cancellation/error so
 * aborted exports never leave corrupt or 0-byte ghost entries in the user's Gallery.
 */
class ExportFileWriter(
    private val context: Context,
    private val dispatchers: DispatcherProvider
) {

    suspend fun writeToMediaStore(
        bitmap: Bitmap,
        sourceUri: Uri,
        fileName: String,
        options: ExportOptions,
        startTimeMillis: Long
    ): AppResult<ExportSuccessResult> = withContext(dispatchers.io) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext AppResult.Error(
                message = "Direct Gallery export requires Android 10+. Use Save As… to save anywhere on Android 8–9.",
                reason = ErrorReason.PERMISSION_DENIED
            )
        }

        val cleanOpts = options.sanitized()
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, cleanOpts.format.mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PixelEdge")
            put(MediaStore.Images.Media.WIDTH, bitmap.width)
            put(MediaStore.Images.Media.HEIGHT, bitmap.height)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        var insertedUri: Uri? = null
        var tempFile: File? = null
        try {
            coroutineContext.ensureActive()
            tempFile = encodeBitmapToTempFile(bitmap, sourceUri, cleanOpts)
            val fileSize = tempFile.length()

            coroutineContext.ensureActive()
            insertedUri = resolver.insert(collection, values)
                ?: return@withContext AppResult.Error(
                    message = "Unable to create Gallery media entry.",
                    reason = ErrorReason.IO_FAILURE
                )

            resolver.openOutputStream(insertedUri)?.use { out ->
                BufferedOutputStream(out, IO_BUFFER_BYTES).use { bos ->
                    tempFile.inputStream().use { input ->
                        val buffer = ByteArray(IO_BUFFER_BYTES)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            bos.write(buffer, 0, read)
                        }
                        bos.flush()
                    }
                }
            } ?: throw IllegalStateException("Failed to open destination MediaStore stream.")

            coroutineContext.ensureActive()
            val finalizeValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(insertedUri, finalizeValues, null, null)

            val durationMs = (System.currentTimeMillis() - startTimeMillis).coerceAtLeast(1L)
            AppResult.Success(
                ExportSuccessResult(
                    uriString = insertedUri.toString(),
                    displayName = fileName,
                    format = cleanOpts.format,
                    outputWidth = bitmap.width,
                    outputHeight = bitmap.height,
                    fileSizeBytes = fileSize,
                    colorProfile = cleanOpts.colorProfile,
                    durationMs = durationMs,
                    destinationMode = ExportDestinationMode.MEDIA_STORE_GALLERY
                )
            )
        } catch (ce: CancellationException) {
            cleanupPendingMediaStoreEntry(insertedUri)
            throw ce
        } catch (se: SecurityException) {
            cleanupPendingMediaStoreEntry(insertedUri)
            AppResult.Error(
                message = "Permission denied while saving to Gallery.",
                cause = se,
                reason = ErrorReason.PERMISSION_DENIED
            )
        } catch (t: Throwable) {
            cleanupPendingMediaStoreEntry(insertedUri)
            AppResult.Error(
                message = "Export failed while saving file: ${t.localizedMessage ?: "I/O error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        } finally {
            runCatching { tempFile?.delete() }
        }
    }

    suspend fun writeToSafUri(
        bitmap: Bitmap,
        sourceUri: Uri,
        destinationUri: Uri,
        options: ExportOptions,
        startTimeMillis: Long
    ): AppResult<ExportSuccessResult> = withContext(dispatchers.io) {
        val cleanOpts = options.sanitized()
        val resolver = context.contentResolver
        var tempFile: File? = null
        try {
            coroutineContext.ensureActive()
            tempFile = encodeBitmapToTempFile(bitmap, sourceUri, cleanOpts)
            val fileSize = tempFile.length()

            coroutineContext.ensureActive()
            resolver.openOutputStream(destinationUri, "w")?.use { out ->
                BufferedOutputStream(out, IO_BUFFER_BYTES).use { bos ->
                    tempFile.inputStream().use { input ->
                        val buffer = ByteArray(IO_BUFFER_BYTES)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            bos.write(buffer, 0, read)
                        }
                        bos.flush()
                    }
                }
            } ?: return@withContext AppResult.Error(
                message = "Unable to open selected destination file.",
                reason = ErrorReason.IO_FAILURE
            )

            val resolvedName = runCatching {
                resolver.query(destinationUri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) com.example.core.common.UriFileHelper.sanitizeDisplayName(cursor.getString(idx)) else null
                        } else null
                    }
            }.getOrNull()
                ?: destinationUri.lastPathSegment?.let { com.example.core.common.UriFileHelper.sanitizeDisplayName(it) }
                ?: "Exported.${cleanOpts.format.extension}"
            val durationMs = (System.currentTimeMillis() - startTimeMillis).coerceAtLeast(1L)
            AppResult.Success(
                ExportSuccessResult(
                    uriString = destinationUri.toString(),
                    displayName = resolvedName,
                    format = cleanOpts.format,
                    outputWidth = bitmap.width,
                    outputHeight = bitmap.height,
                    fileSizeBytes = fileSize,
                    colorProfile = cleanOpts.colorProfile,
                    durationMs = durationMs,
                    destinationMode = ExportDestinationMode.SAF_DOCUMENT
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            AppResult.Error(
                message = "Destination folder access was denied or revoked.",
                cause = se,
                reason = ErrorReason.PERMISSION_DENIED
            )
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Save As failed: ${t.localizedMessage ?: "I/O error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        } finally {
            runCatching { tempFile?.delete() }
        }
    }

    private fun encodeBitmapToTempFile(
        bitmap: Bitmap,
        sourceUri: Uri,
        options: ExportOptions
    ): File {
        val tempFile = File.createTempFile("pixeledge_exp_", ".${options.format.extension}", context.cacheDir)
        try {
            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos, IO_BUFFER_BYTES).use { bos ->
                    val compressFormat = resolveCompressFormat(options.format)
                    val quality = if (options.format.supportsQuality) options.quality else 100
                    val ok = bitmap.compress(compressFormat, quality, bos)
                    if (!ok) {
                        throw IllegalStateException("Bitmap encoder returned false for ${options.format.displayName}")
                    }
                    bos.flush()
                }
            }

            val mode = options.effectiveMetadataMode
            if (options.format.supportsExif && mode != com.example.core.imaging.ExportMetadataMode.STRIP_ALL) {
                applySanitizedExifMetadata(
                    sourceUri = sourceUri,
                    destFile = tempFile,
                    outputWidth = bitmap.width,
                    outputHeight = bitmap.height,
                    metadataMode = mode
                )
            }
            return tempFile
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            throw t
        }
    }

    private fun applySanitizedExifMetadata(
        sourceUri: Uri,
        destFile: File,
        outputWidth: Int,
        outputHeight: Int,
        metadataMode: com.example.core.imaging.ExportMetadataMode
    ) {
        if (metadataMode == com.example.core.imaging.ExportMetadataMode.STRIP_ALL) return
        runCatching {
            val dstExif = ExifInterface(destFile.absolutePath)
            val srcExif = context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                ExifInterface(stream)
            }
            val tagsToCopy = when (metadataMode) {
                com.example.core.imaging.ExportMetadataMode.PRESERVE_ESSENTIAL -> PRESERVED_EXIF_TAGS
                com.example.core.imaging.ExportMetadataMode.STRIP_PRIVACY -> TECHNICAL_ONLY_EXIF_TAGS
                com.example.core.imaging.ExportMetadataMode.STRIP_ALL -> emptyArray()
            }
            if (srcExif != null) {
                for (tag in tagsToCopy) {
                    val value = srcExif.getAttribute(tag)
                    if (!value.isNullOrBlank()) {
                        dstExif.setAttribute(tag, value)
                    }
                }
            }
            // Pixels are already baked into upright crop/rotated coordinates; prevent Gallery double-rotation.
            dstExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            dstExif.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, outputWidth.toString())
            dstExif.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, outputHeight.toString())
            dstExif.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, outputWidth.toString())
            dstExif.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, outputHeight.toString())
            dstExif.setAttribute(ExifInterface.TAG_SOFTWARE, "PixelEdge")
            dstExif.saveAttributes()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveCompressFormat(format: ExportFormat): Bitmap.CompressFormat = when (format) {
        ExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
        ExportFormat.PNG -> Bitmap.CompressFormat.PNG
        ExportFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
    }

    private fun cleanupPendingMediaStoreEntry(uri: Uri?) {
        if (uri == null) return
        runCatching { context.contentResolver.delete(uri, null, null) }
    }

    private companion object {
        const val IO_BUFFER_BYTES = 64 * 1024

        val TECHNICAL_ONLY_EXIF_TAGS = arrayOf(
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_LENS_MAKE,
            ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_EXPOSURE_BIAS_VALUE
        )

        val PRESERVED_EXIF_TAGS = TECHNICAL_ONLY_EXIF_TAGS + arrayOf(
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_ARTIST,
            ExifInterface.TAG_COPYRIGHT
        )
    }
}
