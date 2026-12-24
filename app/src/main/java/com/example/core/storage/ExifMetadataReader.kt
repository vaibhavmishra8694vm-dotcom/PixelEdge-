package com.example.core.storage

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.UriFileHelper
import com.example.core.imaging.raw.LibRawDecoder
import com.example.core.imaging.raw.RawCameraInfo
import com.example.core.imaging.raw.RawNativeAvailability
import com.example.domain.model.ExifSummary
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class ExifMetadataReader(
    private val context: Context,
    private val dispatchers: DispatcherProvider
) {

    suspend fun readExif(photo: PhotoAsset): AppResult<ExifSummary> = withContext(dispatchers.io) {
        val uri = Uri.parse(photo.uriString)
        readExifForUri(
            uri = uri,
            fallbackWidth = photo.width,
            fallbackHeight = photo.height,
            fallbackSizeBytes = photo.sizeBytes,
            fallbackFormat = photo.format,
            fallbackDateSeconds = photo.dateModifiedSeconds,
            fallbackPath = buildDisplayPath(photo.relativePath, photo.displayName)
        )
    }

    suspend fun readExifForUri(
        uri: Uri,
        fallbackWidth: Int = 0,
        fallbackHeight: Int = 0,
        fallbackSizeBytes: Long = 0L,
        fallbackFormat: ImageFormat = ImageFormat.UNKNOWN,
        fallbackDateSeconds: Long = 0L,
        fallbackPath: String? = null
    ): AppResult<ExifSummary> = withContext(dispatchers.io) {
        val validated = when (val result = UriFileHelper.validateImageUri(context, uri)) {
            is AppResult.Success -> result.data
            is AppResult.Error -> return@withContext result
            AppResult.Loading -> return@withContext AppResult.Loading
        }

        val exif = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream)
            }
        }.getOrNull()

        var width = exif?.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0) ?: 0
        var height = exif?.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0) ?: 0
        if (width <= 0 || height <= 0) {
            width = fallbackWidth
            height = fallbackHeight
        }
        if (width <= 0 || height <= 0) {
            val bounds = readBoundsFallback(uri)
            width = bounds.first
            height = bounds.second
        }

        val orientation = exif?.rotationDegrees ?: 0
        val orientedWidth = if (orientation == 90 || orientation == 270) height else width
        val orientedHeight = if (orientation == 90 || orientation == 270) width else height

        val format = if (fallbackFormat != ImageFormat.UNKNOWN) fallbackFormat else validated.format
        val isNonDngRaw = format.isRaw && format != ImageFormat.DNG
        val rawProbeResult = if (isNonDngRaw && RawNativeAvailability.isAvailable) {
            val ext = validated.displayName.substringAfterLast('.', format.name.lowercase()).lowercase()
            val libRaw = LibRawDecoder(cacheRootDir = context.cacheDir)
            libRaw.withTempRawFile(
                extension = ext,
                openStream = { context.contentResolver.openInputStream(uri) }
            ) { tmpFile ->
                libRaw.probeMetadataFromFile(tmpFile.absolutePath)
            }
        } else {
            null
        }
        val rawInfo: RawCameraInfo? = (rawProbeResult as? AppResult.Success)?.data

        val colorSpaceName = resolveColorSpaceTag(exif, format, rawInfo)
        val make = rawInfo?.make
            ?: exif?.getAttribute(ExifInterface.TAG_MAKE)?.trim()?.takeIf { it.isNotEmpty() }
        val model = rawInfo?.model
            ?: exif?.getAttribute(ExifInterface.TAG_MODEL)?.trim()?.takeIf { it.isNotEmpty() }
        val lens = rawInfo?.lens
            ?: exif?.getAttribute(ExifInterface.TAG_LENS_MODEL)?.trim()?.takeIf { it.isNotEmpty() }
        val isoVal = rawInfo?.iso?.toString()
            ?: exif?.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
            ?: exif?.getAttribute(ExifInterface.TAG_ISO_SPEED)
        val shutter = rawInfo?.shutterSeconds?.let { formatExposureTime(it.toDouble()) }
            ?: formatExposureTime(exif?.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, -1.0))
        val aperture = rawInfo?.apertureFNumber?.let { formatAperture(it.toDouble()) }
            ?: formatAperture(exif?.getAttributeDouble(ExifInterface.TAG_F_NUMBER, -1.0))
        val focal = rawInfo?.focalLengthMm?.let { formatFocalLength(it.toDouble()) }
            ?: formatFocalLength(exif?.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, -1.0))
        val dateTaken = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif?.getAttribute(ExifInterface.TAG_DATETIME)
            ?: formatEpochSeconds(fallbackDateSeconds)

        val bitDepthLabel = when {
            rawInfo != null && rawInfo.realBitDepth > 0 -> "${rawInfo.realBitDepth}-bit RAW"
            format.isRaw && format != ImageFormat.DNG -> "8-bit preview"
            else -> null
        }
        val rawPipelineLabel = when {
            format == ImageFormat.DNG -> "RAW (DNG pure-Kotlin 16F)"
            isNonDngRaw && rawInfo != null -> {
                val kind = if (rawInfo.isXTrans) "X-Trans" else "RAW"
                "RAW (${rawInfo.engineLabel ?: "LibRaw ${RawNativeAvailability.LIBRAW_VERSION_PINNED}"} • $kind)"
            }
            isNonDngRaw -> "Preview fallback (LibRaw unavailable)"
            else -> null
        }

        AppResult.Success(
            ExifSummary(
                width = orientedWidth.coerceAtLeast(0),
                height = orientedHeight.coerceAtLeast(0),
                sizeBytes = validated.sizeBytes.takeIf { it > 0L } ?: fallbackSizeBytes,
                format = format,
                colorSpaceName = colorSpaceName,
                cameraMake = make,
                cameraModel = model,
                iso = isoVal?.let { "ISO $it" },
                shutterSpeed = shutter,
                aperture = aperture,
                focalLength = focal,
                dateTimeOriginal = dateTaken,
                filePath = fallbackPath ?: uri.path ?: uri.toString(),
                orientationDegrees = orientation,
                lensModel = lens,
                bitDepthLabel = bitDepthLabel,
                rawPipelineLabel = rawPipelineLabel
            )
        )
    }

    private fun readBoundsFallback(uri: Uri): Pair<Int, Int> {
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
            opts.outWidth.coerceAtLeast(0) to opts.outHeight.coerceAtLeast(0)
        }.getOrDefault(0 to 0)
    }

    private fun resolveColorSpaceTag(
        exif: ExifInterface?,
        format: ImageFormat,
        rawInfo: RawCameraInfo? = null
    ): String? {
        if (format == ImageFormat.DNG) return "Linear DNG RAW (pure-Kotlin 16F)"
        if (format.isRaw) {
            return if (rawInfo != null) {
                val kind = if (rawInfo.isXTrans) "X-Trans linear" else "Linear RAW"
                "$kind (${rawInfo.engineLabel ?: "LibRaw ${RawNativeAvailability.LIBRAW_VERSION_PINNED}"})"
            } else {
                "Embedded Preview Fallback (LibRaw unavailable)"
            }
        }
        val csTag = exif?.getAttributeInt(ExifInterface.TAG_COLOR_SPACE, -1) ?: -1
        return when (csTag) {
            ExifInterface.COLOR_SPACE_S_RGB -> "sRGB IEC61966-2.1"
            ExifInterface.COLOR_SPACE_UNCALIBRATED -> "Wide Gamut / Uncalibrated (Display P3 / Adobe RGB)"
            else -> if (format == ImageFormat.HEIC) "Display P3 / HEIF" else null
        }
    }

    private fun formatExposureTime(seconds: Double?): String? {
        if (seconds == null || seconds <= 0.0) return null
        return if (seconds < 1.0) {
            val denom = (1.0 / seconds).roundToInt().coerceAtLeast(1)
            "1/${denom}s"
        } else {
            String.format(Locale.US, "%.1fs", seconds)
        }
    }

    private fun formatAperture(fNumber: Double?): String? {
        if (fNumber == null || fNumber <= 0.0) return null
        return String.format(Locale.US, "f/%.1f", fNumber)
    }

    private fun formatFocalLength(focalMm: Double?): String? {
        if (focalMm == null || focalMm <= 0.0) return null
        return if (focalMm % 1.0 == 0.0) {
            "${focalMm.toInt()} mm"
        } else {
            String.format(Locale.US, "%.1f mm", focalMm)
        }
    }

    private fun formatEpochSeconds(seconds: Long): String? {
        if (seconds <= 0L) return null
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return fmt.format(Date(seconds * 1000L))
    }

    private fun buildDisplayPath(relativePath: String?, displayName: String): String {
        val cleanRel = relativePath?.trim()?.trimEnd('/')
        return if (cleanRel.isNullOrEmpty()) {
            displayName
        } else if (cleanRel.endsWith(displayName)) {
            cleanRel
        } else {
            "$cleanRel/$displayName"
        }
    }
}
