package com.example.core.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.common.UriFileHelper
import com.example.domain.model.ImageFormat
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

class FullResImageDecoder(
    private val context: Context,
    private val dispatchers: DispatcherProvider
) : ImageDecoderContract {

    override suspend fun decodePreview(
        uri: Uri,
        maxTextureDimension: Int,
        lowMemoryMode: Boolean
    ): AppResult<DecodedPreviewImage> = withContext(dispatchers.io) {
        val validated = when (val result = UriFileHelper.validateImageUri(context, uri)) {
            is AppResult.Success -> result.data
            is AppResult.Error -> return@withContext result
            AppResult.Loading -> return@withContext AppResult.Loading
        }

        val safeMaxDim = if (lowMemoryMode) {
            minOf(maxTextureDimension, 2048)
        } else {
            minOf(maxTextureDimension, 4096)
        }.coerceAtLeast(1024)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                decodeWithImageDecoder(uri, validated.format, safeMaxDim)
            } else {
                decodeWithBitmapFactory(uri, validated.format, safeMaxDim)
            }
        } catch (se: SecurityException) {
            AppResult.Error(
                message = "Permission to access this photo was revoked.",
                cause = se,
                reason = ErrorReason.PERMISSION_DENIED
            )
        } catch (oom: OutOfMemoryError) {
            AppResult.Error(
                message = "Image exceeds available preview memory.",
                cause = oom,
                reason = ErrorReason.IO_FAILURE
            )
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Could not decode image: ${t.localizedMessage ?: "corrupted or unsupported file"}",
                cause = t,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
    }

    private fun decodeWithImageDecoder(
        uri: Uri,
        format: ImageFormat,
        safeMaxDim: Int
    ): AppResult<DecodedPreviewImage> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return decodeWithBitmapFactory(uri, format, safeMaxDim)
        }

        val source = ImageDecoder.createSource(context.contentResolver, uri)
        var origWidth = 0
        var origHeight = 0
        var isSubsampled = false
        var detectedColorSpace: ColorSpace? = null

        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            origWidth = info.size.width
            origHeight = info.size.height
            detectedColorSpace = info.colorSpace
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false

            val maxSide = max(origWidth, origHeight)
            if (maxSide > safeMaxDim && maxSide > 0) {
                val scale = safeMaxDim.toFloat() / maxSide.toFloat()
                val targetW = (origWidth * scale).roundToInt().coerceAtLeast(1)
                val targetH = (origHeight * scale).roundToInt().coerceAtLeast(1)
                decoder.setTargetSize(targetW, targetH)
                isSubsampled = true
            }
        }

        val cs = bitmap.colorSpace ?: detectedColorSpace
        val descriptor = ImageMetadataDescriptor(
            width = origWidth.takeIf { it > 0 } ?: bitmap.width,
            height = origHeight.takeIf { it > 0 } ?: bitmap.height,
            format = format,
            bitDepth = resolveBitDepth(format, bitmap.config),
            colorSpace = describeColorSpace(cs),
            decodedWidth = bitmap.width,
            decodedHeight = bitmap.height,
            isSubsampledForPreview = isSubsampled
        )
        return AppResult.Success(DecodedPreviewImage(bitmap = bitmap, descriptor = descriptor))
    }

    private fun decodeWithBitmapFactory(
        uri: Uri,
        format: ImageFormat,
        safeMaxDim: Int
    ): AppResult<DecodedPreviewImage> {
        val resolver = context.contentResolver
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        } ?: return AppResult.Error(
            message = "Unable to open image stream.",
            reason = ErrorReason.FILE_NOT_FOUND
        )

        val origW = boundsOpts.outWidth
        val origH = boundsOpts.outHeight
        if (origW <= 0 || origH <= 0) {
            return AppResult.Error(
                message = "Image file is corrupted or unreadable.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        val sampleSize = calculateInSampleSize(origW, origH, safeMaxDim)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val rawBitmap = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return AppResult.Error(
            message = "Failed to decode image pixels.",
            reason = ErrorReason.CORRUPTED_IMAGE
        )

        val orientedBitmap = applyExifOrientation(uri, rawBitmap)
        val descriptor = ImageMetadataDescriptor(
            width = origW,
            height = origH,
            format = format,
            bitDepth = resolveBitDepth(format, orientedBitmap.config),
            colorSpace = describeColorSpace(orientedBitmap.colorSpace),
            decodedWidth = orientedBitmap.width,
            decodedHeight = orientedBitmap.height,
            isSubsampledForPreview = sampleSize > 1
        )
        return AppResult.Success(DecodedPreviewImage(bitmap = orientedBitmap, descriptor = descriptor))
    }

    private fun applyExifOrientation(uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
            else -> return bitmap
        }

        return runCatching {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        }.getOrDefault(bitmap)
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sample = 1
        var halfW = width
        var halfH = height
        while (max(halfW, halfH) > maxDim) {
            sample *= 2
            halfW /= 2
            halfH /= 2
        }
        return sample
    }

    private fun resolveBitDepth(format: ImageFormat, config: Bitmap.Config?): BitDepth {
        if (config == Bitmap.Config.RGBA_F16) return BitDepth.BIT_16_FLOAT
        return when {
            format == ImageFormat.DNG -> BitDepth.BIT_14
            format.isRaw -> BitDepth.BIT_14
            format == ImageFormat.HEIC -> BitDepth.BIT_10
            else -> BitDepth.BIT_8
        }
    }

    private fun describeColorSpace(colorSpace: ColorSpace?): ColorSpaceDescriptor {
        if (colorSpace == null) {
            return ColorSpaceDescriptor(
                name = "sRGB",
                isWideGamut = false,
                transferFunction = "sRGB IEC 61966-2.1"
            )
        }
        val transfer = when (colorSpace.id) {
            ColorSpace.Named.DISPLAY_P3.ordinal -> "Display P3 Gamma"
            ColorSpace.Named.BT2020.ordinal -> "Rec.2020"
            ColorSpace.Named.LINEAR_SRGB.ordinal -> "Linear"
            ColorSpace.Named.PRO_PHOTO_RGB.ordinal -> "ProPhoto Gamma"
            ColorSpace.Named.ADOBE_RGB.ordinal -> "Adobe RGB 2.2"
            else -> "Standard sRGB"
        }
        return ColorSpaceDescriptor(
            name = colorSpace.name,
            isWideGamut = colorSpace.isWideGamut,
            transferFunction = transfer
        )
    }
}
