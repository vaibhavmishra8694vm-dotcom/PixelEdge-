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
import com.example.core.gpu.MemoryPressureTier
import com.example.core.imaging.raw.DngMetadata
import com.example.core.imaging.raw.DngRawDecoder
import com.example.core.imaging.raw.FileChannelRandomAccessReader
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.LibRawDecodedOutput
import com.example.core.imaging.raw.LibRawDecoder
import com.example.core.imaging.raw.LinearRgba16FBuffer
import com.example.core.imaging.raw.RawCameraInfo
import com.example.core.imaging.raw.RawColorMath
import com.example.core.imaging.raw.RawDecodePath
import com.example.core.imaging.raw.RawDecodeProgress
import com.example.core.imaging.raw.RawNativeAvailability
import com.example.domain.model.ImageFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.FileInputStream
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
    ): AppResult<DecodedPreviewImage> = decodePreview(
        uri = uri,
        maxTextureDimension = maxTextureDimension,
        lowMemoryMode = lowMemoryMode,
        onRawProgress = null
    )

    override suspend fun decodePreview(
        uri: Uri,
        maxTextureDimension: Int,
        lowMemoryMode: Boolean,
        onRawProgress: ((RawDecodeProgress) -> Unit)?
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
            var rawFallbackReason: String? = null
            var rawPath = RawDecodePath.STANDARD

            if (validated.format == ImageFormat.DNG) {
                onRawProgress?.invoke(RawDecodeProgress(0.05f, "Inspecting DNG metadata…"))
                val rawAttempt = tryDecodeDngLinearProxy(uri, safeMaxDim, onRawProgress)
                when (rawAttempt) {
                    is AppResult.Success -> return@withContext rawAttempt
                    is AppResult.Error -> {
                        rawPath = RawDecodePath.PREVIEW_FALLBACK
                        rawFallbackReason = rawAttempt.message
                        onRawProgress?.invoke(RawDecodeProgress(0.85f, "Using embedded RAW preview…"))
                    }
                    AppResult.Loading -> Unit
                }
            } else if (validated.format.isRaw) {
                if (RawNativeAvailability.isAvailable) {
                    onRawProgress?.invoke(RawDecodeProgress(0.05f, "Inspecting ${validated.format.displayLabel} with LibRaw…"))
                    val libRawAttempt = tryDecodeLibRawProxy(
                        uri = uri,
                        format = validated.format,
                        displayName = validated.displayName,
                        safeMaxDim = safeMaxDim,
                        lowMemoryMode = lowMemoryMode,
                        onRawProgress = onRawProgress
                    )
                    when (libRawAttempt) {
                        is AppResult.Success -> return@withContext libRawAttempt
                        is AppResult.Error -> {
                            rawPath = RawDecodePath.PREVIEW_FALLBACK
                            rawFallbackReason = libRawAttempt.message
                            onRawProgress?.invoke(RawDecodeProgress(0.85f, "Using embedded RAW preview…"))
                        }
                        AppResult.Loading -> Unit
                    }
                } else {
                    rawPath = RawDecodePath.PREVIEW_FALLBACK
                    rawFallbackReason = "${validated.format.displayLabel} uses embedded preview fallback (${RawNativeAvailability.unavailableReason ?: "LibRaw not included in this build"})."
                }
            }

            val fallbackRes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                decodeWithImageDecoder(uri, validated.format, safeMaxDim, rawPath, rawFallbackReason)
            } else {
                decodeWithBitmapFactory(uri, validated.format, safeMaxDim, rawPath, rawFallbackReason)
            }
            fallbackRes
        } catch (ce: CancellationException) {
            throw ce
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

    private suspend fun tryDecodeDngLinearProxy(
        uri: Uri,
        safeMaxDim: Int,
        onRawProgress: ((RawDecodeProgress) -> Unit)?
    ): AppResult<DecodedPreviewImage> {
        val pfd = try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (t: Throwable) {
            return AppResult.Error(
                message = "Could not open DNG descriptor: ${t.localizedMessage ?: "I/O error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        } ?: return AppResult.Error(
            message = "DNG file descriptor unavailable.",
            reason = ErrorReason.FILE_NOT_FOUND
        )

        val fis = FileInputStream(pfd.fileDescriptor)
        return FileChannelRandomAccessReader(fis.channel, owner = pfd).use { reader ->
            val parsedMeta = when (val parsed = com.example.core.imaging.raw.DngIfdParser.parse(reader)) {
                is AppResult.Success -> parsed.data
                is AppResult.Error -> return@use parsed
                AppResult.Loading -> return@use AppResult.Loading
            }
            val proxyDim = safeMaxDim.coerceIn(1024, 2048)
            val target = ColorSpaceManager.detectDisplayTarget(context)

            val decodePath: RawDecodePath
            val bitDepth: BitDepth

            val linear16F: LinearRgba16FBuffer = if (parsedMeta.isLinearDng) {
                val decoded = com.example.core.imaging.raw.DngLinearRawDecoder(
                    reader = reader,
                    metadata = parsedMeta,
                    cacheRootDir = context.cacheDir
                ).use { linearDecoder ->
                    if (!parsedMeta.isRandomAccessFriendly) {
                        val cacheRes = linearDecoder.ensureMmapCacheIfNeeded { prog ->
                            onRawProgress?.invoke(
                                RawDecodeProgress(
                                    fraction = (0.06f + prog.fraction * 0.44f).coerceIn(0f, 0.50f),
                                    stageLabel = prog.stageLabel
                                )
                            )
                        }
                        if (cacheRes is AppResult.Error) return@use cacheRes
                    }
                    val startFrac = if (parsedMeta.isRandomAccessFriendly) 0.08f else 0.52f
                    val spanFrac = 0.88f - startFrac
                    linearDecoder.decodeSubsampledLinearProxy(
                        targetMaxDim = proxyDim,
                        target = ColorSpaceManager.RAW_WORKING_TARGET,
                        applyCameraToneCurve = false,
                        onProgress = { prog ->
                            onRawProgress?.invoke(
                                RawDecodeProgress(
                                    fraction = (startFrac + prog.fraction * spanFrac).coerceIn(0f, 0.90f),
                                    stageLabel = prog.stageLabel
                                )
                            )
                        }
                    )
                }
                decodePath = RawDecodePath.RAW_LINEAR_CAMERA
                bitDepth = if (parsedMeta.isLossyDng) {
                    BitDepth.BIT_8
                } else {
                    BitDepth.fromRawBits(parsedMeta.bitsPerSample)
                }
                when (decoded) {
                    is AppResult.Success -> decoded.data
                    is AppResult.Error -> return@use decoded
                    AppResult.Loading -> return@use AppResult.Loading
                }
            } else {
                val decoder = DngRawDecoder(reader, parsedMeta)
                val bayerRes = decoder.decodeSubsampledBayerProxy(
                    targetMaxDim = proxyDim,
                    onProgress = { prog ->
                        onRawProgress?.invoke(
                            RawDecodeProgress(
                                fraction = (0.08f + prog.fraction * 0.72f).coerceIn(0f, 0.85f),
                                stageLabel = prog.stageLabel
                            )
                        )
                    }
                )
                val bayer = when (bayerRes) {
                    is AppResult.Success -> bayerRes.data
                    is AppResult.Error -> return@use bayerRes
                    AppResult.Loading -> return@use AppResult.Loading
                }

                onRawProgress?.invoke(RawDecodeProgress(0.86f, "Demosaicing 16-bit linear RAW…"))
                val devParams = RawColorMath.buildDevelopParams(parsedMeta, ColorSpaceManager.RAW_WORKING_TARGET)
                decodePath = RawDecodePath.RAW_LINEAR
                bitDepth = BitDepth.fromRawBits(parsedMeta.bitsPerSample)
                RawColorMath.demosaicToLinearRgba16F(
                    region = bayer,
                    params = devParams,
                    orientation = parsedMeta.orientation,
                    useMalvarHeCutler = true
                )
            }

            onRawProgress?.invoke(RawDecodeProgress(0.96f, "Preparing studio preview…"))
            val previewBitmap = buildPreviewBitmapFromLinear16F(linear16F, maxDim = 1024)
            val descriptor = ImageMetadataDescriptor(
                width = parsedMeta.orientedCropWidth,
                height = parsedMeta.orientedCropHeight,
                format = ImageFormat.DNG,
                bitDepth = bitDepth,
                colorSpace = ColorSpaceDescriptor(
                    name = if (target == DisplayColorTarget.DISPLAY_P3_WIDE) "Linear RAW → Display P3" else "Linear RAW → sRGB",
                    isWideGamut = true,
                    transferFunction = if (parsedMeta.isLossyDng) "8-bit lossy DNG → FP16" else "Linear 16-bit FP16"
                ),
                decodedWidth = linear16F.width,
                decodedHeight = linear16F.height,
                isSubsampledForPreview = linear16F.width < parsedMeta.orientedCropWidth ||
                    linear16F.height < parsedMeta.orientedCropHeight,
                rawDecodePath = decodePath,
                rawFallbackReason = null,
                dngMetadata = parsedMeta,
                rawCameraInfo = readCameraExifInfo(uri)
            )
            AppResult.Success(
                DecodedPreviewImage(
                    bitmap = previewBitmap,
                    descriptor = descriptor,
                    linearRgba16F = linear16F
                )
            )
        }
    }

    private suspend fun tryDecodeLibRawProxy(
        uri: Uri,
        format: ImageFormat,
        displayName: String,
        safeMaxDim: Int,
        lowMemoryMode: Boolean,
        onRawProgress: ((RawDecodeProgress) -> Unit)?
    ): AppResult<DecodedPreviewImage> {
        val ext = displayName.substringAfterLast('.', format.name.lowercase()).lowercase()
        val proxyDim = safeMaxDim.coerceIn(1024, 2048)
        val memoryTier = if (lowMemoryMode) MemoryPressureTier.LOW_MEMORY else MemoryPressureTier.NONE
        val target = ColorSpaceManager.detectDisplayTarget(context)
        val libRawDecoder = LibRawDecoder(cacheRootDir = context.cacheDir)

        val decodedRes = libRawDecoder.withTempRawFile(
            extension = ext,
            openStream = { context.contentResolver.openInputStream(uri) }
        ) { tmpFile ->
            libRawDecoder.decodeFromFile(
                filePath = tmpFile.absolutePath,
                memoryTier = memoryTier,
                onProgress = onRawProgress
            )
        }
        val decoded = when (decodedRes) {
            is AppResult.Success -> decodedRes.data
            is AppResult.Error -> return decodedRes
            AppResult.Loading -> return AppResult.Loading
        }

        val decodePath: RawDecodePath
        val bitDepth: BitDepth
        val orientedFullW: Int
        val orientedFullH: Int
        val dngMetadata: DngMetadata?
        val linear16F: LinearRgba16FBuffer
        val colorSpaceName: String
        val transferLabel: String

        when (decoded) {
            is LibRawDecodedOutput.Bayer -> {
                val swaps = DngMetadata.swapsAxes(decoded.orientation)
                orientedFullW = if (swaps) decoded.region.height else decoded.region.width
                orientedFullH = if (swaps) decoded.region.width else decoded.region.height
                onRawProgress?.invoke(RawDecodeProgress(0.86f, "Demosaicing 16-bit Bayer RAW…"))
                val previewRegion = LibRawDecoder.subsampleBayerForPreview(decoded.region, proxyDim)
                val devParams = RawColorMath.buildDevelopParams(decoded.metadata, ColorSpaceManager.RAW_WORKING_TARGET)
                linear16F = RawColorMath.demosaicToLinearRgba16F(
                    region = previewRegion,
                    params = devParams,
                    orientation = decoded.orientation,
                    useMalvarHeCutler = true
                )
                decodePath = RawDecodePath.RAW_LINEAR
                bitDepth = BitDepth.fromRawBits(
                    decoded.cameraInfo.realBitDepth.takeIf { it > 0 } ?: decoded.metadata.bitsPerSample
                )
                dngMetadata = decoded.metadata
                colorSpaceName = if (target == DisplayColorTarget.DISPLAY_P3_WIDE) {
                    "LibRaw Bayer → Display P3"
                } else {
                    "LibRaw Bayer → sRGB"
                }
                transferLabel = "Linear ${bitDepth.label} (LibRaw)"
            }
            is LibRawDecodedOutput.LinearRgb16 -> {
                val swaps = DngMetadata.swapsAxes(decoded.orientation)
                orientedFullW = if (swaps) decoded.height else decoded.width
                orientedFullH = if (swaps) decoded.width else decoded.height
                onRawProgress?.invoke(RawDecodeProgress(0.88f, "Preparing 16-bit linear RAW buffer…"))
                linear16F = LibRawDecoder.linearRgb16ToRgba16F(
                    width = decoded.width,
                    height = decoded.height,
                    rgb16 = decoded.rgb16,
                    orientation = decoded.orientation,
                    targetMaxDim = proxyDim
                )
                decodePath = RawDecodePath.RAW_LINEAR_CAMERA
                bitDepth = BitDepth.fromRawBits(decoded.cameraInfo.realBitDepth.takeIf { it > 0 } ?: 14)
                dngMetadata = null
                val kind = if (decoded.cameraInfo.isXTrans) "X-Trans" else "RAW"
                colorSpaceName = if (target == DisplayColorTarget.DISPLAY_P3_WIDE) {
                    "LibRaw $kind → Display P3"
                } else {
                    "LibRaw $kind → sRGB"
                }
                transferLabel = "Linear 16-bit FP16 (LibRaw $kind)"
            }
        }

        onRawProgress?.invoke(RawDecodeProgress(0.96f, "Preparing studio preview…"))
        val previewBitmap = buildPreviewBitmapFromLinear16F(linear16F, maxDim = 1024)
        val descriptor = ImageMetadataDescriptor(
            width = orientedFullW.coerceAtLeast(1),
            height = orientedFullH.coerceAtLeast(1),
            format = format,
            bitDepth = bitDepth,
            colorSpace = ColorSpaceDescriptor(
                name = colorSpaceName,
                isWideGamut = true,
                transferFunction = transferLabel
            ),
            decodedWidth = linear16F.width,
            decodedHeight = linear16F.height,
            isSubsampledForPreview = linear16F.width < orientedFullW || linear16F.height < orientedFullH,
            rawDecodePath = decodePath,
            rawFallbackReason = null,
            dngMetadata = dngMetadata,
            rawCameraInfo = decoded.cameraInfo
        )
        return AppResult.Success(
            DecodedPreviewImage(
                bitmap = previewBitmap,
                descriptor = descriptor,
                linearRgba16F = linear16F
            )
        )
    }

    private fun buildPreviewBitmapFromLinear16F(
        buffer: LinearRgba16FBuffer,
        maxDim: Int
    ): Bitmap {
        val srcW = buffer.width.coerceAtLeast(1)
        val srcH = buffer.height.coerceAtLeast(1)
        val maxSide = max(srcW, srcH)
        val scale = if (maxSide > maxDim) maxDim.toFloat() / maxSide.toFloat() else 1f
        val dstW = (srcW * scale).roundToInt().coerceAtLeast(1)
        val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)
        val pixels = IntArray(dstW * dstH)
        val half = buffer.halfFloatRgba
        for (y in 0 until dstH) {
            val sy = ((y * srcH) / dstH).coerceIn(0, srcH - 1)
            val srcRow = sy * srcW
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val sx = ((x * srcW) / dstW).coerceIn(0, srcW - 1)
                val idx = (srcRow + sx) * 4
                val r = HalfFloatCodec.halfToFloat(half.get(idx))
                val g = HalfFloatCodec.halfToFloat(half.get(idx + 1))
                val b = HalfFloatCodec.halfToFloat(half.get(idx + 2))
                // Gentle neutral tone shoulder strictly for the fallback/analysis Bitmap
                val tr = r / (1f + 0.35f * r)
                val tg = g / (1f + 0.35f * g)
                val tb = b / (1f + 0.35f * b)
                val ri = RawColorMath.linearToSrgbByte(tr)
                val gi = RawColorMath.linearToSrgbByte(tg)
                val bi = RawColorMath.linearToSrgbByte(tb)
                pixels[dstRow + x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
        }
        return Bitmap.createBitmap(pixels, dstW, dstH, Bitmap.Config.ARGB_8888)
    }

    private fun decodeWithImageDecoder(
        uri: Uri,
        format: ImageFormat,
        safeMaxDim: Int,
        rawDecodePath: RawDecodePath,
        rawFallbackReason: String?
    ): AppResult<DecodedPreviewImage> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return decodeWithBitmapFactory(uri, format, safeMaxDim, rawDecodePath, rawFallbackReason)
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
            bitDepth = resolveBitDepth(format, bitmap.config, rawDecodePath),
            colorSpace = describeColorSpace(cs),
            decodedWidth = bitmap.width,
            decodedHeight = bitmap.height,
            isSubsampledForPreview = isSubsampled,
            rawDecodePath = rawDecodePath,
            rawFallbackReason = rawFallbackReason,
            rawCameraInfo = readCameraExifInfo(uri)
        )
        return AppResult.Success(DecodedPreviewImage(bitmap = bitmap, descriptor = descriptor))
    }

    private fun decodeWithBitmapFactory(
        uri: Uri,
        format: ImageFormat,
        safeMaxDim: Int,
        rawDecodePath: RawDecodePath,
        rawFallbackReason: String?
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
            bitDepth = resolveBitDepth(format, orientedBitmap.config, rawDecodePath),
            colorSpace = describeColorSpace(orientedBitmap.colorSpace),
            decodedWidth = orientedBitmap.width,
            decodedHeight = orientedBitmap.height,
            isSubsampledForPreview = sampleSize > 1,
            rawDecodePath = rawDecodePath,
            rawFallbackReason = rawFallbackReason,
            rawCameraInfo = readCameraExifInfo(uri)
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

        val transform = exifOrientationTransform(orientation) ?: return bitmap
        val matrix = Matrix()
        if (transform.rotateDegrees != 0f) {
            matrix.postRotate(transform.rotateDegrees)
        }
        if (transform.flipHorizontal) {
            matrix.preScale(-1f, 1f)
        }
        if (transform.flipVertical) {
            matrix.preScale(1f, -1f)
        }

        return runCatching {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        }.getOrDefault(bitmap)
    }

    internal data class ExifOrientationTransform(
        val rotateDegrees: Float = 0f,
        val flipHorizontal: Boolean = false,
        val flipVertical: Boolean = false
    )

    internal companion object {
        fun exifOrientationTransform(orientation: Int): ExifOrientationTransform? = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> ExifOrientationTransform(rotateDegrees = 90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> ExifOrientationTransform(rotateDegrees = 180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> ExifOrientationTransform(rotateDegrees = 270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> ExifOrientationTransform(flipHorizontal = true)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> ExifOrientationTransform(flipVertical = true)
            ExifInterface.ORIENTATION_TRANSPOSE -> ExifOrientationTransform(rotateDegrees = 270f, flipHorizontal = true)
            ExifInterface.ORIENTATION_TRANSVERSE -> ExifOrientationTransform(rotateDegrees = 90f, flipHorizontal = true)
            else -> null
        }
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

    private fun resolveBitDepth(
        format: ImageFormat,
        config: Bitmap.Config?,
        rawDecodePath: RawDecodePath
    ): BitDepth {
        if (rawDecodePath == RawDecodePath.PREVIEW_FALLBACK) {
            // Honest reporting: OS-decoded embedded RAW previews are 8-bit ARGB_8888 (unless RGBA_F16).
            return if (config == Bitmap.Config.RGBA_F16) BitDepth.BIT_16_FLOAT else BitDepth.BIT_8
        }
        if (config == Bitmap.Config.RGBA_F16) return BitDepth.BIT_16_FLOAT
        return when {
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

    private fun readCameraExifInfo(uri: Uri): RawCameraInfo? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val exif = ExifInterface(stream)
            val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()?.takeIf { it.isNotEmpty() }
            val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()?.takeIf { it.isNotEmpty() }
            val lens = exif.getAttribute(ExifInterface.TAG_LENS_MODEL)?.trim()?.takeIf { it.isNotEmpty() }
            val focal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, -1.0)
                .takeIf { it.isFinite() && it > 0.0 }?.toFloat()
            val fNum = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, -1.0)
                .takeIf { it.isFinite() && it > 0.0 }?.toFloat()
            if (make == null && model == null && lens == null && focal == null && fNum == null) {
                null
            } else {
                RawCameraInfo(
                    make = make,
                    model = model,
                    lens = lens,
                    focalLengthMm = focal,
                    apertureFNumber = fNum
                )
            }
        }
    }.getOrNull()
}
