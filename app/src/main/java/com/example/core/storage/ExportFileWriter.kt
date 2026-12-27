package com.example.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteConstraintException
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
import com.example.core.imaging.ExportNamingConfig
import com.example.core.imaging.ExportNamingEngine
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportSuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * 100% offline image encoder and atomic destination writer for MediaStore (`Pictures/<subfolder>`)
 * and Storage Access Framework (`CreateDocument`) URIs across API 26–35+.
 *
 * Uses `IS_PENDING = 1 -> 0` on API 29+ with automatic row deletion on cancellation/error and
 * collision-safe file naming so exports never overwrite existing files or leave ghost entries.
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
        startTimeMillis: Long,
        sourceDisplayName: String? = null,
        namingSequence: Int = options.namingConfig.sequenceStart,
        namingTimestampMillis: Long = startTimeMillis
    ): AppResult<ExportSuccessResult> = withContext(dispatchers.io) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext AppResult.Error(
                message = "Direct Gallery export requires Android 10+. Use Save As… to save anywhere on Android 8–9.",
                reason = ErrorReason.PERMISSION_DENIED
            )
        }

        val cleanOpts = options.sanitized()
        val cleanNaming = cleanOpts.namingConfig.sanitized()
        val relativePath = "${Environment.DIRECTORY_PICTURES}/${cleanNaming.outputSubfolder}"
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        var insertedUri: Uri? = null
        var tempFile: File? = null
        try {
            coroutineContext.ensureActive()
            val existingNamesLower = queryExistingMediaStoreNames(relativePath)
            val presetTag = ExportPresetProfile.fromStoredId(cleanOpts.activePresetId)?.shortLabel
                ?: ExportPresetProfile.matchBuiltIn(cleanOpts)?.shortLabel

            var targetName = if (!sourceDisplayName.isNullOrBlank()) {
                ExportNamingEngine.resolveCollisionSafeFileName(
                    sourceDisplayName = sourceDisplayName,
                    config = cleanNaming,
                    format = cleanOpts.format,
                    existingNamesLower = existingNamesLower,
                    presetShortTag = presetTag,
                    itemSequence = namingSequence,
                    timestampMillis = namingTimestampMillis
                )
            } else {
                deduplicateProvidedFileName(fileName, cleanOpts.format, existingNamesLower)
            }

            tempFile = encodeBitmapToTempFile(bitmap, sourceUri, cleanOpts)
            val fileSize = tempFile.length()

            coroutineContext.ensureActive()
            for (attempt in 0..4) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, targetName)
                    put(MediaStore.Images.Media.MIME_TYPE, cleanOpts.format.mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                    put(MediaStore.Images.Media.WIDTH, bitmap.width)
                    put(MediaStore.Images.Media.HEIGHT, bitmap.height)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val candidateUri = try {
                    resolver.insert(collection, values)
                } catch (_: SQLiteConstraintException) {
                    null
                }
                if (candidateUri != null) {
                    insertedUri = candidateUri
                    break
                }
                existingNamesLower += targetName.lowercase(Locale.US)
                targetName = if (!sourceDisplayName.isNullOrBlank()) {
                    ExportNamingEngine.resolveCollisionSafeFileName(
                        sourceDisplayName = sourceDisplayName,
                        config = cleanNaming,
                        format = cleanOpts.format,
                        existingNamesLower = existingNamesLower,
                        presetShortTag = presetTag,
                        itemSequence = namingSequence,
                        timestampMillis = namingTimestampMillis
                    )
                } else {
                    deduplicateProvidedFileName(fileName, cleanOpts.format, existingNamesLower)
                }
            }
            val finalUri = insertedUri
                ?: return@withContext AppResult.Error(
                    message = "Unable to create Gallery media entry.",
                    reason = ErrorReason.IO_FAILURE
                )

            resolver.openOutputStream(finalUri)?.use { out ->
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
            val updatedRows = resolver.update(finalUri, finalizeValues, null, null)
            if (updatedRows <= 0) {
                throw IllegalStateException("Failed to finalize Gallery media entry.")
            }

            val durationMs = (System.currentTimeMillis() - startTimeMillis).coerceAtLeast(1L)
            AppResult.Success(
                ExportSuccessResult(
                    uriString = finalUri.toString(),
                    displayName = targetName,
                    format = cleanOpts.format,
                    outputWidth = bitmap.width,
                    outputHeight = bitmap.height,
                    fileSizeBytes = fileSize,
                    colorProfile = cleanOpts.colorProfile,
                    durationMs = durationMs,
                    destinationMode = ExportDestinationMode.MEDIA_STORE_GALLERY,
                    outputSubfolder = cleanNaming.outputSubfolder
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
            resolver.openOutputStream(destinationUri, "wt")?.use { out ->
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
                    destinationMode = ExportDestinationMode.SAF_DOCUMENT,
                    outputSubfolder = "SAF Document"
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

    suspend fun writePreEncodedTempFileToMediaStore(
        tempFile: File,
        outputWidth: Int,
        outputHeight: Int,
        fileName: String,
        options: ExportOptions,
        startTimeMillis: Long,
        sourceDisplayName: String? = null,
        namingSequence: Int = options.namingConfig.sequenceStart,
        namingTimestampMillis: Long = startTimeMillis
    ): AppResult<ExportSuccessResult> = withContext(dispatchers.io) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching { tempFile.delete() }
            return@withContext AppResult.Error(
                message = "Direct Gallery export requires Android 10+. Use Save As… to save anywhere on Android 8–9.",
                reason = ErrorReason.PERMISSION_DENIED
            )
        }
        val cleanOpts = options.sanitized()
        val cleanNaming = cleanOpts.namingConfig.sanitized()
        val relativePath = "${Environment.DIRECTORY_PICTURES}/${cleanNaming.outputSubfolder}"
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        var insertedUri: Uri? = null
        try {
            coroutineContext.ensureActive()
            val existingNamesLower = queryExistingMediaStoreNames(relativePath)
            val presetTag = ExportPresetProfile.fromStoredId(cleanOpts.activePresetId)?.shortLabel
                ?: ExportPresetProfile.matchBuiltIn(cleanOpts)?.shortLabel
            var targetName = if (!sourceDisplayName.isNullOrBlank()) {
                ExportNamingEngine.resolveCollisionSafeFileName(
                    sourceDisplayName = sourceDisplayName,
                    config = cleanNaming,
                    format = cleanOpts.format,
                    existingNamesLower = existingNamesLower,
                    presetShortTag = presetTag,
                    itemSequence = namingSequence,
                    timestampMillis = namingTimestampMillis
                )
            } else {
                deduplicateProvidedFileName(fileName, cleanOpts.format, existingNamesLower)
            }
            val fileSize = tempFile.length()

            for (attempt in 0..4) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, targetName)
                    put(MediaStore.Images.Media.MIME_TYPE, cleanOpts.format.mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                    put(MediaStore.Images.Media.WIDTH, outputWidth)
                    put(MediaStore.Images.Media.HEIGHT, outputHeight)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val candidateUri = try {
                    resolver.insert(collection, values)
                } catch (_: SQLiteConstraintException) {
                    null
                }
                if (candidateUri != null) {
                    insertedUri = candidateUri
                    break
                }
                existingNamesLower += targetName.lowercase(Locale.US)
                targetName = if (!sourceDisplayName.isNullOrBlank()) {
                    ExportNamingEngine.resolveCollisionSafeFileName(
                        sourceDisplayName = sourceDisplayName,
                        config = cleanNaming,
                        format = cleanOpts.format,
                        existingNamesLower = existingNamesLower,
                        presetShortTag = presetTag,
                        itemSequence = namingSequence,
                        timestampMillis = namingTimestampMillis
                    )
                } else {
                    deduplicateProvidedFileName(fileName, cleanOpts.format, existingNamesLower)
                }
            }
            val finalUri = insertedUri
                ?: return@withContext AppResult.Error(
                    message = "Unable to create Gallery media entry.",
                    reason = ErrorReason.IO_FAILURE
                )

            resolver.openOutputStream(finalUri)?.use { out ->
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
            val updatedRows = resolver.update(
                finalUri,
                ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                null,
                null
            )
            if (updatedRows <= 0) {
                throw IllegalStateException("Failed to finalize Gallery media entry.")
            }

            val durationMs = (System.currentTimeMillis() - startTimeMillis).coerceAtLeast(1L)
            AppResult.Success(
                ExportSuccessResult(
                    uriString = finalUri.toString(),
                    displayName = targetName,
                    format = cleanOpts.format,
                    outputWidth = outputWidth,
                    outputHeight = outputHeight,
                    fileSizeBytes = fileSize,
                    colorProfile = cleanOpts.colorProfile,
                    durationMs = durationMs,
                    destinationMode = ExportDestinationMode.MEDIA_STORE_GALLERY,
                    outputSubfolder = cleanNaming.outputSubfolder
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
            runCatching { tempFile.delete() }
        }
    }

    suspend fun writePreEncodedTempFileToSafUri(
        tempFile: File,
        outputWidth: Int,
        outputHeight: Int,
        destinationUri: Uri,
        options: ExportOptions,
        startTimeMillis: Long
    ): AppResult<ExportSuccessResult> = withContext(dispatchers.io) {
        val cleanOpts = options.sanitized()
        val resolver = context.contentResolver
        try {
            coroutineContext.ensureActive()
            val fileSize = tempFile.length()
            resolver.openOutputStream(destinationUri, "wt")?.use { out ->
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
                    outputWidth = outputWidth,
                    outputHeight = outputHeight,
                    fileSizeBytes = fileSize,
                    colorProfile = cleanOpts.colorProfile,
                    durationMs = durationMs,
                    destinationMode = ExportDestinationMode.SAF_DOCUMENT,
                    outputSubfolder = "SAF Document"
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
            runCatching { tempFile.delete() }
        }
    }

    private fun encodeBitmapToTempFile(
        bitmap: Bitmap,
        sourceUri: Uri,
        options: ExportOptions
    ): File {
        val tempFile = File.createTempFile("pixeledge_exp_", ".${options.format.extension}", context.cacheDir)
        try {
            if (options.format == ExportFormat.HEIC) {
                val mode = options.effectiveMetadataMode
                val exifPayload = if (mode != com.example.core.imaging.ExportMetadataMode.STRIP_ALL) {
                    buildSanitizedExifPayloadForHeic(
                        sourceUri = sourceUri,
                        outputWidth = bitmap.width,
                        outputHeight = bitmap.height,
                        metadataMode = mode
                    )
                } else {
                    null
                }
                com.example.core.imaging.HeicEncoder.encodeBitmapToFile(
                    bitmap = bitmap,
                    outputFile = tempFile,
                    quality = options.quality,
                    exifPayload = exifPayload
                )
                return tempFile
            }

            val compressFormat = resolveCompressFormat(options.format)
            val chosenQuality = if (options.format.supportsQuality && options.targetFileSizeKb > 0) {
                val targetBytes = options.targetFileSizeKb.toLong() * 1024L
                val baos = java.io.ByteArrayOutputStream(64 * 1024)
                val solved = com.example.core.imaging.TargetFileSizeSolver.solveQuality(
                    targetBytes = targetBytes,
                    minQuality = com.example.core.imaging.TargetFileSizeSolver.MIN_FLOOR_QUALITY,
                    maxQuality = options.quality.coerceIn(com.example.core.imaging.TargetFileSizeSolver.MIN_FLOOR_QUALITY, 100)
                ) { q ->
                    baos.reset()
                    bitmap.compress(compressFormat, q, baos)
                    baos.size().toLong()
                }
                solved.quality
            } else if (options.format.supportsQuality) {
                options.quality
            } else {
                100
            }

            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos, IO_BUFFER_BYTES).use { bos ->
                    val ok = bitmap.compress(compressFormat, chosenQuality, bos)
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

            // Embed ICC profile AFTER ExifInterface.saveAttributes() so headers are never dropped/reordered.
            com.example.core.imaging.IccEmbedder.embedInFile(
                file = tempFile,
                format = options.format,
                colorTarget = options.colorProfile.displayColorTarget,
                includePngCicp = true
            )
            return tempFile
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            throw t
        }
    }

    private fun buildSanitizedExifPayloadForHeic(
        sourceUri: Uri,
        outputWidth: Int,
        outputHeight: Int,
        metadataMode: com.example.core.imaging.ExportMetadataMode
    ): ByteArray? = runCatching {
        val dummyJpeg = File.createTempFile("pixeledge_heic_exif_", ".jpg", context.cacheDir)
        var tiny: Bitmap? = null
        try {
            tiny = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            FileOutputStream(dummyJpeg).use { out ->
                tiny.compress(Bitmap.CompressFormat.JPEG, 50, out)
            }
            applySanitizedExifMetadata(
                sourceUri = sourceUri,
                destFile = dummyJpeg,
                outputWidth = outputWidth,
                outputHeight = outputHeight,
                metadataMode = metadataMode
            )
            com.example.core.imaging.HeicEncoder.extractJpegApp1ExifPayload(dummyJpeg.readBytes())
        } finally {
            runCatching { tiny?.recycle() }
            runCatching { dummyJpeg.delete() }
        }
    }.getOrNull()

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
        ExportFormat.TIFF_16 -> throw IllegalStateException("TIFF_16 uses streaming Tiff16Writer, not Bitmap.compress")
        ExportFormat.HEIC -> throw IllegalStateException("HEIC uses HeifWriter via HeicEncoder, not Bitmap.compress")
        ExportFormat.ULTRA_HDR_JPEG -> throw IllegalStateException("ULTRA_HDR_JPEG uses UltraHdrGainMapEngine, never plain JPEG compress")
    }

    private fun queryExistingMediaStoreNames(relativePath: String): MutableSet<String> {
        val result = linkedSetOf<String>()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return result
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH
        )
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("$relativePath%")
        runCatching {
            context.contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val pathIdx = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                while (cursor.moveToNext()) {
                    val rowPath = if (pathIdx >= 0) cursor.getString(pathIdx)?.trimEnd('/') else null
                    if (rowPath.equals(relativePath, ignoreCase = true) && nameIdx >= 0) {
                        cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name ->
                            result += name.lowercase(Locale.US)
                        }
                    }
                }
            }
        }
        return result
    }

    private fun deduplicateProvidedFileName(
        fileName: String,
        format: ExportFormat,
        existingNamesLower: MutableSet<String>
    ): String {
        val cleanStem = ExportNamingEngine.sanitizeFileStem(fileName, fallback = "PixelEdge_Photo", maxLength = 80)
        val ext = format.extension
        val initial = "$cleanStem.$ext"
        if (initial.lowercase(Locale.US) !in existingNamesLower) {
            existingNamesLower += initial.lowercase(Locale.US)
            return initial
        }
        var counter = 2
        while (counter < 10_000) {
            val candidate = "${cleanStem}_$counter.$ext"
            val key = candidate.lowercase(Locale.US)
            if (key !in existingNamesLower) {
                existingNamesLower += key
                return candidate
            }
            counter++
        }
        val fallback = "${cleanStem}_${System.currentTimeMillis()}.$ext"
        existingNamesLower += fallback.lowercase(Locale.US)
        return fallback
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
