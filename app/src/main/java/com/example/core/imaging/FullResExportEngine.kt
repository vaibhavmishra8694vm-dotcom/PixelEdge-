package com.example.core.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiThermalPolicy
import com.example.core.ai.AiThermalStatusProvider
import com.example.core.ai.NominalAiThermalStatusProvider
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.common.UriFileHelper
import com.example.core.gpu.GeometrySourceWindowUv
import com.example.core.gpu.MemoryPressureTier
import com.example.core.gpu.OffscreenTileRenderer
import com.example.core.gpu.PixelRect
import com.example.core.gpu.TileMemoryBudget
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.HardwareProfileInspector
import com.example.core.storage.ExportFileWriter
import com.example.domain.model.ImageFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

interface BatchSingleItemExporter {
    suspend fun exportPhoto(
        sourceUriString: String,
        sourceDisplayName: String,
        graph: EditGraph,
        options: ExportOptions,
        hardwareProfile: DeviceHardwareProfile,
        onProgress: (ExportProgressState) -> Unit
    ): AppResult<ExportSuccessResult>

    suspend fun exportPhoto(
        sourceUriString: String,
        sourceDisplayName: String,
        graph: EditGraph,
        options: ExportOptions,
        hardwareProfile: DeviceHardwareProfile,
        itemSequence: Int,
        timestampMillis: Long,
        onProgress: (ExportProgressState) -> Unit
    ): AppResult<ExportSuccessResult> = exportPhoto(
        sourceUriString = sourceUriString,
        sourceDisplayName = sourceDisplayName,
        graph = graph,
        options = options,
        hardwareProfile = hardwareProfile,
        onProgress = onProgress
    )
}

/**
 * Full-resolution, 100% offline tiled GPU export engine.
 *
 * Evaluates the complete non-destructive [EditGraph] (crop/rotation/keystone/lens, tone/curves,
 * color/HSL, detail/grain, denoise/dehaze/optical, healing/clone, multi-component masks,
 * U-Point pins, and smart Subject/Sky masks) in overlapping `GL_RGBA16F` tiles so 50MP+ photos
 * export without OOM spikes or tile seams.
 */
