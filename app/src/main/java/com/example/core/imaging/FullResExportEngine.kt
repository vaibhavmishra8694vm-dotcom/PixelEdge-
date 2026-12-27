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
import com.example.core.gpu.HealSourceRegion
import com.example.core.gpu.HealSourceRegionProvider
import com.example.core.gpu.MemoryPressureTier
import com.example.core.gpu.OffscreenTileRenderer
import com.example.core.gpu.PixelRect
import com.example.core.gpu.TileMemoryBudget
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.raw.DngMetadata
import com.example.core.imaging.raw.DngRawDecoder
import com.example.core.imaging.raw.FileChannelRandomAccessReader
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.JniLibRawBridge
import com.example.core.imaging.raw.LibRawDecodedOutput
import com.example.core.imaging.raw.LibRawDecoder
import com.example.core.imaging.raw.LibRawMetadataMapper
import com.example.core.imaging.raw.LinearRgba16FBuffer
import com.example.core.imaging.raw.RawBayerRegion
import com.example.core.imaging.raw.RawColorMath
import com.example.core.imaging.raw.RawNativeAvailability
import com.example.core.imaging.raw.RawNativeProbeData
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.HardwareProfileInspector
import com.example.core.storage.ExportFileWriter
import com.example.domain.model.ImageFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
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
            val frameNode = preparedGraph.nodes.firstOrNull { it.kind == EditNodeKind.FRAME_BORDER && it.isEnabled }
            val frameParams = if (frameNode != null && frameNode.clampedOpacity > 0.001f) {
                FrameBorderParams.fromNode(frameNode)
            } else {
                FrameBorderParams()
            }
            val graphWithoutFrame = if (!frameParams.isNeutral()) {
                preparedGraph.copy(nodes = preparedGraph.nodes.filterNot { it.kind == EditNodeKind.FRAME_BORDER })
            } else {
                preparedGraph
            }
            val rawPhotoDim = ExportPlanner.computeDimensionPlan(
                sourceWidth = sourceInfo.orientedWidth,
                sourceHeight = sourceInfo.orientedHeight,
                graph = graphWithoutFrame,
                scaleMode = ExportScaleMode.ORIGINAL
            )
            val unscaledLayout = FrameBorderLayoutEngine.computeLayout(
                photoWidth = rawPhotoDim.outputWidth,
                photoHeight = rawPhotoDim.outputHeight,
                params = frameParams
            )
            val photoScale = if (unscaledLayout.isActive && unscaledLayout.canvasWidth > 0) {
                dimPlan.outputWidth.toFloat() / unscaledLayout.canvasWidth.toFloat()
            } else {
                1f
            }
            val photoRenderW = if (unscaledLayout.isActive) {
                (rawPhotoDim.outputWidth * photoScale).toInt().coerceAtLeast(16)
            } else {
                dimPlan.outputWidth
            }
            val photoRenderH = if (unscaledLayout.isActive) {
                (rawPhotoDim.outputHeight * photoScale).toInt().coerceAtLeast(16)
            } else {
                dimPlan.outputHeight
            }
            val frameLayout = FrameBorderLayoutEngine.computeLayout(
                photoWidth = photoRenderW,
                photoHeight = photoRenderH,
                params = frameParams
            )
            val liveProfile = hardwareProfileInspector?.refreshMemorySnapshot() ?: hardwareProfile
            val liveTier = if (liveProfile.memory.isLowMemory) {
                MemoryPressureTier.LOW_MEMORY
            } else {
                MemoryPressureTier.NONE
            }
            val budget = TilePyramidScheduler.computeBudget(liveProfile, liveTier)
            val lensNode = preparedGraph.nodes.firstOrNull { it.kind == EditNodeKind.LENS_BLUR && it.isEnabled }
            val motionNode = preparedGraph.nodes.firstOrNull { it.kind == EditNodeKind.MOTION_BLUR && it.isEnabled }
            val blurHaloPx = BlurEffectEngine.computeRequiredHaloPx(
                width = photoRenderW,
                height = photoRenderH,
                lensBlur = lensNode?.let { LensBlurParams.fromNode(it) },
                motionBlur = motionNode?.let { MotionBlurParams.fromNode(it) }
            )
            val maxTexSize = hardwareProfile.gpu.maxTextureSize.coerceAtLeast(1024)
            val adaptiveTile = TilePyramidScheduler.resolveAdaptiveTileDimensions(
                baseTileSizePx = budget.tileSizePx,
                baseHaloPx = budget.overlapHaloPx,
                requiredHaloPx = blurHaloPx,
                maxTextureSizePx = maxTexSize
            )
            val tileGrid = TilePyramidScheduler.buildTileGridPlan(
                imageWidth = photoRenderW,
                imageHeight = photoRenderH,
                tileSizePx = adaptiveTile.tileSizePx,
                overlapHaloPx = adaptiveTile.overlapHaloPx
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
                    fallbackMaxDim = if (budget.tileSizePx <= 512) 2560 else 4096,
                    memoryTier = liveTier
                )
            }

            if (cleanOptions.format == ExportFormat.TIFF_16) {
                return exportStreamingTiff16(
                    sourceUri = sourceUri,
                    sourceDisplayName = sourceDisplayName,
                    sourceInfo = sourceInfo,
                    regionSource = regionSource,
                    preparedGraph = preparedGraph,
                    dimPlan = dimPlan,
                    budget = budget,
                    colorTransform = colorTransform,
                    preferHalfFloat = preferHalfFloat,
                    liveTier = liveTier,
                    cleanOptions = cleanOptions,
                    destinationMode = destinationMode,
                    safDestinationUri = safDestinationUri,
                    itemSequence = itemSequence,
                    namingTimestampMillis = namingTimestampMillis,
                    startTimeMs = startTimeMs,
                    maxTexSize = hardwareProfile.gpu.maxTextureSize.coerceAtLeast(1024),
                    onProgress = onProgress
                )
            }

            if (cleanOptions.format == ExportFormat.ULTRA_HDR_JPEG) {
                return exportUltraHdrJpeg(
                    sourceUri = sourceUri,
                    sourceDisplayName = sourceDisplayName,
                    sourceInfo = sourceInfo,
                    regionSource = regionSource,
                    preparedGraph = preparedGraph,
                    graphWithoutFrame = graphWithoutFrame,
                    photoRenderW = photoRenderW,
                    photoRenderH = photoRenderH,
                    budget = budget,
                    colorTransform = colorTransform,
                    preferHalfFloat = preferHalfFloat,
                    liveTier = liveTier,
                    cleanOptions = cleanOptions,
                    destinationMode = destinationMode,
                    safDestinationUri = safDestinationUri,
                    itemSequence = itemSequence,
                    namingTimestampMillis = namingTimestampMillis,
                    startTimeMs = startTimeMs,
                    maxTexSize = hardwareProfile.gpu.maxTextureSize.coerceAtLeast(1024),
                    onProgress = onProgress
                )
            }

            outputBitmap = createExportOutputBitmap(
                width = photoRenderW,
                height = photoRenderH,
                target = colorTransform.outputTarget
            )

            val canvas = Canvas(outputBitmap)
            val copyPaint = Paint().apply {
                isFilterBitmap = false
                isDither = false
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
            }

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
            val healSourceProvider = buildHealSourceRegionProvider(
                regionSource = regionSource,
                sourceInfo = sourceInfo,
                outWidth = photoRenderW,
                outHeight = photoRenderH,
                geomPayload = activeGeomPayload
            )

            val hasActiveAiNode = preparedGraph.nodes.any { node ->
                node.kind == EditNodeKind.AI_RESTORE &&
                    node.isEnabled &&
                    node.clampedOpacity > 0.001f &&
                    !AiRestorationParams.fromNode(node).isNeutral()
            }
            val totalTiles = tileGrid.tileCount
            val renderResult = offscreenTileRenderer.withExportSession(budget = budget) { session ->
                val compiledPlan = session.compileGraphPlan(
                    editGraph = graphWithoutFrame,
                    fullImageWidth = photoRenderW,
                    fullImageHeight = photoRenderH
                )

                for ((index, tile) in tileGrid.tiles.withIndex()) {
                    coroutineContext.ensureActive()

                    val outW = photoRenderW.toFloat()
                    val outH = photoRenderH.toFloat()
                    val outTileUvLeft = (tile.paddedRect.left / outW).coerceIn(0f, 1f)
                    val outTileUvTop = (tile.paddedRect.top / outH).coerceIn(0f, 1f)
                    val outTileUvW = (tile.paddedRect.width / outW).coerceIn(1e-4f, 1f)
                    val outTileUvH = (tile.paddedRect.height / outH).coerceIn(1e-4f, 1f)

                    val tileMapping = computeSourceMapping(
                        sourceWidth = sourceInfo.orientedWidth,
                        sourceHeight = sourceInfo.orientedHeight,
                        outWidth = photoRenderW,
                        outHeight = photoRenderH,
                        paddedOutRect = tile.paddedRect,
                        outTileUvLeft = outTileUvLeft,
                        outTileUvTop = outTileUvTop,
                        outTileUvWidth = outTileUvW,
                        outTileUvHeight = outTileUvH,
                        geomPayload = activeGeomPayload
                    )

                    var srcTileBitmap: Bitmap? = null
                    var srcTileLinear: LinearRgba16FBuffer? = null
                    var renderedCoreBitmap: Bitmap? = null
                    try {
                        srcTileLinear = withContext(dispatchers.io) {
                            regionSource.decodeOrientedLinearRegion(
                                orientedRect = tileMapping.srcRect,
                                maxTargetDimension = maxTexSize
                            )
                        }
                        if (srcTileLinear == null) {
                            srcTileBitmap = withContext(dispatchers.io) {
                                regionSource.decodeOrientedRegion(
                                    orientedRect = tileMapping.srcRect,
                                    maxTargetDimension = maxTexSize
                                )
                            }
                        }
                        coroutineContext.ensureActive()

                        if (srcTileLinear == null && srcTileBitmap == null) {
                            return@withExportSession AppResult.Error(
                                message = "Failed to decode full-resolution tile ${index + 1}.",
                                reason = ErrorReason.CORRUPTED_IMAGE
                            )
                        }

                        val tileRes = if (srcTileLinear != null) {
                            session.renderTileFromLinearRgba16F(
                                sourceLinear = srcTileLinear,
                                tileSpec = tile,
                                transform = colorTransform,
                                preferHalfFloat16Bit = preferHalfFloat,
                                editGraph = graphWithoutFrame,
                                compiledPlanOverride = compiledPlan,
                                fullOutputWidth = photoRenderW,
                                fullOutputHeight = photoRenderH,
                                geomSourceWindowUv = tileMapping.geomSourceWindow,
                                sourceCropUv = tileMapping.sourceCropUv,
                                healSourceRegionProvider = healSourceProvider
                            )
                        } else {
                            session.renderTile(
                                sourceBitmap = srcTileBitmap!!,
                                tileSpec = tile,
                                transform = colorTransform,
                                preferHalfFloat16Bit = preferHalfFloat,
                                editGraph = graphWithoutFrame,
                                compiledPlanOverride = compiledPlan,
                                fullOutputWidth = photoRenderW,
                                fullOutputHeight = photoRenderH,
                                geomSourceWindowUv = tileMapping.geomSourceWindow,
                                sourceCropUv = tileMapping.sourceCropUv,
                                healSourceRegionProvider = healSourceProvider
                            )
                        }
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

            val expandParams = CanvasExpandEngine.activeExpandParams(preparedGraph)
            if (expandParams != null && outputBitmap != null) {
                val exportJob = coroutineContext[kotlinx.coroutines.Job]
                val expandedBmp = CanvasExpandEngine.expandBitmap(
                    source = outputBitmap,
                    params = expandParams,
                    isCancelled = { exportJob?.isActive == false }
                )
                if (expandedBmp != null && expandedBmp !== outputBitmap) {
                    val oldPhoto = outputBitmap
                    outputBitmap = expandedBmp
                    recycleSafely(oldPhoto)
                }
            }

            if (frameLayout.isActive && outputBitmap != null) {
                val framedBitmap = createExportOutputBitmap(
                    width = frameLayout.canvasWidth,
                    height = frameLayout.canvasHeight,
                    target = colorTransform.outputTarget
                )
                val blurredBg = if (frameParams.style.isBlurredBackground) {
                    OverlayStageRenderer.buildBlurredBackdrop(outputBitmap, maxEdgePx = 112)
                } else {
                    null
                }
                try {
                    OverlayStageRenderer.drawFrameCanvas(
                        targetCanvas = Canvas(framedBitmap),
                        photoBitmap = outputBitmap,
                        layout = frameLayout,
                        params = frameParams,
                        blurredBackground = blurredBg,
                        tileLeft = 0,
                        tileTop = 0
                    )
                } finally {
                    recycleSafely(blurredBg)
                }
                val oldPhoto = outputBitmap
                outputBitmap = framedBitmap
                recycleSafely(oldPhoto)
            }

            val textNode = preparedGraph.nodes.firstOrNull { it.kind == EditNodeKind.TEXT_OVERLAY && it.isEnabled }
            val textItems = if (textNode != null && textNode.clampedOpacity > 0.001f) {
                TextOverlayCodec.itemsFromNode(textNode)
            } else {
                emptyList()
            }
            if (textItems.isNotEmpty() && outputBitmap != null) {
                OverlayStageRenderer.drawTextOverlaysOnCanvas(
                    targetCanvas = Canvas(outputBitmap),
                    context = context,
                    items = textItems,
                    fullCanvasWidth = outputBitmap.width,
                    fullCanvasHeight = outputBitmap.height,
                    tileLeft = 0,
                    tileTop = 0
                )
            }

            val preFitLongEdge = outputBitmap?.let { max(it.width, it.height) } ?: 0
            val tw = cleanOptions.targetWidthPx
            val th = cleanOptions.targetHeightPx
            if (tw != null && th != null && tw > 0 && th > 0 && outputBitmap != null) {
                val fitted = ExportFitEngine.applyCropOrPad(
                    source = outputBitmap,
                    targetWidth = tw,
                    targetHeight = th,
                    fitMode = cleanOptions.fitMode,
                    focusX = cleanOptions.focusX,
                    focusY = cleanOptions.focusY,
                    padColorArgb = cleanOptions.padColorArgb.toInt()
                )
                if (fitted !== outputBitmap) {
                    val oldPhoto = outputBitmap
                    outputBitmap = fitted
                    recycleSafely(oldPhoto)
                }
            }

            if (cleanOptions.outputSharpeningEnabled && outputBitmap != null) {
                val outLong = max(outputBitmap.width, outputBitmap.height)
                val srcLong = max(sourceInfo.orientedWidth, max(sourceInfo.orientedHeight, preFitLongEdge))
                val sharpened = ExportSharpeningEngine.applyDownscaleSharpen(
                    source = outputBitmap,
                    sourceLongEdge = srcLong,
                    outputLongEdge = outLong
                )
                if (sharpened !== outputBitmap) {
                    val oldPhoto = outputBitmap
                    outputBitmap = sharpened
                    recycleSafely(oldPhoto)
                }
            }

            if (cleanOptions.watermark.isActive && outputBitmap != null) {
                WatermarkOverlayRenderer.drawWatermarkOnCanvas(
                    targetCanvas = Canvas(outputBitmap),
                    context = context,
                    config = cleanOptions.watermark,
                    fullCanvasWidth = outputBitmap.width,
                    fullCanvasHeight = outputBitmap.height,
                    tileLeft = 0,
                    tileTop = 0
                )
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

    /**
     * Exports an honest Android 14+ Ultra HDR JPEG from a real linear RAW source with
     * meaningful highlight detail above `1.0`. Never silently outputs a plain SDR JPEG
     * labeled as Ultra HDR.
     */
    private suspend fun exportUltraHdrJpeg(
        sourceUri: Uri,
        sourceDisplayName: String,
        sourceInfo: ProbedSourceInfo,
        regionSource: ExportSourceAccessor,
        preparedGraph: EditGraph,
        graphWithoutFrame: EditGraph,
        photoRenderW: Int,
        photoRenderH: Int,
        budget: TileMemoryBudget,
        colorTransform: ColorPipelineTransform,
        preferHalfFloat: Boolean,
        liveTier: MemoryPressureTier,
        cleanOptions: ExportOptions,
        destinationMode: ExportDestinationMode,
        safDestinationUri: Uri?,
        itemSequence: Int,
        namingTimestampMillis: Long,
        startTimeMs: Long,
        maxTexSize: Int,
        onProgress: (ExportProgressState) -> Unit
    ): AppResult<ExportSuccessResult> {
        if (Build.VERSION.SDK_INT < UltraHdrEligibility.MIN_ULTRA_HDR_API) {
            return AppResult.Error(
                message = "Ultra HDR JPEG export requires Android 14 (API 34) or newer.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
        val isRealLinearRaw = sourceInfo.inputProfile == InputColorProfile.RAW_LINEAR &&
            sourceInfo.dngMetadata != null &&
            !sourceInfo.dngMetadata.isLossyDng
        if (!isRealLinearRaw) {
            return AppResult.Error(
                message = "Needs a RAW photo with highlight detail.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val maxEdgeCap = UltraHdrGainMapEngine.maxLongEdgeForMemoryTier(liveTier)
        val rawLongEdge = max(photoRenderW, photoRenderH).coerceAtLeast(1)
        val capScale = if (rawLongEdge > maxEdgeCap) maxEdgeCap.toDouble() / rawLongEdge.toDouble() else 1.0
        val targetW = (photoRenderW * capScale).roundToInt().coerceAtLeast(16)
        val targetH = (photoRenderH * capScale).roundToInt().coerceAtLeast(16)
        val gainDownscale = UltraHdrGainMapEngine.gainMapDownscaleForMemoryTier(liveTier)
        val gainW = (targetW / gainDownscale).coerceAtLeast(1)
        val gainH = (targetH / gainDownscale).coerceAtLeast(1)
        val gainMapBytes = ByteArray(gainW * gainH)

        val uhdrLensNode = preparedGraph.nodes.firstOrNull { it.kind == EditNodeKind.LENS_BLUR && it.isEnabled }
        val uhdrMotionNode = preparedGraph.nodes.firstOrNull { it.kind == EditNodeKind.MOTION_BLUR && it.isEnabled }
        val uhdrBlurHalo = BlurEffectEngine.computeRequiredHaloPx(
            width = targetW,
            height = targetH,
            lensBlur = uhdrLensNode?.let { LensBlurParams.fromNode(it) },
            motionBlur = uhdrMotionNode?.let { MotionBlurParams.fromNode(it) }
        )
        val uhdrAdaptive = TilePyramidScheduler.resolveAdaptiveTileDimensions(
            baseTileSizePx = budget.tileSizePx,
            baseHaloPx = budget.overlapHaloPx,
            requiredHaloPx = uhdrBlurHalo,
            maxTextureSizePx = maxTexSize
        )
        val tileGrid = TilePyramidScheduler.buildTileGridPlan(
            imageWidth = targetW,
            imageHeight = targetH,
            tileSizePx = uhdrAdaptive.tileSizePx,
            overlapHaloPx = uhdrAdaptive.overlapHaloPx
        )

        var sdrBitmap: Bitmap? = null
        var tempFile: File? = null
        var anyHighlightCount = 0L
        var totalGainSamples = 0L
        var maxHighlightPeak = 1f

        return try {
            sdrBitmap = createExportOutputBitmap(
                width = targetW,
                height = targetH,
                target = colorTransform.outputTarget
            )
            val canvas = Canvas(sdrBitmap)
            val copyPaint = Paint().apply {
                isFilterBitmap = false
                isDither = false
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
            }
            val activeGeomPayload = preparedGraph.nodes
                .firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM && it.isEnabled }
                ?.let { node ->
                    val geomParams = GeometryTransformParams.fromNode(node)
                    if (geomParams.isNeutral(ignoreCropWindow = false)) null
                    else GeometryTransformEngine.compileForGpu(
                        params = geomParams,
                        inputWidth = sourceInfo.orientedWidth,
                        inputHeight = sourceInfo.orientedHeight,
                        applyCropWindow = true
                    )
                }

            val uhdrHealProvider = buildHealSourceRegionProvider(
                regionSource = regionSource,
                sourceInfo = sourceInfo,
                outWidth = targetW,
                outHeight = targetH,
                geomPayload = activeGeomPayload
            )
            val totalTiles = tileGrid.tileCount
            val renderResult = offscreenTileRenderer.withExportSession(budget = budget) { session ->
                val compiledPlan = session.compileGraphPlan(
                    editGraph = graphWithoutFrame,
                    fullImageWidth = targetW,
                    fullImageHeight = targetH
                )
                for ((index, tile) in tileGrid.tiles.withIndex()) {
                    coroutineContext.ensureActive()
                    val outW = targetW.toFloat()
                    val outH = targetH.toFloat()
                    val tileMapping = computeSourceMapping(
                        sourceWidth = sourceInfo.orientedWidth,
                        sourceHeight = sourceInfo.orientedHeight,
                        outWidth = targetW,
                        outHeight = targetH,
                        paddedOutRect = tile.paddedRect,
                        outTileUvLeft = (tile.paddedRect.left / outW).coerceIn(0f, 1f),
                        outTileUvTop = (tile.paddedRect.top / outH).coerceIn(0f, 1f),
                        outTileUvWidth = (tile.paddedRect.width / outW).coerceIn(1e-4f, 1f),
                        outTileUvHeight = (tile.paddedRect.height / outH).coerceIn(1e-4f, 1f),
                        geomPayload = activeGeomPayload
                    )
                    val srcTileLinear = withContext(dispatchers.io) {
                        regionSource.decodeOrientedLinearRegion(
                            orientedRect = tileMapping.srcRect,
                            maxTargetDimension = maxTexSize
                        )
                    } ?: return@withExportSession AppResult.Error(
                        message = "Failed to decode linear RAW tile ${index + 1} for Ultra HDR.",
                        reason = ErrorReason.CORRUPTED_IMAGE
                    )

                    val sdrTileRes = session.renderTileFromLinearRgba16F(
                        sourceLinear = srcTileLinear,
                        tileSpec = tile,
                        transform = colorTransform,
                        preferHalfFloat16Bit = preferHalfFloat,
                        editGraph = graphWithoutFrame,
                        compiledPlanOverride = compiledPlan,
                        fullOutputWidth = targetW,
                        fullOutputHeight = targetH,
                        geomSourceWindowUv = tileMapping.geomSourceWindow,
                        sourceCropUv = tileMapping.sourceCropUv,
                        healSourceRegionProvider = uhdrHealProvider
                    )
                    val renderedCore = when (sdrTileRes) {
                        is AppResult.Success -> sdrTileRes.data
                        is AppResult.Error -> return@withExportSession sdrTileRes
                        AppResult.Loading -> return@withExportSession AppResult.Error(
                            message = "Ultra HDR tile render incomplete.",
                            reason = ErrorReason.IO_FAILURE
                        )
                    }
                    try {
                        canvas.drawBitmap(
                            renderedCore,
                            tile.coreRect.left.toFloat(),
                            tile.coreRect.top.toFloat(),
                            copyPaint
                        )
                        // Single-pass gain map accumulation inside coreRect at 1/gainDownscale resolution
                        val coreW = renderedCore.width.coerceAtLeast(1)
                        val coreH = renderedCore.height.coerceAtLeast(1)
                        val coreRow = IntArray(coreW)
                        val gx0 = (tile.coreRect.left / gainDownscale).coerceIn(0, gainW - 1)
                        val gx1 = ((tile.coreRect.right - 1) / gainDownscale).coerceIn(gx0, gainW - 1)
                        val gy0 = (tile.coreRect.top / gainDownscale).coerceIn(0, gainH - 1)
                        val gy1 = ((tile.coreRect.bottom - 1) / gainDownscale).coerceIn(gy0, gainH - 1)
                        val hw = srcTileLinear.width.coerceAtLeast(1)
                        val hh = srcTileLinear.height.coerceAtLeast(1)
                        val half = srcTileLinear.halfFloatRgba
                        val padW = tile.paddedRect.width.coerceAtLeast(1).toFloat()
                        val padH = tile.paddedRect.height.coerceAtLeast(1).toFloat()

                        for (gy in gy0..gy1) {
                            val py = (gy * gainDownscale).coerceIn(tile.coreRect.top, tile.coreRect.bottom - 1)
                            val localY = (py - tile.coreRect.top).coerceIn(0, coreH - 1)
                            renderedCore.getPixels(coreRow, 0, coreW, 0, localY, coreW, 1)
                            val hy = (((py - tile.paddedRect.top) / padH) * hh).toInt().coerceIn(0, hh - 1)
                            val dstRow = gy * gainW
                            for (gx in gx0..gx1) {
                                val px = (gx * gainDownscale).coerceIn(tile.coreRect.left, tile.coreRect.right - 1)
                                val localX = (px - tile.coreRect.left).coerceIn(0, coreW - 1)
                                val c = coreRow[localX]
                                val sdrPeak = max(
                                    ColorSpaceManager.srgbToLinear(((c ushr 16) and 0xFF) / 255f),
                                    max(
                                        ColorSpaceManager.srgbToLinear(((c ushr 8) and 0xFF) / 255f),
                                        ColorSpaceManager.srgbToLinear((c and 0xFF) / 255f)
                                    )
                                )
                                val hx = (((px - tile.paddedRect.left) / padW) * hw).toInt().coerceIn(0, hw - 1)
                                val hIdx = (hy * hw + hx) * 4
                                val hdrPeak = if (hIdx + 2 < half.limit()) {
                                    max(
                                        com.example.core.imaging.raw.HalfFloatCodec.halfToFloat(half.get(hIdx)),
                                        max(
                                            com.example.core.imaging.raw.HalfFloatCodec.halfToFloat(half.get(hIdx + 1)),
                                            com.example.core.imaging.raw.HalfFloatCodec.halfToFloat(half.get(hIdx + 2))
                                        )
                                    )
                                } else sdrPeak
                                if (hdrPeak.isFinite()) {
                                    if (hdrPeak > maxHighlightPeak) maxHighlightPeak = hdrPeak
                                    if (hdrPeak > UltraHdrGainMapEngine.HIGHLIGHT_THRESHOLD) {
                                        anyHighlightCount++
                                    }
                                    totalGainSamples++
                                }
                                gainMapBytes[dstRow + gx] =
                                    UltraHdrGainMapEngine.computeGainByte(hdrPeak, sdrPeak).toByte()
                            }
                        }
                    } finally {
                        recycleSafely(renderedCore)
                    }
                    onProgress(
                        ExportProgressState(
                            phase = ExportPhase.RENDERING_TILES,
                            completedTiles = index + 1,
                            totalTiles = totalTiles,
                            statusMessage = "Rendering Ultra HDR tile ${index + 1} of $totalTiles…"
                        )
                    )
                }
                AppResult.Success(Unit)
            }
            if (renderResult is AppResult.Error) return renderResult

            val hlFraction = if (totalGainSamples > 0L) anyHighlightCount.toFloat() / totalGainSamples.toFloat() else 0f
            if (maxHighlightPeak <= UltraHdrGainMapEngine.HIGHLIGHT_THRESHOLD ||
                hlFraction < UltraHdrGainMapEngine.MIN_HIGHLIGHT_FRACTION
            ) {
                return AppResult.Error(
                    message = "Needs a RAW photo with highlight detail.",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }

            if (cleanOptions.watermark.isActive) {
                WatermarkOverlayRenderer.drawWatermarkOnCanvas(
                    targetCanvas = Canvas(sdrBitmap),
                    context = context,
                    config = cleanOptions.watermark,
                    fullCanvasWidth = sdrBitmap.width,
                    fullCanvasHeight = sdrBitmap.height,
                    tileLeft = 0,
                    tileTop = 0
                )
            }

            onProgress(
                ExportProgressState(
                    phase = ExportPhase.ENCODING,
                    completedTiles = totalTiles,
                    totalTiles = totalTiles,
                    statusMessage = "Encoding Ultra HDR JPEG…"
                )
            )
            tempFile = File.createTempFile("pixeledge_uhdr_", ".jpg", context.cacheDir)
            UltraHdrGainMapEngine.encodeUltraHdrJpegToFile(
                sdrBitmap = sdrBitmap,
                gainMapWidth = gainW,
                gainMapHeight = gainH,
                gainMapBytes = gainMapBytes,
                quality = cleanOptions.quality,
                colorTarget = colorTransform.outputTarget,
                outputFile = tempFile
            )
            val suggestedName = ExportPlanner.buildSuggestedFileName(
                sourceDisplayName = sourceDisplayName,
                options = cleanOptions,
                itemSequence = itemSequence,
                timestampMillis = namingTimestampMillis
            )
            when (destinationMode) {
                ExportDestinationMode.MEDIA_STORE_GALLERY -> exportFileWriter.writePreEncodedTempFileToMediaStore(
                    tempFile = tempFile,
                    outputWidth = sdrBitmap.width,
                    outputHeight = sdrBitmap.height,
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
                    exportFileWriter.writePreEncodedTempFileToSafUri(
                        tempFile = tempFile,
                        outputWidth = sdrBitmap.width,
                        outputHeight = sdrBitmap.height,
                        destinationUri = dest,
                        options = cleanOptions,
                        startTimeMillis = startTimeMs
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            runCatching { tempFile?.delete() }
            AppResult.Error(
                message = "Ultra HDR export failed: ${t.localizedMessage ?: "unexpected error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        } finally {
            recycleSafely(sdrBitmap)
        }
    }

    /**
     * Streams a full-resolution 16-bit RGB TIFF strip-by-strip straight to disk via [Tiff16Writer].
     * Never allocates a full-resolution 50MP `Bitmap` in RAM.
     */
    private suspend fun exportStreamingTiff16(
        sourceUri: Uri,
        sourceDisplayName: String,
        sourceInfo: ProbedSourceInfo,
        regionSource: ExportSourceAccessor,
        preparedGraph: EditGraph,
        dimPlan: ExportDimensionPlan,
        budget: TileMemoryBudget,
        colorTransform: ColorPipelineTransform,
        preferHalfFloat: Boolean,
        liveTier: MemoryPressureTier,
        cleanOptions: ExportOptions,
        destinationMode: ExportDestinationMode,
        safDestinationUri: Uri?,
        itemSequence: Int,
        namingTimestampMillis: Long,
        startTimeMs: Long,
        maxTexSize: Int,
        onProgress: (ExportProgressState) -> Unit
    ): AppResult<ExportSuccessResult> {
        val outW = dimPlan.outputWidth
        val outH = dimPlan.outputHeight
        val rowsPerStrip = Tiff16Writer.recommendedRowsPerStrip(outW, outH)
        val baseTiffTileWidth = budget.tileSizePx.coerceIn(256, 2048)
        val tiffLensNode = preparedGraph.nodes.firstOrNull { it.kind == EditNodeKind.LENS_BLUR && it.isEnabled }
        val tiffMotionNode = preparedGraph.nodes.firstOrNull { it.kind == EditNodeKind.MOTION_BLUR && it.isEnabled }
        val tiffBlurHalo = BlurEffectEngine.computeRequiredHaloPx(
            width = outW,
            height = outH,
            lensBlur = tiffLensNode?.let { LensBlurParams.fromNode(it) },
            motionBlur = tiffMotionNode?.let { MotionBlurParams.fromNode(it) }
        )
        val tiffAdaptive = TilePyramidScheduler.resolveAdaptiveTileDimensions(
            baseTileSizePx = baseTiffTileWidth,
            baseHaloPx = budget.overlapHaloPx.coerceAtLeast(8),
            requiredHaloPx = tiffBlurHalo,
            maxTextureSizePx = maxTexSize
        )
        val tileWidth = tiffAdaptive.tileSizePx
        val haloPx = tiffAdaptive.overlapHaloPx
        val stripCount = ((outH + rowsPerStrip - 1) / rowsPerStrip).coerceAtLeast(1)
        val cols = ((outW + tileWidth - 1) / tileWidth).coerceAtLeast(1)
        val totalTiles = stripCount * cols

        val tempTiffFile = File.createTempFile("pixeledge_tiff16_", ".tiff", context.cacheDir)
        var writerTransferred = false
        return try {
            val activeGeomPayload = preparedGraph
                .nodes
                .firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM && it.isEnabled }
                ?.let { node ->
                    val geomParams = GeometryTransformParams.fromNode(node)
                    if (geomParams.isNeutral(ignoreCropWindow = false)) null
                    else GeometryTransformEngine.compileForGpu(
                        params = geomParams,
                        inputWidth = sourceInfo.orientedWidth,
                        inputHeight = sourceInfo.orientedHeight,
                        applyCropWindow = true
                    )
                }
            val tiffHealProvider = buildHealSourceRegionProvider(
                regionSource = regionSource,
                sourceInfo = sourceInfo,
                outWidth = outW,
                outHeight = outH,
                geomPayload = activeGeomPayload
            )
            val hasActiveAiNode = preparedGraph.nodes.any { node ->
                node.kind == EditNodeKind.AI_RESTORE &&
                    node.isEnabled &&
                    node.clampedOpacity > 0.001f &&
                    !AiRestorationParams.fromNode(node).isNeutral()
            }

            // Hold at most one horizontal strip of 16-bit RGB samples in RAM at a time
            val stripBuffer = ShortArray(rowsPerStrip * outW * Tiff16Writer.SAMPLES_PER_PIXEL)
            val iccProfileBytes = IccProfileBuilder.forColorTarget(cleanOptions.colorProfile.displayColorTarget)
            Tiff16Writer(
                outputFile = tempTiffFile,
                width = outW,
                height = outH,
                rowsPerStrip = rowsPerStrip,
                useDeflate = cleanOptions.tiffDeflateCompression,
                iccProfileBytes = iccProfileBytes
            ).use { tiffWriter ->
                val sessionRes = offscreenTileRenderer.withExportSession(budget = budget) { session ->
                    val compiledPlan = session.compileGraphPlan(
                        editGraph = preparedGraph,
                        fullImageWidth = outW,
                        fullImageHeight = outH
                    )
                    var completedTiles = 0
                    for (stripIdx in 0 until stripCount) {
                        coroutineContext.ensureActive()
                        val stripTop = stripIdx * rowsPerStrip
                        val stripRows = min(rowsPerStrip, outH - stripTop)
                        val stripBottom = stripTop + stripRows

                        for (col in 0 until cols) {
                            coroutineContext.ensureActive()
                            val coreLeft = col * tileWidth
                            val coreRight = min(coreLeft + tileWidth, outW)
                            val coreRect = PixelRect(coreLeft, stripTop, coreRight, stripBottom)
                            val padL = (coreLeft - haloPx).coerceAtLeast(0)
                            val padT = (stripTop - haloPx).coerceAtLeast(0)
                            val padR = (coreRight + haloPx).coerceAtMost(outW)
                            val padB = (stripBottom + haloPx).coerceAtMost(outH)
                            val paddedRect = PixelRect(padL, padT, padR, padB)
                            val tileSpec = com.example.core.gpu.ImageTileSpec(
                                tileIndex = completedTiles,
                                row = stripIdx,
                                col = col,
                                coreRect = coreRect,
                                paddedRect = paddedRect
                            )

                            val outTileUvLeft = (paddedRect.left / outW.toFloat()).coerceIn(0f, 1f)
                            val outTileUvTop = (paddedRect.top / outH.toFloat()).coerceIn(0f, 1f)
                            val outTileUvW = (paddedRect.width / outW.toFloat()).coerceIn(1e-4f, 1f)
                            val outTileUvH = (paddedRect.height / outH.toFloat()).coerceIn(1e-4f, 1f)

                            val tileMapping = computeSourceMapping(
                                sourceWidth = sourceInfo.orientedWidth,
                                sourceHeight = sourceInfo.orientedHeight,
                                outWidth = outW,
                                outHeight = outH,
                                paddedOutRect = paddedRect,
                                outTileUvLeft = outTileUvLeft,
                                outTileUvTop = outTileUvTop,
                                outTileUvWidth = outTileUvW,
                                outTileUvHeight = outTileUvH,
                                geomPayload = activeGeomPayload
                            )

                            var srcBitmap: Bitmap? = null
                            try {
                                val srcLinear = withContext(dispatchers.io) {
                                    regionSource.decodeOrientedLinearRegion(tileMapping.srcRect, maxTexSize)
                                }
                                if (srcLinear == null) {
                                    srcBitmap = withContext(dispatchers.io) {
                                        regionSource.decodeOrientedRegion(tileMapping.srcRect, maxTexSize)
                                    }
                                }
                                coroutineContext.ensureActive()
                                if (srcLinear == null && srcBitmap == null) {
                                    return@withExportSession AppResult.Error(
                                        message = "Failed to decode tile ${completedTiles + 1} for 16-bit TIFF export.",
                                        reason = ErrorReason.CORRUPTED_IMAGE
                                    )
                                }

                                val rgbRes = session.renderTileToU16Rgb(
                                    sourceBitmap = srcBitmap,
                                    sourceLinear = srcLinear,
                                    tileSpec = tileSpec,
                                    transform = colorTransform,
                                    preferHalfFloat16Bit = preferHalfFloat,
                                    editGraph = preparedGraph,
                                    compiledPlanOverride = compiledPlan,
                                    fullOutputWidth = outW,
                                    fullOutputHeight = outH,
                                    geomSourceWindowUv = tileMapping.geomSourceWindow,
                                    sourceCropUv = tileMapping.sourceCropUv,
                                    healSourceRegionProvider = tiffHealProvider
                                )
                                when (rgbRes) {
                                    is AppResult.Success -> {
                                        val tileRgb = rgbRes.data
                                        val coreW = coreRect.width
                                        val tileRowStride = coreW * 3
                                        val stripRowStride = outW * 3
                                        for (ry in 0 until stripRows) {
                                            val srcOff = ry * tileRowStride
                                            val dstOff = ry * stripRowStride + coreLeft * 3
                                            System.arraycopy(tileRgb, srcOff, stripBuffer, dstOff, tileRowStride)
                                        }
                                    }
                                    is AppResult.Error -> return@withExportSession rgbRes
                                    AppResult.Loading -> Unit
                                }
                            } finally {
                                recycleSafely(srcBitmap)
                            }

                            completedTiles++
                            onProgress(
                                ExportProgressState(
                                    phase = ExportPhase.RENDERING_TILES,
                                    completedTiles = completedTiles,
                                    totalTiles = totalTiles,
                                    statusMessage = "Writing TIFF strip ${stripIdx + 1}/$stripCount…"
                                )
                            )
                            if (completedTiles < totalTiles) {
                                val cooldownMs = AiThermalPolicy.computeExportInterTileCooldownMs(
                                    thermalSnapshot = thermalStatusProvider.currentSnapshot(),
                                    memoryTier = liveTier,
                                    hasActiveAiUpscaleOrRestore = hasActiveAiNode
                                )
                                if (cooldownMs > 0L) delay(cooldownMs)
                            }
                        }

                        // Flush completed horizontal strip straight to disk (with optional Deflate)
                        withContext(dispatchers.io) {
                            tiffWriter.writeStripU16(stripBuffer, stripRows)
                        }
                    }
                    AppResult.Success(Unit)
                }
                if (sessionRes is AppResult.Error) return sessionRes
                withContext(dispatchers.io) { tiffWriter.finish() }
            }

            coroutineContext.ensureActive()
            onProgress(
                ExportProgressState(
                    phase = ExportPhase.ENCODING,
                    completedTiles = totalTiles,
                    totalTiles = totalTiles,
                    statusMessage = "Saving 16-bit TIFF…"
                )
            )
            val suggestedName = ExportPlanner.buildSuggestedFileName(
                sourceDisplayName = sourceDisplayName,
                options = cleanOptions,
                itemSequence = itemSequence,
                timestampMillis = namingTimestampMillis
            )
            writerTransferred = true
            when (destinationMode) {
                ExportDestinationMode.MEDIA_STORE_GALLERY -> exportFileWriter.writePreEncodedTempFileToMediaStore(
                    tempFile = tempTiffFile,
                    outputWidth = outW,
                    outputHeight = outH,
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
                    exportFileWriter.writePreEncodedTempFileToSafUri(
                        tempFile = tempTiffFile,
                        outputWidth = outW,
                        outputHeight = outH,
                        destinationUri = dest,
                        options = cleanOptions,
                        startTimeMillis = startTimeMs
                    )
                }
            }
        } finally {
            if (!writerTransferred) {
                runCatching { tempTiffFile.delete() }
            }
        }
    }

    private fun buildHealSourceRegionProvider(
        regionSource: ExportSourceAccessor,
        sourceInfo: ProbedSourceInfo,
        outWidth: Int,
        outHeight: Int,
        geomPayload: CompiledGeometryPayload?
    ): HealSourceRegionProvider = HealSourceRegionProvider { requestedOutRect, maxTargetDimension ->
        val outW = outWidth.coerceAtLeast(1).toFloat()
        val outH = outHeight.coerceAtLeast(1).toFloat()
        val mapping = computeSourceMapping(
            sourceWidth = sourceInfo.orientedWidth,
            sourceHeight = sourceInfo.orientedHeight,
            outWidth = outWidth,
            outHeight = outHeight,
            paddedOutRect = requestedOutRect,
            outTileUvLeft = (requestedOutRect.left / outW).coerceIn(0f, 1f),
            outTileUvTop = (requestedOutRect.top / outH).coerceIn(0f, 1f),
            outTileUvWidth = (requestedOutRect.width / outW).coerceIn(1e-4f, 1f),
            outTileUvHeight = (requestedOutRect.height / outH).coerceIn(1e-4f, 1f),
            geomPayload = geomPayload
        )
        val linear = withContext(dispatchers.io) {
            regionSource.decodeOrientedLinearRegion(
                orientedRect = mapping.srcRect,
                maxTargetDimension = maxTargetDimension
            )
        }
        if (linear != null) {
            HealSourceRegion(
                sourceLinear = linear,
                geomSourceWindowUv = mapping.geomSourceWindow,
                sourceCropUv = mapping.sourceCropUv
            )
        } else {
            val bmp = withContext(dispatchers.io) {
                regionSource.decodeOrientedRegion(
                    orientedRect = mapping.srcRect,
                    maxTargetDimension = maxTargetDimension
                )
            } ?: return@HealSourceRegionProvider null
            HealSourceRegion(
                sourceBitmap = bmp,
                geomSourceWindowUv = mapping.geomSourceWindow,
                sourceCropUv = mapping.sourceCropUv
            )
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
            val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return@runCatching null
            applyExifOrientationToBitmap(decoded, readExifOrientation(uri))
        }
    }.getOrNull()

    private suspend fun probeSourceImage(uri: Uri): AppResult<ProbedSourceInfo> {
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

        if (validated.format.isRaw && validated.format != ImageFormat.DNG && RawNativeAvailability.isAvailable) {
            val ext = validated.displayName.substringAfterLast('.', validated.format.name.lowercase()).lowercase()
            val libRaw = LibRawDecoder(cacheRootDir = context.cacheDir)
            val probeRes = libRaw.withTempRawFile(
                extension = ext,
                openStream = { context.contentResolver.openInputStream(uri) }
            ) { tmpFile ->
                val p = JniLibRawBridge.probeFile(tmpFile.absolutePath)
                if (p.isSuccess && p.width > 0 && p.height > 0) {
                    AppResult.Success(p)
                } else {
                    AppResult.Error("LibRaw probe unavailable", reason = ErrorReason.CORRUPTED_IMAGE)
                }
            }
            val lrProbe = (probeRes as? AppResult.Success)?.data
            if (lrProbe != null) {
                val lrOri = LibRawMetadataMapper.libRawFlipToExifOrientation(lrProbe.flip)
                val (lrOrientedW, lrOrientedH) = ExifRegionMapper.orientedDimensions(lrProbe.width, lrProbe.height, lrOri)
                return AppResult.Success(
                    ProbedSourceInfo(
                        format = validated.format,
                        rawWidth = lrProbe.width.coerceAtLeast(1),
                        rawHeight = lrProbe.height.coerceAtLeast(1),
                        orientedWidth = lrOrientedW.coerceAtLeast(1),
                        orientedHeight = lrOrientedH.coerceAtLeast(1),
                        exifOrientation = lrOri,
                        inputProfile = InputColorProfile.RAW_LINEAR,
                        displayName = validated.displayName,
                        libRawProbe = lrProbe
                    )
                )
            }
        }

        if (orientedW <= 0 || orientedH <= 0) {
            return AppResult.Error(
                message = "Unable to read image dimensions for export.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        if (validated.format == ImageFormat.DNG) {
            val dngProbe = runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val reader = FileChannelRandomAccessReader(fis.channel)
                        when (val parsed = com.example.core.imaging.raw.DngIfdParser.parse(reader)) {
                            is AppResult.Success -> parsed.data
                            else -> null
                        }
                    }
                }
            }.getOrNull()
            if (dngProbe != null) {
                return AppResult.Success(
                    ProbedSourceInfo(
                        format = ImageFormat.DNG,
                        rawWidth = dngProbe.effectiveWidth,
                        rawHeight = dngProbe.effectiveHeight,
                        orientedWidth = dngProbe.orientedCropWidth.coerceAtLeast(1),
                        orientedHeight = dngProbe.orientedCropHeight.coerceAtLeast(1),
                        exifOrientation = dngProbe.orientation,
                        inputProfile = InputColorProfile.RAW_LINEAR,
                        dngMetadata = dngProbe,
                        displayName = validated.displayName
                    )
                )
            }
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
                inputProfile = inputProfile,
                displayName = validated.displayName
            )
        )
    }

    private suspend fun openSourceAccessor(
        uri: Uri,
        info: ProbedSourceInfo,
        fallbackMaxDim: Int = 4096,
        memoryTier: MemoryPressureTier = MemoryPressureTier.NONE
    ): ExportSourceAccessor {
        if (info.format == ImageFormat.DNG && info.dngMetadata != null) {
            val rawAccessor = runCatching {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return@runCatching null
                val fis = FileInputStream(pfd.fileDescriptor)
                val reader = FileChannelRandomAccessReader(fis.channel)
                if (info.dngMetadata.isLinearDng) {
                    val linearDecoder = com.example.core.imaging.raw.DngLinearRawDecoder(
                        reader = reader,
                        metadata = info.dngMetadata,
                        cacheRootDir = context.cacheDir
                    )
                    LinearRawDngExportAccessor(pfd, fis, linearDecoder, info)
                } else {
                    val opened = DngRawDecoder.open(reader)
                    if (opened is AppResult.Success) {
                        DngRawExportAccessor(pfd, fis, opened.data, info)
                    } else {
                        runCatching { fis.close() }
                        runCatching { pfd.close() }
                        null
                    }
                }
            }.getOrNull()
            if (rawAccessor != null) return rawAccessor
        }
        if (info.format.isRaw && info.format != ImageFormat.DNG && info.libRawProbe != null && RawNativeAvailability.isAvailable) {
            return LibRawExportAccessor(
                uri = uri,
                info = info,
                fallbackMaxDim = fallbackMaxDim.coerceIn(1024, 4096),
                memoryTier = memoryTier
            )
        }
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
            val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return@runCatching null
            applyExifOrientationToBitmap(decoded, readExifOrientation(uri))
        }
    }.getOrNull()

    private fun readExifOrientation(uri: Uri): Int = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }
    }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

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

    private fun cropOwnedTileBitmap(src: Bitmap, left: Int, top: Int, width: Int, height: Int): Bitmap? =
        runCatching {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val cropped = Bitmap.createBitmap(src, left, top, w, h)
            if (cropped === src) {
                src.copy(src.config ?: Bitmap.Config.ARGB_8888, false)
            } else {
                cropped
            }
        }.getOrNull()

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
        val inputProfile: InputColorProfile,
        val dngMetadata: DngMetadata? = null,
        val displayName: String = "",
        val libRawProbe: RawNativeProbeData? = null
    )

    private interface ExportSourceAccessor : AutoCloseable {
        suspend fun decodeOrientedLinearRegion(orientedRect: PixelRect, maxTargetDimension: Int): LinearRgba16FBuffer? = null
        suspend fun decodeOrientedRegion(orientedRect: PixelRect, maxTargetDimension: Int): Bitmap?
    }

    private inner class DngRawExportAccessor(
        private val pfd: android.os.ParcelFileDescriptor,
        private val fis: FileInputStream,
        private val decoder: DngRawDecoder,
        private val info: ProbedSourceInfo
    ) : ExportSourceAccessor {

        private val developParams = RawColorMath.buildDevelopParams(decoder.metadata)

        override suspend fun decodeOrientedLinearRegion(
            orientedRect: PixelRect,
            maxTargetDimension: Int
        ): LinearRgba16FBuffer? {
            val meta = decoder.metadata
            val cropW = meta.effectiveWidth
            val cropH = meta.effectiveHeight
            val cropX0 = meta.defaultCropOriginX.roundToInt().coerceIn(0, meta.activeArea.width - 1)
            val cropY0 = meta.defaultCropOriginY.roundToInt().coerceIn(0, meta.activeArea.height - 1)

            val rawRect = ExifRegionMapper.orientedRectToRawRect(
                orientedRect = orientedRect,
                rawWidth = cropW,
                rawHeight = cropH,
                exifOrientation = meta.orientation
            )
            // Pad by 2px for Malvar-He-Cutler demosaic halo and align origin to even Bayer parity
            val padL = (cropX0 + rawRect.left - 2).coerceIn(0, meta.activeArea.width - 1) and 1.inv()
            val padT = (cropY0 + rawRect.top - 2).coerceIn(0, meta.activeArea.height - 1) and 1.inv()
            val padR = (cropX0 + rawRect.right + 2).coerceIn(padL + 1, meta.activeArea.width)
            val padB = (cropY0 + rawRect.bottom + 2).coerceIn(padT + 1, meta.activeArea.height)

            val regionRes = decoder.decodeBayerRegion(
                activeLeft = padL,
                activeTop = padT,
                activeRight = padR,
                activeBottom = padB,
                alignEvenParity = true
            )
            val bayer = (regionRes as? AppResult.Success)?.data ?: return null
            val fullLinear = RawColorMath.demosaicToLinearRgba16F(
                region = bayer,
                params = developParams,
                orientation = 1 // apply exact target orientation cropping below
            )

            // Crop exact unpadded sub-rect and apply orientation mapping
            val subL = (cropX0 + rawRect.left - bayer.originX).coerceIn(0, fullLinear.width - 1)
            val subT = (cropY0 + rawRect.top - bayer.originY).coerceIn(0, fullLinear.height - 1)
            val subW = rawRect.width.coerceIn(1, fullLinear.width - subL)
            val subH = rawRect.height.coerceIn(1, fullLinear.height - subT)
            val swaps = DngMetadata.swapsAxes(meta.orientation)
            val dstW = if (swaps) subH else subW
            val dstH = if (swaps) subW else subH
            val out = LinearRgba16FBuffer.allocateDirect(dstW, dstH)
            val srcBuf = fullLinear.halfFloatRgba
            val dstBuf = out.halfFloatRgba

            for (sy in 0 until subH) {
                for (sx in 0 until subW) {
                    val srcIdx = ((subT + sy) * fullLinear.width + (subL + sx)) * 4
                    val (dx, dy) = when (meta.orientation) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> (subH - 1 - sy) to sx
                        ExifInterface.ORIENTATION_ROTATE_180 -> (subW - 1 - sx) to (subH - 1 - sy)
                        ExifInterface.ORIENTATION_ROTATE_270 -> sy to (subW - 1 - sx)
                        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> (subW - 1 - sx) to sy
                        ExifInterface.ORIENTATION_FLIP_VERTICAL -> sx to (subH - 1 - sy)
                        ExifInterface.ORIENTATION_TRANSPOSE -> sy to sx
                        ExifInterface.ORIENTATION_TRANSVERSE -> (subH - 1 - sy) to (subW - 1 - sx)
                        else -> sx to sy
                    }
                    val dstIdx = (dy * dstW + dx) * 4
                    dstBuf.put(dstIdx, srcBuf.get(srcIdx))
                    dstBuf.put(dstIdx + 1, srcBuf.get(srcIdx + 1))
                    dstBuf.put(dstIdx + 2, srcBuf.get(srcIdx + 2))
                    dstBuf.put(dstIdx + 3, srcBuf.get(srcIdx + 3))
                }
            }
            dstBuf.position(0)
            return out
        }

        override suspend fun decodeOrientedRegion(orientedRect: PixelRect, maxTargetDimension: Int): Bitmap? = null

        override fun close() {
            runCatching { fis.close() }
            runCatching { pfd.close() }
        }
    }

    private inner class LinearRawDngExportAccessor(
        private val pfd: android.os.ParcelFileDescriptor,
        private val fis: FileInputStream,
        private val decoder: com.example.core.imaging.raw.DngLinearRawDecoder,
        private val info: ProbedSourceInfo
    ) : ExportSourceAccessor {

        private var cachePrepared = false

        override suspend fun decodeOrientedLinearRegion(
            orientedRect: PixelRect,
            maxTargetDimension: Int
        ): LinearRgba16FBuffer? {
            if (!cachePrepared) {
                cachePrepared = true
                if (!decoder.metadata.isRandomAccessFriendly) {
                    val res = decoder.ensureMmapCacheIfNeeded()
                    if (res is AppResult.Error) return null
                }
            }
            val meta = decoder.metadata
            val cropW = meta.effectiveWidth
            val cropH = meta.effectiveHeight
            val cropX0 = meta.defaultCropOriginX.roundToInt().coerceIn(0, meta.activeArea.width - 1)
            val cropY0 = meta.defaultCropOriginY.roundToInt().coerceIn(0, meta.activeArea.height - 1)

            val rawRect = ExifRegionMapper.orientedRectToRawRect(
                orientedRect = orientedRect,
                rawWidth = cropW,
                rawHeight = cropH,
                exifOrientation = meta.orientation
            )
            val regionRes = decoder.decodeLinearRegionToRgba16F(
                activeLeft = cropX0 + rawRect.left,
                activeTop = cropY0 + rawRect.top,
                activeRight = cropX0 + rawRect.right,
                activeBottom = cropY0 + rawRect.bottom,
                target = DisplayColorTarget.SRGB_DISPLAY,
                applyCameraToneCurve = false,
                orientation = meta.orientation
            )
            return (regionRes as? AppResult.Success)?.data
        }

        override suspend fun decodeOrientedRegion(orientedRect: PixelRect, maxTargetDimension: Int): Bitmap? = null

        override fun close() {
            runCatching { decoder.close() }
            runCatching { fis.close() }
            runCatching { pfd.close() }
        }
    }

    private inner class RegionDecoderAccessor(
        private val decoder: BitmapRegionDecoder,
        private val info: ProbedSourceInfo
    ) : ExportSourceAccessor {

        override suspend fun decodeOrientedRegion(orientedRect: PixelRect, maxTargetDimension: Int): Bitmap? {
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

            return applyExifOrientationToBitmap(rawBmp, info.exifOrientation)
        }

        override fun close() {
            runCatching { decoder.recycle() }
        }
    }

    private inner class LibRawExportAccessor(
        private val uri: Uri,
        private val info: ProbedSourceInfo,
        private val fallbackMaxDim: Int,
        private val memoryTier: MemoryPressureTier
    ) : ExportSourceAccessor {

        private var initialized = false
        private var bayerOutput: LibRawDecodedOutput.Bayer? = null
        private var bayerParams: RawColorMath.RawDevelopParams? = null
        private var linearOutput: LibRawDecodedOutput.LinearRgb16? = null
        private var fallbackBitmap: Bitmap? = null

        private suspend fun ensureDecoded() {
            if (initialized) return
            initialized = true
            val ext = info.displayName.substringAfterLast('.', info.format.name.lowercase()).lowercase()
            val libRaw = LibRawDecoder(cacheRootDir = context.cacheDir)
            val res = libRaw.withTempRawFile(
                extension = ext,
                openStream = { context.contentResolver.openInputStream(uri) }
            ) { tmpFile ->
                libRaw.decodeFromFile(
                    filePath = tmpFile.absolutePath,
                    memoryTier = memoryTier
                )
            }
            when (res) {
                is AppResult.Success -> when (val out = res.data) {
                    is LibRawDecodedOutput.Bayer -> {
                        bayerOutput = out
                        bayerParams = RawColorMath.buildDevelopParams(out.metadata)
                    }
                    is LibRawDecodedOutput.LinearRgb16 -> {
                        linearOutput = out
                    }
                }
                is AppResult.Error -> {
                    fallbackBitmap = decodeFullOrientedFallback(uri, fallbackMaxDim)
                }
                AppResult.Loading -> {
                    fallbackBitmap = decodeFullOrientedFallback(uri, fallbackMaxDim)
                }
            }
        }

        override suspend fun decodeOrientedLinearRegion(
            orientedRect: PixelRect,
            maxTargetDimension: Int
        ): LinearRgba16FBuffer? {
            ensureDecoded()
            val bayer = bayerOutput
            val params = bayerParams
            if (bayer != null && params != null) {
                val srcW = bayer.region.width
                val srcH = bayer.region.height
                val rawRect = ExifRegionMapper.orientedRectToRawRect(
                    orientedRect = orientedRect,
                    rawWidth = srcW,
                    rawHeight = srcH,
                    exifOrientation = bayer.orientation
                )
                val padL = (rawRect.left - 2).coerceIn(0, srcW - 1) and 1.inv()
                val padT = (rawRect.top - 2).coerceIn(0, srcH - 1) and 1.inv()
                val padR = (rawRect.right + 2).coerceIn(padL + 1, srcW)
                val padB = (rawRect.bottom + 2).coerceIn(padT + 1, srcH)
                val padW = (padR - padL).coerceAtLeast(1)
                val padH = (padB - padT).coerceAtLeast(1)
                val tileSamples = ShortArray(padW * padH)
                for (y in 0 until padH) {
                    System.arraycopy(bayer.region.samples, (padT + y) * srcW + padL, tileSamples, y * padW, padW)
                }
                val tileRegion = RawBayerRegion(padW, padH, padL, padT, tileSamples)
                val demosaiced = RawColorMath.demosaicToLinearRgba16F(
                    region = tileRegion,
                    params = params,
                    orientation = 1,
                    useMalvarHeCutler = true
                )
                val subL = (rawRect.left - padL).coerceIn(0, demosaiced.width - 1)
                val subT = (rawRect.top - padT).coerceIn(0, demosaiced.height - 1)
                val subW = rawRect.width.coerceIn(1, demosaiced.width - subL)
                val subH = rawRect.height.coerceIn(1, demosaiced.height - subT)
                val swaps = DngMetadata.swapsAxes(bayer.orientation)
                val dstW = if (swaps) subH else subW
                val dstH = if (swaps) subW else subH
                val out = LinearRgba16FBuffer.allocateDirect(dstW, dstH)
                val srcBuf = demosaiced.halfFloatRgba
                val dstBuf = out.halfFloatRgba
                for (sy in 0 until subH) {
                    for (sx in 0 until subW) {
                        val srcIdx = ((subT + sy) * demosaiced.width + (subL + sx)) * 4
                        val (dx, dy) = mapOrientedCoords(sx, sy, subW, subH, bayer.orientation)
                        val dstIdx = (dy * dstW + dx) * 4
                        dstBuf.put(dstIdx, srcBuf.get(srcIdx))
                        dstBuf.put(dstIdx + 1, srcBuf.get(srcIdx + 1))
                        dstBuf.put(dstIdx + 2, srcBuf.get(srcIdx + 2))
                        dstBuf.put(dstIdx + 3, srcBuf.get(srcIdx + 3))
                    }
                }
                dstBuf.position(0)
                return out
            }

            val lin = linearOutput ?: return null
            val rawRect = ExifRegionMapper.orientedRectToRawRect(
                orientedRect = orientedRect,
                rawWidth = lin.width,
                rawHeight = lin.height,
                exifOrientation = lin.orientation
            )
            val subL = rawRect.left.coerceIn(0, lin.width - 1)
            val subT = rawRect.top.coerceIn(0, lin.height - 1)
            val subW = rawRect.width.coerceIn(1, lin.width - subL)
            val subH = rawRect.height.coerceIn(1, lin.height - subT)
            val swaps = DngMetadata.swapsAxes(lin.orientation)
            val dstW = if (swaps) subH else subW
            val dstH = if (swaps) subW else subH
            val out = LinearRgba16FBuffer.allocateDirect(dstW, dstH)
            val dst = out.halfFloatRgba
            val oneHalf = HalfFloatCodec.floatToHalf(1f)
            val inv65535 = 1f / 65535f
            for (sy in 0 until subH) {
                val srcRow = (subT + sy) * lin.width
                for (sx in 0 until subW) {
                    val sIdx = (srcRow + subL + sx) * 3
                    val r = (lin.rgb16[sIdx].toInt() and 0xFFFF) * inv65535
                    val g = (lin.rgb16[sIdx + 1].toInt() and 0xFFFF) * inv65535
                    val b = (lin.rgb16[sIdx + 2].toInt() and 0xFFFF) * inv65535
                    val (dx, dy) = mapOrientedCoords(sx, sy, subW, subH, lin.orientation)
                    val dIdx = (dy * dstW + dx) * 4
                    dst.put(dIdx, HalfFloatCodec.floatToHalf(r))
                    dst.put(dIdx + 1, HalfFloatCodec.floatToHalf(g))
                    dst.put(dIdx + 2, HalfFloatCodec.floatToHalf(b))
                    dst.put(dIdx + 3, oneHalf)
                }
            }
            dst.position(0)
            return out
        }

        override suspend fun decodeOrientedRegion(orientedRect: PixelRect, maxTargetDimension: Int): Bitmap? {
            ensureDecoded()
            val src = fallbackBitmap ?: return null
            if (src.isRecycled) return null
            val scaleX = src.width.toFloat() / info.orientedWidth.coerceAtLeast(1).toFloat()
            val scaleY = src.height.toFloat() / info.orientedHeight.coerceAtLeast(1).toFloat()
            val l = (orientedRect.left * scaleX).toInt().coerceIn(0, src.width - 1)
            val t = (orientedRect.top * scaleY).toInt().coerceIn(0, src.height - 1)
            val r = ceil(orientedRect.right * scaleX.toDouble()).toInt().coerceIn(l + 1, src.width)
            val b = ceil(orientedRect.bottom * scaleY.toDouble()).toInt().coerceIn(t + 1, src.height)
            return cropOwnedTileBitmap(src, l, t, r - l, b - t)
        }

        private fun mapOrientedCoords(sx: Int, sy: Int, subW: Int, subH: Int, orientation: Int): Pair<Int, Int> =
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> (subH - 1 - sy) to sx
                ExifInterface.ORIENTATION_ROTATE_180 -> (subW - 1 - sx) to (subH - 1 - sy)
                ExifInterface.ORIENTATION_ROTATE_270 -> sy to (subW - 1 - sx)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> (subW - 1 - sx) to sy
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> sx to (subH - 1 - sy)
                ExifInterface.ORIENTATION_TRANSPOSE -> sy to sx
                ExifInterface.ORIENTATION_TRANSVERSE -> (subH - 1 - sy) to (subW - 1 - sx)
                else -> sx to sy
            }

        override fun close() {
            bayerOutput = null
            bayerParams = null
            linearOutput = null
            recycleSafely(fallbackBitmap)
            fallbackBitmap = null
        }
    }

    private inner class FullBitmapFallbackAccessor(
        private val fullBitmap: Bitmap?,
        private val info: ProbedSourceInfo
    ) : ExportSourceAccessor {

        override suspend fun decodeOrientedRegion(orientedRect: PixelRect, maxTargetDimension: Int): Bitmap? {
            val src = fullBitmap ?: return null
            if (src.isRecycled) return null
            val scaleX = src.width.toFloat() / info.orientedWidth.coerceAtLeast(1).toFloat()
            val scaleY = src.height.toFloat() / info.orientedHeight.coerceAtLeast(1).toFloat()
            val l = (orientedRect.left * scaleX).toInt().coerceIn(0, src.width - 1)
            val t = (orientedRect.top * scaleY).toInt().coerceIn(0, src.height - 1)
            val r = ceil(orientedRect.right * scaleX.toDouble()).toInt().coerceIn(l + 1, src.width)
            val b = ceil(orientedRect.bottom * scaleY.toDouble()).toInt().coerceIn(t + 1, src.height)
            return cropOwnedTileBitmap(src, l, t, r - l, b - t)
        }

        override fun close() {
            recycleSafely(fullBitmap)
        }
    }

    companion object {
        internal fun applyExifOrientationToBitmap(bitmap: Bitmap, orientation: Int): Bitmap {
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
                if (transformed !== bitmap && !bitmap.isRecycled) {
                    runCatching { bitmap.recycle() }
                }
                transformed
            }.getOrDefault(bitmap)
        }

        internal fun isFullSourceCrop(
            srcWidth: Int,
            srcHeight: Int,
            left: Int,
            top: Int,
            cropWidth: Int,
            cropHeight: Int
        ): Boolean = left == 0 && top == 0 && cropWidth == srcWidth && cropHeight == srcHeight

        fun detectUnsupportedTiff16Features(graph: EditGraph, options: ExportOptions): List<String> = buildList {
            val clean = options.sanitized()
            val frameNode = graph.nodes.firstOrNull { it.kind == EditNodeKind.FRAME_BORDER && it.isEnabled }
            if (frameNode != null && frameNode.clampedOpacity > 0.001f && !FrameBorderParams.fromNode(frameNode).isNeutral()) {
                add("Frames")
            }
            if (CanvasExpandEngine.activeExpandParams(graph) != null) {
                add("Canvas expand")
            }
            val textNode = graph.nodes.firstOrNull { it.kind == EditNodeKind.TEXT_OVERLAY && it.isEnabled }
            if (textNode != null && textNode.clampedOpacity > 0.001f && TextOverlayCodec.itemsFromNode(textNode).isNotEmpty()) {
                add("Text overlays")
            }
            val tw = clean.targetWidthPx
            val th = clean.targetHeightPx
            if (tw != null && th != null && tw > 0 && th > 0) {
                add("Social/fit resize")
            }
            if (clean.outputSharpeningEnabled) {
                add("Output sharpening")
            }
            if (clean.watermark.isActive) {
                add("Watermark")
            }
        }
    }
}
