package com.example.core.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.gpu.ImagePyramidPlan
import com.example.core.gpu.ImageTileSpec
import com.example.core.gpu.TileGridPlan
import com.example.core.gpu.TileMemoryBudget
import com.example.core.gpu.TilePyramidScheduler
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

data class DecodedStudioSession(
    val proxyBitmap: Bitmap,
    val descriptor: ImageMetadataDescriptor,
    val colorTransform: ColorPipelineTransform,
    val pyramidPlan: ImagePyramidPlan,
    val tileGridPlan: TileGridPlan,
    val budget: TileMemoryBudget
)

/**
 * Generates fast interactive pyramid proxy bitmaps and provides safe on-demand
 * overlapping full-resolution tile decoding for 50MP+ photos.
 */
class PyramidProxyGenerator(
    private val context: Context,
    private val baseDecoder: ImageDecoderContract,
    private val dispatchers: DispatcherProvider
) {

    suspend fun prepareStudioSession(
        uri: Uri,
        budget: TileMemoryBudget
    ): AppResult<DecodedStudioSession> = withContext(dispatchers.io) {
        val decodedResult = baseDecoder.decodePreview(
            uri = uri,
            maxTextureDimension = budget.pyramidMaxPreviewDimPx,
            lowMemoryMode = budget.tileSizePx <= 512
        )

        when (decodedResult) {
            is AppResult.Error -> decodedResult
            AppResult.Loading -> AppResult.Loading
            is AppResult.Success -> {
                val decoded = decodedResult.data
                val inputProfile = ColorSpaceManager.resolveInputProfile(
                    androidColorSpace = decoded.bitmap.colorSpace,
                    format = decoded.descriptor.format
                )
                val displayTarget = ColorSpaceManager.detectDisplayTarget(context)
                val transform = ColorSpaceManager.buildTransform(
                    inputProfile = inputProfile,
                    outputTarget = displayTarget,
                    enableSceneToneMapping = true
                )

                val pyramid = TilePyramidScheduler.buildPyramidPlan(
                    originalWidth = decoded.descriptor.width,
                    originalHeight = decoded.descriptor.height,
                    budget = budget
                )
                val tileGrid = TilePyramidScheduler.buildTileGridPlan(
                    imageWidth = decoded.descriptor.width,
                    imageHeight = decoded.descriptor.height,
                    tileSizePx = budget.tileSizePx,
                    overlapHaloPx = budget.overlapHaloPx
                )

                val targetDim = max(
                    pyramid.interactivePreviewLevel.width,
                    pyramid.interactivePreviewLevel.height
                ).coerceAtMost(budget.pyramidMaxPreviewDimPx)

                val proxyBitmap = downscaleIfNeeded(decoded.bitmap, targetDim)
                val updatedDescriptor = decoded.descriptor.copy(
                    decodedWidth = proxyBitmap.width,
                    decodedHeight = proxyBitmap.height,
                    isSubsampledForPreview = proxyBitmap.width < decoded.descriptor.width ||
                        proxyBitmap.height < decoded.descriptor.height
                )

                AppResult.Success(
                    DecodedStudioSession(
                        proxyBitmap = proxyBitmap,
                        descriptor = updatedDescriptor,
                        colorTransform = transform,
                        pyramidPlan = pyramid,
                        tileGridPlan = tileGrid,
                        budget = budget
                    )
                )
            }
        }
    }

    /**
     * Decodes a single overlapping tile region from disk for full-resolution tiled rendering/export
     * without allocating the entire 50MP+ bitmap in RAM.
     */
    suspend fun decodeTileRegion(
        uri: Uri,
        tile: ImageTileSpec
    ): AppResult<Bitmap> = withContext(dispatchers.io) {
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(stream)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(stream, false)
                } ?: return@withContext AppResult.Error(
                    message = "Region decoder unavailable for this image format.",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )

                try {
                    val rect = Rect(
                        tile.paddedRect.left,
                        tile.paddedRect.top,
                        tile.paddedRect.right,
                        tile.paddedRect.bottom
                    )
                    val opts = BitmapFactory.Options().apply {
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    val bmp = decoder.decodeRegion(rect, opts)
                        ?: return@withContext AppResult.Error(
                            message = "Failed to decode image tile #${tile.tileIndex}.",
                            reason = ErrorReason.CORRUPTED_IMAGE
                        )
                    AppResult.Success(bmp)
                } finally {
                    decoder.recycle()
                }
            } ?: AppResult.Error(
                message = "Unable to open image stream for tile decode.",
                reason = ErrorReason.FILE_NOT_FOUND
            )
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Tile decode error: ${t.localizedMessage ?: "unknown"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        }
    }

    private fun downscaleIfNeeded(source: Bitmap, maxDim: Int): Bitmap {
        val currentMax = max(source.width, source.height)
        if (currentMax <= maxDim || maxDim <= 0) return source
        val scale = maxDim.toFloat() / currentMax.toFloat()
        val dstW = (source.width * scale).roundToInt().coerceAtLeast(1)
        val dstH = (source.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, dstW, dstH, true)
        if (scaled !== source) {
            source.recycle()
        }
        return scaled
    }
}