class FullResExportEngine(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val offscreenTileRenderer: OffscreenTileRenderer,
    private val exportFileWriter: ExportFileWriter,
    private val hardwareProfileInspector: HardwareProfileInspector? = null,
    private val thermalStatusProvider: AiThermalStatusProvider = NominalAiThermalStatusProvider
) : BatchSingleItemExporter {

    override suspend fun exportPhoto(
        sourceUriString: String,
        sourceDisplayName: String,
        graph: EditGraph,
        options: ExportOptions,
        hardwareProfile: DeviceHardwareProfile,
        onProgress: (ExportProgressState) -> Unit
    ): AppResult<ExportSuccessResult> = exportToMediaStore(
        sourceUri = Uri.parse(sourceUriString),
        sourceDisplayName = sourceDisplayName,
        graph = graph,
        options = options,
        hardwareProfile = hardwareProfile,
        onProgress = onProgress
    )

    override suspend fun exportPhoto(
        sourceUriString: String,
        sourceDisplayName: String,
        graph: EditGraph,
        options: ExportOptions,
        hardwareProfile: DeviceHardwareProfile,
        itemSequence: Int,
        timestampMillis: Long,
        onProgress: (ExportProgressState) -> Unit
    ): AppResult<ExportSuccessResult> = runExportInternal(
        sourceUri = Uri.parse(sourceUriString),
        sourceDisplayName = sourceDisplayName,
        destinationMode = ExportDestinationMode.MEDIA_STORE_GALLERY,
        safDestinationUri = null,
        graph = graph,
        options = options,
        hardwareProfile = hardwareProfile,
        itemSequence = itemSequence,
        namingTimestampMillis = timestampMillis,
        onProgress = onProgress
    )

    suspend fun exportToMediaStore(
        sourceUri: Uri,
        sourceDisplayName: String,
        graph: EditGraph,
        options: ExportOptions,
        hardwareProfile: DeviceHardwareProfile,
        onProgress: (ExportProgressState) -> Unit
    ): AppResult<ExportSuccessResult> = runExportInternal(
        sourceUri = sourceUri,
        sourceDisplayName = sourceDisplayName,
        destinationMode = ExportDestinationMode.MEDIA_STORE_GALLERY,
        safDestinationUri = null,
        graph = graph,
        options = options,
        hardwareProfile = hardwareProfile,
        itemSequence = options.namingConfig.sequenceStart,
        namingTimestampMillis = System.currentTimeMillis(),
        onProgress = onProgress
    )

    suspend fun exportToSafUri(
        sourceUri: Uri,
        sourceDisplayName: String,
        destinationUri: Uri,
        graph: EditGraph,
        options: ExportOptions,
        hardwareProfile: DeviceHardwareProfile,
        onProgress: (ExportProgressState) -> Unit
    ): AppResult<ExportSuccessResult> = runExportInternal(
        sourceUri = sourceUri,
        sourceDisplayName = sourceDisplayName,
        destinationMode = ExportDestinationMode.SAF_DOCUMENT,
        safDestinationUri = destinationUri,
        graph = graph,
        options = options,
        hardwareProfile = hardwareProfile,
        itemSequence = options.namingConfig.sequenceStart,
        namingTimestampMillis = System.currentTimeMillis(),
        onProgress = onProgress
    )

    private suspend fun runExportInternal(
        sourceUri: Uri,
        sourceDisplayName: String,
        destinationMode: ExportDestinationMode,
        safDestinationUri: Uri?,
        graph: EditGraph,
        options: ExportOptions,
        hardwareProfile: DeviceHardwareProfile,
        itemSequence: Int,
        namingTimestampMillis: Long,
        onProgress: (ExportProgressState) -> Unit
    ): AppResult<ExportSuccessResult> {
        val startTimeMs = System.currentTimeMillis()
        val cleanOptions = options.sanitized()
        var outputBitmap: Bitmap? = null
        var regionSource: ExportSourceAccessor? = null

        return try {
            onProgress(
                ExportProgressState(
                    phase = ExportPhase.PREPARING,
                    statusMessage = "Preparing full-resolution pipeline…"
                )
            )

            val probe = withContext(dispatchers.io) {
                probeSourceImage(sourceUri)
            }
            val sourceInfo = when (probe) {
                is AppResult.Success -> probe.data
                is AppResult.Error -> return probe
                AppResult.Loading -> return AppResult.Error("Image unavailable", reason = ErrorReason.IO_FAILURE)
            }

            coroutineContext.ensureActive()
            val preparedGraph = hydratePendingMasksForExport(
                graph = graph,
                sourceUri = sourceUri,
                maxProxyDim = 384
            )
            val dimPlan = ExportPlanner.computeDimensionPlan(
                sourceWidth = sourceInfo.orientedWidth,
                sourceHeight = sourceInfo.orientedHeight,
                graph = preparedGraph,
                scaleMode = cleanOptions.scaleMode
            )
            val liveProfile = hardwareProfileInspector?.refreshMemorySnapshot() ?: hardwareProfile
            val liveTier = if (liveProfile.memory.isLowMemory) {
                MemoryPressureTier.LOW_MEMORY
            } else {
                MemoryPressureTier.NONE
            }
            val budget = TilePyramidScheduler.computeBudget(liveProfile, liveTier)
            val tileGrid = TilePyramidScheduler.buildTileGridPlan(
                imageWidth = dimPlan.outputWidth,
                imageHeight = dimPlan.outputHeight,
                tileSizePx = budget.tileSizePx,
                overlapHaloPx = budget.overlapHaloPx
            )
            val colorTransform = ExportPlanner.buildExportColorTransform(
                inputProfile = sourceInfo.inputProfile,
                options = cleanOptions
            )
            val preferHalfFloat = cleanOptions.use16BitPipeline && budget.useHalfFloat16Bit

            onProgress(
                ExportProgressState(
                    phase = ExportPhase.RENDERING_TILES,
                    completedTiles = 0,
                    totalTiles = tileGrid.tileCount,
                    statusMessage = "Rendering tile 0 of ${tileGrid.tileCount}…"
                )
            )

            regionSource = withContext(dispatchers.io) {
                openSourceAccessor(
                    uri = sourceUri,
                    info = sourceInfo,
                    fallbackMaxDim = if (budget.tileSizePx <= 512) 2560 else 4096
                )
            }

            outputBitmap = createExportOutputBitmap(
                width = dimPlan.outputWidth,
                height = dimPlan.outputHeight,
                target = colorTransform.outputTarget
            )

            val canvas = Canvas(outputBitmap)
            val copyPaint = Paint().apply {
                isFilterBitmap = false
                isDither = false
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
            }

            val maxTexSize = hardwareProfile.gpu.maxTextureSize.coerceAtLeast(1024)
            val activeGeomPayload = preparedGraph
                .nodes
                .firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM && it.isEnabled }
                ?.let { node ->
                    val geomParams = GeometryTransformParams.fromNode(node)
                    if (geomParams.isNeutral(ignoreCropWindow = false)) {
                        null
                    } else {
                        GeometryTransformEngine.compileForGpu(
                            params = geomParams,
                            inputWidth = sourceInfo.orientedWidth,
                            inputHeight = sourceInfo.orientedHeight,
                            applyCropWindow = true
                        )
                    }
                }

            val hasActiveAiNode = preparedGraph.nodes.any { node ->
                node.kind == EditNodeKind.AI_RESTORE &&
                    node.isEnabled &&
                    node.clampedOpacity > 0.001f &&
                    !AiRestorationParams.fromNode(node).isNeutral()
            }
            val totalTiles = tileGrid.tileCount
            val renderResult = offscreenTileRenderer.withExportSession(budget = budget) { session ->
                val compiledPlan = session.compileGraphPlan(
                    editGraph = preparedGraph,
                    fullImageWidth = dimPlan.outputWidth,
                    fullImageHeight = dimPlan.outputHeight
                )

                for ((index, tile) in tileGrid.tiles.withIndex()) {
                    coroutineContext.ensureActive()

                    val outW = dimPlan.outputWidth.toFloat()
                    val outH = dimPlan.outputHeight.toFloat()
                    val outTileUvLeft = (tile.paddedRect.left / outW).coerceIn(0f, 1f)
                    val outTileUvTop = (tile.paddedRect.top / outH).coerceIn(0f, 1f)
                    val outTileUvW = (tile.paddedRect.width / outW).coerceIn(1e-4f, 1f)
                    val outTileUvH = (tile.paddedRect.height / outH).coerceIn(1e-4f, 1f)

                    val tileMapping = computeSourceMapping(
                        sourceWidth = sourceInfo.orientedWidth,
                        sourceHeight = sourceInfo.orientedHeight,
                        outWidth = dimPlan.outputWidth,
                        outHeight = dimPlan.outputHeight,
                        paddedOutRect = tile.paddedRect,
                        outTileUvLeft = outTileUvLeft,
                        outTileUvTop = outTileUvTop,
                        outTileUvWidth = outTileUvW,
                        outTileUvHeight = outTileUvH,
                        geomPayload = activeGeomPayload
                    )

                    var srcTileBitmap: Bitmap? = null
                    var renderedCoreBitmap: Bitmap? = null
                    try {
                        srcTileBitmap = withContext(dispatchers.io) {
                            regionSource.decodeOrientedRegion(
                                orientedRect = tileMapping.srcRect,
                                maxTargetDimension = maxTexSize
                            )
                        }
                        coroutineContext.ensureActive()

                        if (srcTileBitmap == null) {
                            return@withExportSession AppResult.Error(
                                message = "Failed to decode full-resolution tile ${index + 1}.",
                                reason = ErrorReason.CORRUPTED_IMAGE
                            )
                        }

                        val tileRes = session.renderTile(
                            sourceBitmap = srcTileBitmap,
                            tileSpec = tile,
                            transform = colorTransform,
                            preferHalfFloat16Bit = preferHalfFloat,
                            editGraph = preparedGraph,
                            compiledPlanOverride = compiledPlan,
                            fullOutputWidth = dimPlan.outputWidth,
                            fullOutputHeight = dimPlan.outputHeight,
                            geomSourceWindowUv = tileMapping.geomSourceWindow,
                            sourceCropUv = tileMapping.sourceCropUv
                        )
                        when (tileRes) {
                            is AppResult.Success -> {
                                renderedCoreBitmap = tileRes.data
                                canvas.drawBitmap(
                                    renderedCoreBitmap,
                                    tile.coreRect.left.toFloat(),
                                    tile.coreRect.top.toFloat(),
                                    copyPaint
                                )
                            }
                            is AppResult.Error -> return@withExportSession tileRes
                            AppResult.Loading -> Unit
                        }
                    } finally {
                        recycleSafely(srcTileBitmap)
                        recycleSafely(renderedCoreBitmap)
                    }

                    onProgress(
                        ExportProgressState(
                            phase = ExportPhase.RENDERING_TILES,
                            completedTiles = index + 1,
                            totalTiles = totalTiles,
                            statusMessage = "Rendered tile ${index + 1} of $totalTiles…"
                        )
                    )
                    if (index < totalTiles - 1) {
                        val cooldownMs = AiThermalPolicy.computeExportInterTileCooldownMs(
                            thermalSnapshot = thermalStatusProvider.currentSnapshot(),
                            memoryTier = liveTier,
                            hasActiveAiUpscaleOrRestore = hasActiveAiNode
                        )
                        if (cooldownMs > 0L) {
                            delay(cooldownMs)
                        }
                    }
                }
                AppResult.Success(Unit)
            }

            if (renderResult is AppResult.Error) {
                return renderResult
            }

            coroutineContext.ensureActive()
            onProgress(
                ExportProgressState(
                    phase = ExportPhase.ENCODING,
                    completedTiles = totalTiles,
                    totalTiles = totalTiles,
                    statusMessage = "Encoding ${cleanOptions.format.displayName}…"
                )
            )

            val suggestedName = ExportPlanner.buildSuggestedFileName(
                sourceDisplayName = sourceDisplayName,
                options = cleanOptions,
                itemSequence = itemSequence,
                timestampMillis = namingTimestampMillis
            )
            val writeResult = when (destinationMode) {
                ExportDestinationMode.MEDIA_STORE_GALLERY -> exportFileWriter.writeToMediaStore(
                    bitmap = outputBitmap,
                    sourceUri = sourceUri,
                    fileName = suggestedName,
                    options = cleanOptions,
                    startTimeMillis = startTimeMs,
                    sourceDisplayName = sourceDisplayName,
                    namingSequence = itemSequence,
                    namingTimestampMillis = namingTimestampMillis
                )
                ExportDestinationMode.SAF_DOCUMENT -> {
                    val dest = safDestinationUri ?: return AppResult.Error(
                        message = "No destination document URI selected.",
                        reason = ErrorReason.UNSUPPORTED_MIME
                    )
                    exportFileWriter.writeToSafUri(
                        bitmap = outputBitmap,
                        sourceUri = sourceUri,
                        destinationUri = dest,
                        options = cleanOptions,
                        startTimeMillis = startTimeMs
                    )
                }
            }
            writeResult
        } catch (ce: CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            AppResult.Error(
                message = "Not enough memory for ${options.scaleMode.shortLabel} export. Try 4K or 2K scale.",
                cause = oom,
                reason = ErrorReason.IO_FAILURE
            )
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Export failed: ${t.localizedMessage ?: "unexpected error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        } finally {
            runCatching { regionSource?.close() }
            recycleSafely(outputBitmap)
        }
    }

    private data class TileSourceMapping(
        val srcRect: PixelRect,
        val geomSourceWindow: GeometrySourceWindowUv,
        val sourceCropUv: GeometrySourceWindowUv
    )

    private fun computeSourceMapping(
        sourceWidth: Int,
        sourceHeight: Int,
        outWidth: Int,
        outHeight: Int,
        paddedOutRect: PixelRect,
        outTileUvLeft: Float,
        outTileUvTop: Float,
        outTileUvWidth: Float,
        outTileUvHeight: Float,
        geomPayload: CompiledGeometryPayload?
    ): TileSourceMapping {
        if (geomPayload == null && outWidth == sourceWidth && outHeight == sourceHeight) {
            return TileSourceMapping(
                srcRect = paddedOutRect,
                geomSourceWindow = GeometrySourceWindowUv.FULL,
                sourceCropUv = GeometrySourceWindowUv.FULL
            )
        }

        if (geomPayload == null) {
            // Uncropped / neutral geometry with scaled export output (e.g. 4K / 2K / 1080p):
            // Pad integer decode bounds by 1 source pixel so GL bilinear sampling never clips at edges,
            // and map exact subpixel tile UVs via uSourceCropUv to eliminate boundary seams.
            val l = (floor(outTileUvLeft * sourceWidth.toDouble()).toInt() - 1).coerceIn(0, sourceWidth - 1)
            val t = (floor(outTileUvTop * sourceHeight.toDouble()).toInt() - 1).coerceIn(0, sourceHeight - 1)
            val r = (ceil((outTileUvLeft + outTileUvWidth) * sourceWidth.toDouble()).toInt() + 1)
                .coerceIn(l + 1, sourceWidth)
            val b = (ceil((outTileUvTop + outTileUvHeight) * sourceHeight.toDouble()).toInt() + 1)
                .coerceIn(t + 1, sourceHeight)
            val srcRect = PixelRect(l, t, r, b)

            val rectLeftUv = l.toDouble() / sourceWidth.toDouble()
            val rectTopUv = t.toDouble() / sourceHeight.toDouble()
            val rectWUv = (r - l).toDouble() / sourceWidth.toDouble()
            val rectHUv = (b - t).toDouble() / sourceHeight.toDouble()

            val cropLeft = ((outTileUvLeft.toDouble() - rectLeftUv) / rectWUv).toFloat().coerceIn(0f, 1f)
            val cropTop = ((outTileUvTop.toDouble() - rectTopUv) / rectHUv).toFloat().coerceIn(0f, 1f)
            val cropW = (outTileUvWidth.toDouble() / rectWUv).toFloat().coerceIn(1e-4f, (1f - cropLeft).coerceAtLeast(1e-4f))
            val cropH = (outTileUvHeight.toDouble() / rectHUv).toFloat().coerceIn(1e-4f, (1f - cropTop).coerceAtLeast(1e-4f))

            return TileSourceMapping(
                srcRect = srcRect,
                geomSourceWindow = GeometrySourceWindowUv.FULL,
                sourceCropUv = GeometrySourceWindowUv(cropLeft, cropTop, cropW, cropH)
            )
        }

        val roiUv = GeometryTransformEngine.computeSourceBoundingUvForOutputTile(
            payload = geomPayload,
            outUvLeft = outTileUvLeft,
            outUvTop = outTileUvTop,
            outUvWidth = outTileUvWidth,
            outUvHeight = outTileUvHeight,
            marginUvX = max(0.008f, 18f / sourceWidth.coerceAtLeast(1)),
            marginUvY = max(0.008f, 18f / sourceHeight.coerceAtLeast(1))
        ) ?: NormalizedCropRect(0f, 0f, 0.05f, 0.05f)

        val l = (roiUv.left * sourceWidth).toInt().coerceIn(0, sourceWidth - 1)
        val t = (roiUv.top * sourceHeight).toInt().coerceIn(0, sourceHeight - 1)
        val r = ceil(roiUv.right * sourceWidth.toDouble()).toInt().coerceIn(l + 1, sourceWidth)
        val b = ceil(roiUv.bottom * sourceHeight.toDouble()).toInt().coerceIn(t + 1, sourceHeight)
        val srcRect = PixelRect(l, t, r, b)
        val window = GeometrySourceWindowUv(
            left = l.toFloat() / sourceWidth.toFloat(),
            top = t.toFloat() / sourceHeight.toFloat(),
            width = srcRect.width.toFloat() / sourceWidth.toFloat(),
            height = srcRect.height.toFloat() / sourceHeight.toFloat()
        )
        return TileSourceMapping(
            srcRect = srcRect,
            geomSourceWindow = window,
            sourceCropUv = GeometrySourceWindowUv.FULL
        )
    }

    private suspend fun hydratePendingMasksForExport(
        graph: EditGraph,
        sourceUri: Uri,
        maxProxyDim: Int
    ): EditGraph {
        var needsSubject = false
        var needsSky = false
        for (node in graph.nodes) {
            if (!node.isEnabled) continue
            val stack = node.effectiveMaskStack() ?: continue
            for (comp in stack.components) {
                if (comp is MaskComponent.SubjectSegmentation && comp.isEnabled && comp.needsGeneration) {
                    if (comp.target.usesForegroundSubjectMatte()) needsSubject = true else needsSky = true
                }
            }
        }
        if (!needsSubject && !needsSky) return graph

        val maskProxy = withContext(dispatchers.io) {
            decodeQuickBitmapForMask(sourceUri, maxProxyDim)
        } ?: return graph

        return try {
            withContext(dispatchers.default) {
                val subjectSeg = if (needsSubject) {
                    SubjectSegmentationEngine.segmentBitmap(maskProxy)
                } else {
                    null
                }
                val skySeg = if (needsSky) {
                    SkyZoneSegmentationEngine.segmentSkyBitmap(maskProxy)
                } else {
                    null
                }
                var updated = graph
                for (node in graph.nodes) {
                    val stack = node.effectiveMaskStack() ?: continue
                    if (stack.components.none { it is MaskComponent.SubjectSegmentation && it.needsGeneration }) continue
                    val nextStack = stack.copy(
                        components = stack.components.map { comp ->
                            if (comp is MaskComponent.SubjectSegmentation && comp.needsGeneration) {
                                val seg = if (comp.target.usesForegroundSubjectMatte()) subjectSeg else skySeg
                                if (seg != null) {
                                    comp.copy(
                                        maskWidth = seg.width,
                                        maskHeight = seg.height,
                                        alphaB64 = seg.alphaB64,
                                        confidence = seg.confidence,
                                        isFallback = seg.isFallback
                                    ).sanitized()
                                } else {
                                    comp
                                }
                            } else {
                                comp
                            }
                        }
                    )
                    updated = updated.setNodeMaskStack(node.id, nextStack)
                }
                updated
            }
        } finally {
            recycleSafely(maskProxy)
        }
    }

    private fun decodeQuickBitmapForMask(uri: Uri, maxDim: Int): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val src = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val m = max(info.size.width, info.size.height)
                if (m > maxDim && m > 0) {
                    val s = maxDim.toFloat() / m.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * s).roundToInt().coerceAtLeast(16),
                        (info.size.height * s).roundToInt().coerceAtLeast(16)
                    )
                }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    }.getOrNull()

    private fun probeSourceImage(uri: Uri): AppResult<ProbedSourceInfo> {
        val validated = when (val res = UriFileHelper.validateImageUri(context, uri)) {
            is AppResult.Success -> res.data
            is AppResult.Error -> return res
            AppResult.Loading -> return AppResult.Loading
        }

        val exifOrientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        var rawWidth = 0
        var rawHeight = 0
        var detectedColorSpace: ColorSpace? = null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        rawWidth = bounds.outWidth
        rawHeight = bounds.outHeight
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            detectedColorSpace = bounds.outColorSpace
        }

        var (orientedW, orientedH) = ExifRegionMapper.orientedDimensions(rawWidth, rawHeight, exifOrientation)
        if ((rawWidth <= 0 || rawHeight <= 0) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Some container/RAW formats require ImageDecoder header probing
            runCatching {
                val src = ImageDecoder.createSource(context.contentResolver, uri)
                val probeBmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    orientedW = info.size.width
                    orientedH = info.size.height
                    detectedColorSpace = info.colorSpace
                    decoder.setTargetSize(64, 64)
                }
                rawWidth = orientedW
                rawHeight = orientedH
                recycleSafely(probeBmp)
            }
        }

        if (orientedW <= 0 || orientedH <= 0) {
            return AppResult.Error(
                message = "Unable to read image dimensions for export.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        val inputProfile = ColorSpaceManager.resolveInputProfile(
            androidColorSpace = detectedColorSpace,
            format = validated.format
        )

        return AppResult.Success(
            ProbedSourceInfo(
                format = validated.format,
                rawWidth = rawWidth.coerceAtLeast(1),
                rawHeight = rawHeight.coerceAtLeast(1),
                orientedWidth = orientedW.coerceAtLeast(1),
                orientedHeight = orientedH.coerceAtLeast(1),
                exifOrientation = exifOrientation,
                inputProfile = inputProfile
            )
        )
    }

    private fun openSourceAccessor(
        uri: Uri,
        info: ProbedSourceInfo,
        fallbackMaxDim: Int = 4096
    ): ExportSourceAccessor {
        val regionDecoder: BitmapRegionDecoder? = if (!info.format.isRaw) {
            createRegionDecoder(uri)
        } else {
            null
        }
        if (regionDecoder != null) {
            return RegionDecoderAccessor(regionDecoder, info)
        }
        val fullFallback = decodeFullOrientedFallback(uri, maxAllowedDim = fallbackMaxDim.coerceIn(1024, 4096))
        return FullBitmapFallbackAccessor(fullFallback, info)
    }

    @Suppress("DEPRECATION")
    private fun createRegionDecoder(uri: Uri): BitmapRegionDecoder? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream: InputStream ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(stream)
            } else {
                BitmapRegionDecoder.newInstance(stream, false)
            }
        }
    }.getOrNull()

    private fun decodeFullOrientedFallback(uri: Uri, maxAllowedDim: Int): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val src = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val maxSide = max(info.size.width, info.size.height)
                if (maxSide > maxAllowedDim && maxSide > 0) {
                    val s = maxAllowedDim.toFloat() / maxSide.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * s).roundToInt().coerceAtLeast(16),
                        (info.size.height * s).roundToInt().coerceAtLeast(16)
                    )
                }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxAllowedDim)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    }.getOrNull()

    private fun createExportOutputBitmap(
        width: Int,
        height: Int,
        target: DisplayColorTarget
    ): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val cs = if (target == DisplayColorTarget.DISPLAY_P3_WIDE) {
                ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
            } else {
                ColorSpace.get(ColorSpace.Named.SRGB)
            }
            return Bitmap.createBitmap(null, width, height, Bitmap.Config.ARGB_8888, true, cs)
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }

    private fun computeInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sample = 1
        var w = width.coerceAtLeast(1)
        var h = height.coerceAtLeast(1)
        while (max(w, h) > maxDim) {
            sample *= 2
            w /= 2
            h /= 2
        }
        return sample
    }

    private fun recycleSafely(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) runCatching { bitmap.recycle() }
    }

    private data class ProbedSourceInfo(
        val format: ImageFormat,
        val rawWidth: Int,
        val rawHeight: Int,
        val orientedWidth: Int,
        val orientedHeight: Int,
        val exifOrientation: Int,
        val inputProfile: InputColorProfile
    )

    private interface ExportSourceAccessor : AutoCloseable {
        fun decodeOrientedRegion(orientedRect: PixelRect, maxTargetDimension: Int): Bitmap?
    }

    private inner class RegionDecoderAccessor(
        private val decoder: BitmapRegionDecoder,
        private val info: ProbedSourceInfo
    ) : ExportSourceAccessor {

        override fun decodeOrientedRegion(orientedRect: PixelRect, maxTargetDimension: Int): Bitmap? {
            val decW = decoder.width.coerceAtLeast(1)
            val decH = decoder.height.coerceAtLeast(1)
            val rawRect = ExifRegionMapper.orientedRectToRawRect(
                orientedRect = orientedRect,
                rawWidth = decW,
                rawHeight = decH,
                exifOrientation = info.exifOrientation
            )
            val sampleSize = computeInSampleSize(rawRect.width, rawRect.height, maxTargetDimension)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val rawBmp = runCatching {
                decoder.decodeRegion(
                    Rect(rawRect.left, rawRect.top, rawRect.right, rawRect.bottom),
                    opts
                )
            }.getOrNull() ?: return null

            return applyExifTransformToTile(rawBmp, info.exifOrientation)
        }

        private fun applyExifTransformToTile(bitmap: Bitmap, orientation: Int): Bitmap {
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(270f)
                    matrix.preScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(90f)
                    matrix.preScale(-1f, 1f)
                }
                else -> return bitmap
            }
            return runCatching {
                val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (transformed !== bitmap) recycleSafely(bitmap)
                transformed
            }.getOrDefault(bitmap)
        }

        override fun close() {
            runCatching { decoder.recycle() }
        }
    }

    private inner class FullBitmapFallbackAccessor(
        private val fullBitmap: Bitmap?,
        private val info: ProbedSourceInfo
    ) : ExportSourceAccessor {

        override fun decodeOrientedRegion(orientedRect: PixelRect, maxTargetDimension: Int): Bitmap? {
            val src = fullBitmap ?: return null
            if (src.isRecycled) return null
            val scaleX = src.width.toFloat() / info.orientedWidth.coerceAtLeast(1).toFloat()
            val scaleY = src.height.toFloat() / info.orientedHeight.coerceAtLeast(1).toFloat()
            val l = (orientedRect.left * scaleX).toInt().coerceIn(0, src.width - 1)
            val t = (orientedRect.top * scaleY).toInt().coerceIn(0, src.height - 1)
            val r = ceil(orientedRect.right * scaleX.toDouble()).toInt().coerceIn(l + 1, src.width)
            val b = ceil(orientedRect.bottom * scaleY.toDouble()).toInt().coerceIn(t + 1, src.height)
            return runCatching {
                Bitmap.createBitmap(src, l, t, (r - l).coerceAtLeast(1), (b - t).coerceAtLeast(1))
            }.getOrNull()
        }

        override fun close() {
            recycleSafely(fullBitmap)
        }
    }
}
