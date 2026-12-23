package com.example.core.ai

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A single overlapping tile region for chunked AI/DSP restoration inference.
 */
data class AiRestoreTile(
    val index: Int,
    val row: Int,
    val col: Int,
    val coreLeft: Int,
    val coreTop: Int,
    val coreWidth: Int,
    val coreHeight: Int,
    val paddedLeft: Int,
    val paddedTop: Int,
    val paddedWidth: Int,
    val paddedHeight: Int
) {
    val coreRight: Int get() = coreLeft + coreWidth
    val coreBottom: Int get() = coreTop + coreHeight
    val paddedRight: Int get() = paddedLeft + paddedWidth
    val paddedBottom: Int get() = paddedTop + paddedHeight
}

/**
 * Pure-Kotlin float RGB buffer (`width * height * 3`) used for deterministic tiled inference
 * and unit testing without Android `Bitmap` dependencies.
 */
class FloatRgbImage(
    val width: Int,
    val height: Int,
    val rgb: FloatArray = FloatArray(width * height * 3)
) {
    init {
        require(width > 0 && height > 0) { "Image dimensions must be positive" }
        require(rgb.size == width * height * 3) { "RGB buffer length mismatch" }
    }
}

data class AiTileProcessingStats(
    val totalTiles: Int,
    val processedTiles: Int,
    val delegate: AiDelegateType,
    val maxAbsoluteDelta: Float,
    val hadNonFiniteSanitized: Boolean,
    val outputWidth: Int = 0,
    val outputHeight: Int = 0,
    val scaleFactor: Int = 1,
    val mode: AiRestoreMode = AiRestoreMode.BALANCED,
    val usedMlModel: Boolean = false,
    val engineLabel: String = AiRuntimeManager.CLASSIC_FALLBACK_LABEL,
    val skippedTiles: Int = 0,
    val abortedForThermal: Boolean = false,
    val thermalNotice: String? = null
)

/**
 * Tiled/pyramid chunked restoration, 2x/4x super-resolution upscaling, and guarded face/detail
 * restoration engine with Hann/raised-cosine overlap feathering so adjacent tiles blend with
 * zero seams and exact normalized weights summing to 1.0.
 */
object TiledAiInferenceEngine {

    const val MAX_UPSCALE_OUTPUT_EDGE_PX = 4096

    /**
     * Times a single tile through the same execution path used by [executeForMode] so the UI can
     * extrapolate ETA ("About X min. Continue?") before committing to a long multi-tile pass.
     */
    fun benchmarkSingleTile(
        source: FloatRgbImage,
        params: AiRestorationParams,
        handle: AiModelHandle,
        tileCoreSize: Int = 192,
        haloPx: Int = 16
    ): Long {
        val clean = params.sanitized()
        val tensorHandle = handle as? TensorAiModelHandle
        val effCore = tensorHandle?.manifestEntry?.coreTileSize()?.coerceAtMost(tileCoreSize) ?: tileCoreSize
        val effHalo = tensorHandle?.manifestEntry?.overlap?.coerceAtLeast(haloPx) ?: haloPx
        val tile = planTiles(source.width, source.height, effCore, effHalo).firstOrNull() ?: return 0L
        val inLen = tile.paddedWidth * tile.paddedHeight * 3
        val scratchIn = FloatArray(inLen)
        val scratchOut = FloatArray(inLen)
        for (ty in 0 until tile.paddedHeight) {
            val srcRow = ((tile.paddedTop + ty) * source.width + tile.paddedLeft) * 3
            val dstRow = ty * tile.paddedWidth * 3
            for (tx in 0 until tile.paddedWidth) {
                val si = srcRow + tx * 3
                val di = dstRow + tx * 3
                scratchIn[di] = sanitizeChannel(source.rgb[si])
                scratchIn[di + 1] = sanitizeChannel(source.rgb[si + 1])
                scratchIn[di + 2] = sanitizeChannel(source.rgb[si + 2])
            }
        }
        val startNs = System.nanoTime()
        if (tensorHandle != null) {
            tensorHandle.runImageTile(FloatRgbImage(tile.paddedWidth, tile.paddedHeight, scratchIn))
        } else if (clean.mode.isUpscale) {
            val outW = tile.paddedWidth * 2
            val outH = tile.paddedHeight * 2
            SuperResUpscaleKernel.upscaleTile(
                input = scratchIn,
                inW = tile.paddedWidth,
                inH = tile.paddedHeight,
                output = FloatArray(outW * outH * 3),
                outW = outW,
                outH = outH,
                deblurGain = clean.effectiveDeblurGain(),
                denoiseGain = clean.effectiveDenoiseGain(),
                detailPreserve = clean.detailPreserve
            )
        } else {
            DspFallbackRestorationKernel.processTile(
                input = scratchIn,
                output = scratchOut,
                width = tile.paddedWidth,
                height = tile.paddedHeight,
                deblurGain = clean.effectiveDeblurGain(),
                denoiseGain = clean.effectiveDenoiseGain(),
                detailPreserve = clean.detailPreserve
            )
        }
        return ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
    }

    /**
     * Single dispatch helper routing any [AiRestoreMode] to its matching tiled processor.
     */
    suspend fun executeForMode(
        source: FloatRgbImage,
        params: AiRestorationParams,
        handle: AiModelHandle,
        tileCoreSize: Int = 192,
        haloPx: Int = 16,
        maxOutputEdgePx: Int = MAX_UPSCALE_OUTPUT_EDGE_PX,
        interTileCooldownMs: Long = 0L,
        tileMaskPredicate: ((AiRestoreTile) -> Boolean)? = null,
        thermalCheckProvider: (() -> AiThermalState)? = null,
        maxOutputPixels: Long = RestoreUpscalePolicy.MAX_UPSCALE_OUTPUT_PIXELS,
        onProgress: ((completedTiles: Int, totalTiles: Int) -> Unit)? = null
    ): Pair<FloatRgbImage, AiTileProcessingStats> {
        val clean = params.sanitized()
        return when {
            clean.mode.isUpscale -> upscaleImage(
                source = source,
                params = clean,
                handle = handle,
                tileCoreSize = tileCoreSize,
                haloPx = haloPx,
                maxOutputEdgePx = maxOutputEdgePx,
                interTileCooldownMs = interTileCooldownMs,
                tileMaskPredicate = tileMaskPredicate,
                thermalCheckProvider = thermalCheckProvider,
                maxOutputPixels = maxOutputPixels,
                onProgress = onProgress
            )
            clean.mode.isFaceRestore -> restoreFaceDetail(
                source = source,
                params = clean,
                handle = handle,
                tileCoreSize = tileCoreSize,
                haloPx = haloPx,
                interTileCooldownMs = interTileCooldownMs,
                tileMaskPredicate = tileMaskPredicate,
                thermalCheckProvider = thermalCheckProvider,
                onProgress = onProgress
            )
            else -> restoreImage(
                source = source,
                params = clean,
                handle = handle,
                tileCoreSize = tileCoreSize,
                haloPx = haloPx,
                interTileCooldownMs = interTileCooldownMs,
                tileMaskPredicate = tileMaskPredicate,
                thermalCheckProvider = thermalCheckProvider,
                onProgress = onProgress
            )
        }
    }

    /**
     * Plans a grid of overlapping tiles covering `[0, imageWidth) x [0, imageHeight)`.
     */
    fun planTiles(
        imageWidth: Int,
        imageHeight: Int,
        tileCoreSize: Int = 256,
        haloPx: Int = 24
    ): List<AiRestoreTile> {
        val safeW = imageWidth.coerceAtLeast(1)
        val safeH = imageHeight.coerceAtLeast(1)
        val safeCore = tileCoreSize.coerceAtLeast(16)
        val safeHalo = haloPx.coerceIn(0, safeCore / 2)

        val tiles = ArrayList<AiRestoreTile>()
        var row = 0
        var top = 0
        while (top < safeH) {
            val coreH = min(safeCore, safeH - top)
            var col = 0
            var left = 0
            while (left < safeW) {
                val coreW = min(safeCore, safeW - left)
                val padLeft = (left - safeHalo).coerceAtLeast(0)
                val padTop = (top - safeHalo).coerceAtLeast(0)
                val padRight = (left + coreW + safeHalo).coerceAtMost(safeW)
                val padBottom = (top + coreH + safeHalo).coerceAtMost(safeH)
                tiles.add(
                    AiRestoreTile(
                        index = tiles.size,
                        row = row,
                        col = col,
                        coreLeft = left,
                        coreTop = top,
                        coreWidth = coreW,
                        coreHeight = coreH,
                        paddedLeft = padLeft,
                        paddedTop = padTop,
                        paddedWidth = padRight - padLeft,
                        paddedHeight = padBottom - padTop
                    )
                )
                left += coreW
                col++
            }
            top += coreH
            row++
        }
        return tiles
    }

    /**
     * Computes a raised-cosine feather weight in `[0.001f, 1.0f]` for a pixel inside a padded tile.
     * Borders touching the outer image edge stay at `1.0f` so image corners never darken.
     */
    fun computeFeatherWeight1D(
        localCoord: Int,
        paddedSize: Int,
        haloStart: Int,
        haloEnd: Int
    ): Float {
        if (haloStart > 0 && localCoord < haloStart) {
            val t = (localCoord + 0.5f) / haloStart.toFloat()
            val w = 0.5f * (1f - cos(PI * t.coerceIn(0f, 1f))).toFloat()
            return w.coerceIn(0.001f, 1f)
        }
        val distFromEnd = paddedSize - 1 - localCoord
        if (haloEnd > 0 && distFromEnd < haloEnd) {
            val t = (distFromEnd + 0.5f) / haloEnd.toFloat()
            val w = 0.5f * (1f - cos(PI * t.coerceIn(0f, 1f))).toFloat()
            return w.coerceIn(0.001f, 1f)
        }
        return 1f
    }

    /**
     * Executes tiled non-destructive Deblur/Denoise restoration with cancellation checks per tile,
     * active mask/layer tile skipping, thermal abort checks, seam-free cosine overlap blending,
     * and strict NaN/Inf sanitization.
     */
    suspend fun restoreImage(
        source: FloatRgbImage,
        params: AiRestorationParams,
        handle: AiModelHandle,
        tileCoreSize: Int = 256,
        haloPx: Int = 24,
        interTileCooldownMs: Long = 0L,
        tileMaskPredicate: ((AiRestoreTile) -> Boolean)? = null,
        thermalCheckProvider: (() -> AiThermalState)? = null,
        onProgress: ((completedTiles: Int, totalTiles: Int) -> Unit)? = null
    ): Pair<FloatRgbImage, AiTileProcessingStats> {
        val cleanParams = params.sanitized()
        if (cleanParams.isNeutral()) {
            onProgress?.invoke(1, 1)
            return FloatRgbImage(source.width, source.height, source.rgb.copyOf()) to
                AiTileProcessingStats(
                    totalTiles = 1,
                    processedTiles = 1,
                    delegate = handle.delegate,
                    maxAbsoluteDelta = 0f,
                    hadNonFiniteSanitized = false,
                    outputWidth = source.width,
                    outputHeight = source.height,
                    scaleFactor = 1,
                    mode = cleanParams.mode
                )
        }

        val deblurGain = cleanParams.effectiveDeblurGain()
        val denoiseGain = cleanParams.effectiveDenoiseGain()
        val detailPreserve = cleanParams.detailPreserve
        val blend = cleanParams.effectiveBlend()
        val tensorHandle = handle as? TensorAiModelHandle
        val effCoreSize = tensorHandle?.manifestEntry?.coreTileSize()?.coerceAtMost(tileCoreSize) ?: tileCoreSize
        val effHaloPx = tensorHandle?.manifestEntry?.overlap?.coerceAtLeast(haloPx) ?: haloPx
        var ranMlTile = false

        val (img, stats) = runTiledSameScale(
            source = source,
            handle = handle,
            mode = cleanParams.mode,
            tileCoreSize = effCoreSize,
            haloPx = effHaloPx,
            interTileCooldownMs = interTileCooldownMs,
            tileMaskPredicate = tileMaskPredicate,
            thermalCheckProvider = thermalCheckProvider,
            onProgress = onProgress
        ) { input, output, w, h ->
            val mlOut = if (tensorHandle != null) {
                val len = w * h * 3
                val tileIn = if (input.size == len) input else input.copyOf(len)
                tensorHandle.runImageTile(FloatRgbImage(w, h, tileIn))
                    ?.takeIf { it.width == w && it.height == h }
            } else {
                null
            }
            if (mlOut != null) {
                ranMlTile = true
                for (i in 0 until w * h * 3) {
                    val srcV = sanitizeChannel(input[i])
                    val mlV = sanitizeChannel(mlOut.rgb[i])
                    output[i] = srcV + (mlV - srcV) * blend
                }
            } else {
                DspFallbackRestorationKernel.processTile(
                    input = input,
                    output = output,
                    width = w,
                    height = h,
                    deblurGain = deblurGain,
                    denoiseGain = denoiseGain,
                    detailPreserve = detailPreserve
                )
            }
        }
        return img to stats.copy(
            usedMlModel = ranMlTile,
            engineLabel = if (ranMlTile && tensorHandle != null) {
                tensorHandle.engineDisplayName
            } else {
                AiRuntimeManager.CLASSIC_FALLBACK_LABEL
            }
        )
    }

    /**
     * Guarded, mask-aware tiled Face/Detail restoration.
     * Applies smooth skin-luminance/chroma affinity gating and enforces `MAX_FACE_RESTORE_BLEND`
     * + `MIN_FACE_DETAIL_PRESERVE` so natural pores and micro-texture never look plastic.
     */
    suspend fun restoreFaceDetail(
        source: FloatRgbImage,
        params: AiRestorationParams,
        handle: AiModelHandle,
        tileCoreSize: Int = 256,
        haloPx: Int = 24,
        interTileCooldownMs: Long = 0L,
        tileMaskPredicate: ((AiRestoreTile) -> Boolean)? = null,
        thermalCheckProvider: (() -> AiThermalState)? = null,
        onProgress: ((completedTiles: Int, totalTiles: Int) -> Unit)? = null
    ): Pair<FloatRgbImage, AiTileProcessingStats> {
        val cleanParams = params.sanitized()
        if (cleanParams.isNeutral()) {
            onProgress?.invoke(1, 1)
            return FloatRgbImage(source.width, source.height, source.rgb.copyOf()) to
                AiTileProcessingStats(
                    totalTiles = 1,
                    processedTiles = 1,
                    delegate = handle.delegate,
                    maxAbsoluteDelta = 0f,
                    hadNonFiniteSanitized = false,
                    outputWidth = source.width,
                    outputHeight = source.height,
                    scaleFactor = 1,
                    mode = AiRestoreMode.FACE_RESTORE
                )
        }

        val guardedBlend = cleanParams.effectiveBlend().coerceAtMost(AiRestorationParams.MAX_FACE_RESTORE_BLEND)
        val detailPreserve = cleanParams.detailPreserve.coerceAtLeast(AiRestorationParams.MIN_FACE_DETAIL_PRESERVE)
        val denoiseGain = cleanParams.effectiveDenoiseGain().coerceAtMost(AiRestorationParams.MAX_FACE_DENOISE_GAIN)
        val deblurGain = cleanParams.effectiveDeblurGain()

        return runTiledSameScale(
            source = source,
            handle = handle,
            mode = AiRestoreMode.FACE_RESTORE,
            tileCoreSize = tileCoreSize,
            haloPx = haloPx,
            interTileCooldownMs = interTileCooldownMs,
            tileMaskPredicate = tileMaskPredicate,
            thermalCheckProvider = thermalCheckProvider,
            onProgress = onProgress
        ) { input, output, w, h ->
            FaceDetailRestoreKernel.processTile(
                input = input,
                output = output,
                width = w,
                height = h,
                blend = guardedBlend,
                deblurGain = deblurGain,
                denoiseGain = denoiseGain,
                detailPreserve = detailPreserve
            )
        }
    }

    /**
     * Tiled/pyramid super-resolution upscaling with Hann overlap feathering in output tile
     * coordinates, 24 MP pixel cap, and single-stage native 4x support (downscales each tile
     * to the target factor so we never allocate a full 4x image when capped or targeting 2x).
     */
    suspend fun upscaleImage(
        source: FloatRgbImage,
        params: AiRestorationParams,
        handle: AiModelHandle,
        tileCoreSize: Int = 128,
        haloPx: Int = 12,
        maxOutputEdgePx: Int = MAX_UPSCALE_OUTPUT_EDGE_PX,
        interTileCooldownMs: Long = 0L,
        tileMaskPredicate: ((AiRestoreTile) -> Boolean)? = null,
        thermalCheckProvider: (() -> AiThermalState)? = null,
        maxOutputPixels: Long = RestoreUpscalePolicy.MAX_UPSCALE_OUTPUT_PIXELS,
        onProgress: ((completedTiles: Int, totalTiles: Int) -> Unit)? = null
    ): Pair<FloatRgbImage, AiTileProcessingStats> {
        val clean = params.sanitized()
        val requestedScale = AiRestorationParams.normalizeScaleFactor(clean.effectiveScaleFactor())
        if (clean.isNeutral() || requestedScale <= 1) {
            onProgress?.invoke(1, 1)
            return FloatRgbImage(source.width, source.height, source.rgb.copyOf()) to
                AiTileProcessingStats(
                    totalTiles = 1,
                    processedTiles = 1,
                    delegate = handle.delegate,
                    maxAbsoluteDelta = 0f,
                    hadNonFiniteSanitized = false,
                    outputWidth = source.width,
                    outputHeight = source.height,
                    scaleFactor = 1,
                    mode = clean.mode
                )
        }

        val tensorHandle = handle as? TensorAiModelHandle
        val nativeModelScale = tensorHandle?.manifestEntry?.scale?.coerceAtLeast(1) ?: 1
        val pixelPlan = RestoreUpscalePolicy.computePlan(
            sourceWidth = source.width,
            sourceHeight = source.height,
            requestedScale = requestedScale,
            maxOutputPixels = maxOutputPixels
        )
        val safeMaxEdge = maxOutputEdgePx.coerceAtLeast(max(source.width, source.height))

        // Native 4x model path (e.g., realesr_general_x4v3.tflite 128x128 -> 512x512):
        // Single stage; each output tile is cropped/downscaled directly into the target buffer.
        if (nativeModelScale == 4 && tensorHandle != null) {
            val edgeScale = safeMaxEdge.toFloat() / max(source.width, source.height).toFloat()
            val appliedScale = min(pixelPlan.effectiveScaleFloat, edgeScale).coerceIn(1f, 4f)
            val targetW = (source.width * appliedScale).toInt().coerceAtLeast(source.width)
            val targetH = (source.height * appliedScale).toInt().coerceAtLeast(source.height)
            val scaleX = targetW.toFloat() / source.width.toFloat()
            val scaleY = targetH.toFloat() / source.height.toFloat()
            val effCore = tensorHandle.manifestEntry.coreTileSize().coerceAtMost(tileCoreSize)
            val effHalo = tensorHandle.manifestEntry.overlap.coerceAtLeast(haloPx)
            val tiles = planTiles(source.width, source.height, effCore, effHalo)
            val accumRgb = FloatArray(targetW * targetH * 3)
            val accumWeight = FloatArray(targetW * targetH)
            var ranMl = false
            var sanitizedAny = false
            var processed = 0
            var skipped = 0
            var abortedForThermal = false
            var thermalNotice: String? = null
            val modelInW = tensorHandle.manifestEntry.inputWidth
            val modelInH = tensorHandle.manifestEntry.inputHeight
            val deblurGain = clean.effectiveDeblurGain()
            val denoiseGain = clean.effectiveDenoiseGain()

            for (tile in tiles) {
                currentCoroutineContext().ensureActive()
                val thermal = thermalCheckProvider?.invoke()
                if (thermal == AiThermalState.SEVERE || thermal == AiThermalState.CRITICAL) {
                    abortedForThermal = true
                    thermalNotice = "Device is getting hot — stopped Restore to protect your phone."
                    break
                }

                val outTileLeft = floor(tile.paddedLeft * scaleX).toInt().coerceIn(0, targetW - 1)
                val outTileTop = floor(tile.paddedTop * scaleY).toInt().coerceIn(0, targetH - 1)
                val outTileRight = min(targetW, (tile.paddedRight * scaleX).toInt().coerceAtLeast(outTileLeft + 1))
                val outTileBottom = min(targetH, (tile.paddedBottom * scaleY).toInt().coerceAtLeast(outTileTop + 1))
                val outTileW = (outTileRight - outTileLeft).coerceAtLeast(1)
                val outTileH = (outTileBottom - outTileTop).coerceAtLeast(1)

                val shouldRun = tileMaskPredicate?.invoke(tile) ?: true
                val outTileRgb: FloatArray
                if (!shouldRun) {
                    skipped++
                    outTileRgb = bilinearSampleTileFromSource(source, tile, outTileW, outTileH)
                } else {
                    // Pad tile to exact model input size via edge replication.
                    val inBuf = FloatArray(modelInW * modelInH * 3)
                    for (py in 0 until modelInH) {
                        val srcY = (tile.paddedTop + py.coerceAtMost(tile.paddedHeight - 1)).coerceIn(0, source.height - 1)
                        for (px in 0 until modelInW) {
                            val srcX = (tile.paddedLeft + px.coerceAtMost(tile.paddedWidth - 1)).coerceIn(0, source.width - 1)
                            val si = (srcY * source.width + srcX) * 3
                            val di = (py * modelInW + px) * 3
                            val r = source.rgb[si]
                            val g = source.rgb[si + 1]
                            val b = source.rgb[si + 2]
                            if (!r.isFinite() || !g.isFinite() || !b.isFinite()) sanitizedAny = true
                            inBuf[di] = sanitizeChannel(r)
                            inBuf[di + 1] = sanitizeChannel(g)
                            inBuf[di + 2] = sanitizeChannel(b)
                        }
                    }

                    val mlOut = tensorHandle.runImageTile(FloatRgbImage(modelInW, modelInH, inBuf))
                    if (mlOut != null && mlOut.width == modelInW * 4 && mlOut.height == modelInH * 4) {
                        ranMl = true
                        val validOutW = tile.paddedWidth * 4
                        val validOutH = tile.paddedHeight * 4
                        outTileRgb = cropAndDownscaleTile(
                            src = mlOut.rgb,
                            srcStrideW = mlOut.width,
                            validW = validOutW.coerceAtMost(mlOut.width),
                            validH = validOutH.coerceAtMost(mlOut.height),
                            dstW = outTileW,
                            dstH = outTileH
                        )
                    } else {
                        val srcIn = FloatArray(tile.paddedWidth * tile.paddedHeight * 3)
                        for (ty in 0 until tile.paddedHeight) {
                            val sr = ((tile.paddedTop + ty) * source.width + tile.paddedLeft) * 3
                            val dr = ty * tile.paddedWidth * 3
                            for (tx in 0 until tile.paddedWidth * 3) {
                                srcIn[dr + tx] = sanitizeChannel(source.rgb[sr + tx])
                            }
                        }
                        outTileRgb = FloatArray(outTileW * outTileH * 3)
                        SuperResUpscaleKernel.upscaleTile(
                            input = srcIn,
                            inW = tile.paddedWidth,
                            inH = tile.paddedHeight,
                            output = outTileRgb,
                            outW = outTileW,
                            outH = outTileH,
                            deblurGain = deblurGain,
                            denoiseGain = denoiseGain,
                            detailPreserve = clean.detailPreserve
                        )
                    }
                    processed++
                }

                val haloOutL = ((tile.coreLeft - tile.paddedLeft) * scaleX).toInt()
                val haloOutT = ((tile.coreTop - tile.paddedTop) * scaleY).toInt()
                val haloOutR = ((tile.paddedRight - tile.coreRight) * scaleX).toInt()
                val haloOutB = ((tile.paddedBottom - tile.coreBottom) * scaleY).toInt()

                for (oy in 0 until outTileH) {
                    val wy = computeFeatherWeight1D(oy, outTileH, haloOutT, haloOutB)
                    val imgY = outTileTop + oy
                    for (ox in 0 until outTileW) {
                        val wx = computeFeatherWeight1D(ox, outTileW, haloOutL, haloOutR)
                        val w = wx * wy
                        val imgX = outTileLeft + ox
                        val pIdx = imgY * targetW + imgX
                        val ti = (oy * outTileW + ox) * 3
                        val ai = pIdx * 3
                        accumRgb[ai] += sanitizeChannel(outTileRgb[ti]) * w
                        accumRgb[ai + 1] += sanitizeChannel(outTileRgb[ti + 1]) * w
                        accumRgb[ai + 2] += sanitizeChannel(outTileRgb[ti + 2]) * w
                        accumWeight[pIdx] += w
                    }
                }
                onProgress?.invoke((tile.index + 1).coerceAtMost(tiles.size), tiles.size)
                if (interTileCooldownMs > 0L && tile.index < tiles.lastIndex) {
                    delay(interTileCooldownMs.coerceAtMost(AiThermalPolicy.MAX_COOLDOWN_MS))
                }
            }

            val outRgb = FloatArray(targetW * targetH * 3)
            for (py in 0 until targetH) {
                val srcY = (py / scaleY).toInt().coerceIn(0, source.height - 1)
                for (px in 0 until targetW) {
                    val pIdx = py * targetW + px
                    val w = accumWeight[pIdx]
                    val ai = pIdx * 3
                    if (w > 1e-6f && w.isFinite()) {
                        val invW = 1f / w
                        outRgb[ai] = sanitizeChannel(accumRgb[ai] * invW)
                        outRgb[ai + 1] = sanitizeChannel(accumRgb[ai + 1] * invW)
                        outRgb[ai + 2] = sanitizeChannel(accumRgb[ai + 2] * invW)
                    } else {
                        val srcX = (px / scaleX).toInt().coerceIn(0, source.width - 1)
                        val si = (srcY * source.width + srcX) * 3
                        outRgb[ai] = sanitizeChannel(source.rgb[si])
                        outRgb[ai + 1] = sanitizeChannel(source.rgb[si + 1])
                        outRgb[ai + 2] = sanitizeChannel(source.rgb[si + 2])
                    }
                }
            }
            val effectiveScale = max(1, Math.round(targetW.toFloat() / source.width.toFloat()))
            return FloatRgbImage(targetW, targetH, outRgb) to AiTileProcessingStats(
                totalTiles = tiles.size,
                processedTiles = processed,
                skippedTiles = skipped,
                delegate = handle.delegate,
                maxAbsoluteDelta = if (targetW != source.width) 1f else 0f,
                hadNonFiniteSanitized = sanitizedAny,
                outputWidth = targetW,
                outputHeight = targetH,
                scaleFactor = effectiveScale,
                mode = clean.mode,
                usedMlModel = ranMl,
                engineLabel = if (ranMl) tensorHandle.engineDisplayName else AiRuntimeManager.CLASSIC_FALLBACK_LABEL,
                abortedForThermal = abortedForThermal,
                thermalNotice = thermalNotice
            )
        }

        // Fallback chained 2x -> 4x path for Classic DSP or native 2x models
        var stageInput = source
        var totalTilesAllStages = 0
        var processedTilesAllStages = 0
        var skippedTilesAllStages = 0
        var sanitizedAny = false
        var ranMlUpscale = false
        var abortedForThermal = false
        var thermalNotice: String? = null
        val stages = if (requestedScale == 4) 2 else 1

        for (stage in 0 until stages) {
            currentCoroutineContext().ensureActive()
            val maxSrcEdge = max(stageInput.width, stageInput.height)
            val edgeFactor = (safeMaxEdge.toFloat() / maxSrcEdge.toFloat()).coerceIn(1f, 2f)
            val remainingPx = (maxOutputPixels.toDouble() / (stageInput.width.toDouble() * stageInput.height.toDouble()))
                .let { kotlin.math.sqrt(it.coerceAtLeast(1.0)).toFloat() }
                .coerceIn(1f, 2f)
            val remainingFactor = min(edgeFactor, remainingPx)
            val targetW = (stageInput.width * remainingFactor).toInt().coerceAtLeast(stageInput.width)
            val targetH = (stageInput.height * remainingFactor).toInt().coerceAtLeast(stageInput.height)
            if (targetW == stageInput.width && targetH == stageInput.height) break

            val effTileCore = tensorHandle?.manifestEntry?.coreTileSize()?.coerceAtMost(tileCoreSize) ?: tileCoreSize
            val effHaloPx = tensorHandle?.manifestEntry?.overlap?.coerceAtLeast(haloPx) ?: haloPx
            val tiles = planTiles(stageInput.width, stageInput.height, effTileCore, effHaloPx)
            totalTilesAllStages += tiles.size
            val accumRgb = FloatArray(targetW * targetH * 3)
            val accumWeight = FloatArray(targetW * targetH)
            val scaleX = targetW.toFloat() / stageInput.width.toFloat()
            val scaleY = targetH.toFloat() / stageInput.height.toFloat()

            var scratchIn = FloatArray(0)
            var scratchOut = FloatArray(0)
            val deblurGain = clean.effectiveDeblurGain()
            val denoiseGain = clean.effectiveDenoiseGain()

            for (tile in tiles) {
                currentCoroutineContext().ensureActive()
                val thermal = thermalCheckProvider?.invoke()
                if (thermal == AiThermalState.SEVERE || thermal == AiThermalState.CRITICAL) {
                    abortedForThermal = true
                    thermalNotice = "Device is getting hot — stopped Restore to protect your phone."
                    break
                }

                val outTileLeft = floor(tile.paddedLeft * scaleX).toInt().coerceIn(0, targetW - 1)
                val outTileTop = floor(tile.paddedTop * scaleY).toInt().coerceIn(0, targetH - 1)
                val outTileRight = min(targetW, ((tile.paddedRight) * scaleX).toInt().coerceAtLeast(outTileLeft + 1))
                val outTileBottom = min(targetH, ((tile.paddedBottom) * scaleY).toInt().coerceAtLeast(outTileTop + 1))
                val outTileW = (outTileRight - outTileLeft).coerceAtLeast(1)
                val outTileH = (outTileBottom - outTileTop).coerceAtLeast(1)
                val outLen = outTileW * outTileH * 3

                if (stage == 0 && tileMaskPredicate != null && !tileMaskPredicate(tile)) {
                    skippedTilesAllStages++
                    val passthrough = bilinearSampleTileFromSource(stageInput, tile, outTileW, outTileH)
                    if (scratchOut.size < outLen) scratchOut = FloatArray(outLen)
                    System.arraycopy(passthrough, 0, scratchOut, 0, outLen)
                } else {
                    val inLen = tile.paddedWidth * tile.paddedHeight * 3
                    if (scratchIn.size < inLen) scratchIn = FloatArray(inLen)

                    for (ty in 0 until tile.paddedHeight) {
                        val srcRow = ((tile.paddedTop + ty) * stageInput.width + tile.paddedLeft) * 3
                        val dstRow = ty * tile.paddedWidth * 3
                        for (tx in 0 until tile.paddedWidth) {
                            val si = srcRow + tx * 3
                            val di = dstRow + tx * 3
                            val r = stageInput.rgb[si]
                            val g = stageInput.rgb[si + 1]
                            val b = stageInput.rgb[si + 2]
                            if (!r.isFinite() || !g.isFinite() || !b.isFinite()) sanitizedAny = true
                            scratchIn[di] = sanitizeChannel(r)
                            scratchIn[di + 1] = sanitizeChannel(g)
                            scratchIn[di + 2] = sanitizeChannel(b)
                        }
                    }

                    if (scratchOut.size < outLen) scratchOut = FloatArray(outLen)

                    val mlOut = if (tensorHandle != null) {
                        val inExact = if (scratchIn.size == inLen) scratchIn else scratchIn.copyOf(inLen)
                        tensorHandle.runImageTile(FloatRgbImage(tile.paddedWidth, tile.paddedHeight, inExact))
                            ?.takeIf { it.width == outTileW && it.height == outTileH }
                    } else {
                        null
                    }
                    if (mlOut != null) {
                        ranMlUpscale = true
                        System.arraycopy(mlOut.rgb, 0, scratchOut, 0, outLen)
                    } else {
                        SuperResUpscaleKernel.upscaleTile(
                            input = scratchIn,
                            inW = tile.paddedWidth,
                            inH = tile.paddedHeight,
                            output = scratchOut,
                            outW = outTileW,
                            outH = outTileH,
                            deblurGain = deblurGain,
                            denoiseGain = denoiseGain,
                            detailPreserve = clean.detailPreserve
                        )
                    }
                    processedTilesAllStages++
                }

                val haloOutL = ((tile.coreLeft - tile.paddedLeft) * scaleX).toInt()
                val haloOutT = ((tile.coreTop - tile.paddedTop) * scaleY).toInt()
                val haloOutR = ((tile.paddedRight - tile.coreRight) * scaleX).toInt()
                val haloOutB = ((tile.paddedBottom - tile.coreBottom) * scaleY).toInt()

                for (oy in 0 until outTileH) {
                    val wy = computeFeatherWeight1D(oy, outTileH, haloOutT, haloOutB)
                    val imgY = outTileTop + oy
                    for (ox in 0 until outTileW) {
                        val wx = computeFeatherWeight1D(ox, outTileW, haloOutL, haloOutR)
                        val w = wx * wy
                        val imgX = outTileLeft + ox
                        val pIdx = imgY * targetW + imgX
                        val ti = (oy * outTileW + ox) * 3
                        val ai = pIdx * 3
                        accumRgb[ai] += sanitizeChannel(scratchOut[ti]) * w
                        accumRgb[ai + 1] += sanitizeChannel(scratchOut[ti + 1]) * w
                        accumRgb[ai + 2] += sanitizeChannel(scratchOut[ti + 2]) * w
                        accumWeight[pIdx] += w
                    }
                }

                val stageProgressDenom = max(tiles.size * stages, 1)
                onProgress?.invoke(
                    (processedTilesAllStages + skippedTilesAllStages).coerceAtMost(stageProgressDenom),
                    stageProgressDenom
                )
                if (interTileCooldownMs > 0L && tile.index < tiles.lastIndex) {
                    delay(interTileCooldownMs.coerceAtMost(AiThermalPolicy.MAX_COOLDOWN_MS))
                }
            }

            val outRgb = FloatArray(targetW * targetH * 3)
            for (py in 0 until targetH) {
                val srcY = (py / scaleY).toInt().coerceIn(0, stageInput.height - 1)
                for (px in 0 until targetW) {
                    val p = py * targetW + px
                    val w = accumWeight[p]
                    val ai = p * 3
                    if (w > 1e-6f && w.isFinite()) {
                        val invW = 1f / w
                        outRgb[ai] = sanitizeChannel(accumRgb[ai] * invW)
                        outRgb[ai + 1] = sanitizeChannel(accumRgb[ai + 1] * invW)
                        outRgb[ai + 2] = sanitizeChannel(accumRgb[ai + 2] * invW)
                    } else {
                        val srcX = (px / scaleX).toInt().coerceIn(0, stageInput.width - 1)
                        val si = (srcY * stageInput.width + srcX) * 3
                        outRgb[ai] = sanitizeChannel(stageInput.rgb[si])
                        outRgb[ai + 1] = sanitizeChannel(stageInput.rgb[si + 1])
                        outRgb[ai + 2] = sanitizeChannel(stageInput.rgb[si + 2])
                    }
                }
            }
            stageInput = FloatRgbImage(targetW, targetH, outRgb)
            if (abortedForThermal) break
        }

        val effectiveScale = max(1, Math.round(stageInput.width.toFloat() / source.width.toFloat()))
        return stageInput to AiTileProcessingStats(
            totalTiles = totalTilesAllStages.coerceAtLeast(1),
            processedTiles = processedTilesAllStages,
            skippedTiles = skippedTilesAllStages,
            delegate = handle.delegate,
            maxAbsoluteDelta = if (stageInput.width != source.width) 1f else 0f,
            hadNonFiniteSanitized = sanitizedAny,
            outputWidth = stageInput.width,
            outputHeight = stageInput.height,
            scaleFactor = effectiveScale,
            mode = clean.mode,
            usedMlModel = ranMlUpscale,
            engineLabel = if (ranMlUpscale && handle is TensorAiModelHandle) {
                handle.engineDisplayName
            } else {
                AiRuntimeManager.CLASSIC_FALLBACK_LABEL
            },
            abortedForThermal = abortedForThermal,
            thermalNotice = thermalNotice
        )
    }

    private suspend fun runTiledSameScale(
        source: FloatRgbImage,
        handle: AiModelHandle,
        mode: AiRestoreMode,
        tileCoreSize: Int,
        haloPx: Int,
        interTileCooldownMs: Long,
        tileMaskPredicate: ((AiRestoreTile) -> Boolean)?,
        thermalCheckProvider: (() -> AiThermalState)?,
        onProgress: ((completedTiles: Int, totalTiles: Int) -> Unit)?,
        kernel: (input: FloatArray, output: FloatArray, width: Int, height: Int) -> Unit
    ): Pair<FloatRgbImage, AiTileProcessingStats> {
        val tiles = planTiles(source.width, source.height, tileCoreSize, haloPx)
        val totalPixels = source.width * source.height
        val accumRgb = FloatArray(totalPixels * 3)
        val accumWeight = FloatArray(totalPixels)

        var sanitizedAny = false
        var maxDelta = 0f
        var processedCount = 0
        var skippedCount = 0
        var abortedForThermal = false
        var thermalNotice: String? = null
        var scratchIn = FloatArray(0)
        var scratchOut = FloatArray(0)

        for (tile in tiles) {
            currentCoroutineContext().ensureActive()
            val thermal = thermalCheckProvider?.invoke()
            if (thermal == AiThermalState.SEVERE || thermal == AiThermalState.CRITICAL) {
                abortedForThermal = true
                thermalNotice = "Device is getting hot — stopped Restore to protect your phone."
                break
            }

            if (tileMaskPredicate != null && !tileMaskPredicate(tile)) {
                skippedCount++
                onProgress?.invoke(tile.index + 1, tiles.size)
                continue
            }

            val neededLen = tile.paddedWidth * tile.paddedHeight * 3
            if (scratchIn.size < neededLen) {
                scratchIn = FloatArray(neededLen)
                scratchOut = FloatArray(neededLen)
            }

            for (ty in 0 until tile.paddedHeight) {
                val srcRowOffset = ((tile.paddedTop + ty) * source.width + tile.paddedLeft) * 3
                val dstRowOffset = ty * tile.paddedWidth * 3
                for (tx in 0 until tile.paddedWidth) {
                    val si = srcRowOffset + tx * 3
                    val di = dstRowOffset + tx * 3
                    val r = source.rgb[si]
                    val g = source.rgb[si + 1]
                    val b = source.rgb[si + 2]
                    if (!r.isFinite() || !g.isFinite() || !b.isFinite()) sanitizedAny = true
                    scratchIn[di] = sanitizeChannel(r)
                    scratchIn[di + 1] = sanitizeChannel(g)
                    scratchIn[di + 2] = sanitizeChannel(b)
                }
            }

            kernel(scratchIn, scratchOut, tile.paddedWidth, tile.paddedHeight)
            processedCount++

            val haloLeft = tile.coreLeft - tile.paddedLeft
            val haloTop = tile.coreTop - tile.paddedTop
            val haloRight = tile.paddedRight - tile.coreRight
            val haloBottom = tile.paddedBottom - tile.coreBottom

            for (ty in 0 until tile.paddedHeight) {
                val wy = computeFeatherWeight1D(ty, tile.paddedHeight, haloTop, haloBottom)
                val imgY = tile.paddedTop + ty
                for (tx in 0 until tile.paddedWidth) {
                    val wx = computeFeatherWeight1D(tx, tile.paddedWidth, haloLeft, haloRight)
                    val w = wx * wy
                    val imgX = tile.paddedLeft + tx
                    val pIdx = imgY * source.width + imgX
                    val ti = (ty * tile.paddedWidth + tx) * 3
                    val ai = pIdx * 3

                    val outR = sanitizeChannel(scratchOut[ti])
                    val outG = sanitizeChannel(scratchOut[ti + 1])
                    val outB = sanitizeChannel(scratchOut[ti + 2])
                    if (!scratchOut[ti].isFinite() || !scratchOut[ti + 1].isFinite() || !scratchOut[ti + 2].isFinite()) {
                        sanitizedAny = true
                    }
                    accumRgb[ai] += outR * w
                    accumRgb[ai + 1] += outG * w
                    accumRgb[ai + 2] += outB * w
                    accumWeight[pIdx] += w
                }
            }
            onProgress?.invoke(tile.index + 1, tiles.size)
            if (interTileCooldownMs > 0L && tile.index < tiles.lastIndex) {
                delay(interTileCooldownMs.coerceAtMost(AiThermalPolicy.MAX_COOLDOWN_MS))
            }
        }

        val finalRgb = FloatArray(totalPixels * 3)
        for (p in 0 until totalPixels) {
            val w = accumWeight[p]
            val ai = p * 3
            if (w > 1e-6f && w.isFinite()) {
                val invW = 1f / w
                val r = sanitizeChannel(accumRgb[ai] * invW)
                val g = sanitizeChannel(accumRgb[ai + 1] * invW)
                val b = sanitizeChannel(accumRgb[ai + 2] * invW)
                finalRgb[ai] = r
                finalRgb[ai + 1] = g
                finalRgb[ai + 2] = b

                val sr = sanitizeChannel(source.rgb[ai])
                val sg = sanitizeChannel(source.rgb[ai + 1])
                val sb = sanitizeChannel(source.rgb[ai + 2])
                maxDelta = max(maxDelta, max(abs(r - sr), max(abs(g - sg), abs(b - sb))))
            } else {
                finalRgb[ai] = sanitizeChannel(source.rgb[ai])
                finalRgb[ai + 1] = sanitizeChannel(source.rgb[ai + 1])
                finalRgb[ai + 2] = sanitizeChannel(source.rgb[ai + 2])
            }
        }

        return FloatRgbImage(source.width, source.height, finalRgb) to AiTileProcessingStats(
            totalTiles = tiles.size,
            processedTiles = processedCount,
            skippedTiles = skippedCount,
            delegate = handle.delegate,
            maxAbsoluteDelta = maxDelta,
            hadNonFiniteSanitized = sanitizedAny,
            outputWidth = source.width,
            outputHeight = source.height,
            scaleFactor = 1,
            mode = mode,
            abortedForThermal = abortedForThermal,
            thermalNotice = thermalNotice
        )
    }

    private fun cropAndDownscaleTile(
        src: FloatArray,
        srcStrideW: Int,
        validW: Int,
        validH: Int,
        dstW: Int,
        dstH: Int
    ): FloatArray {
        val out = FloatArray(dstW * dstH * 3)
        val xRatio = if (dstW > 1) (validW - 1).toFloat() / (dstW - 1).toFloat() else 0f
        val yRatio = if (dstH > 1) (validH - 1).toFloat() / (dstH - 1).toFloat() else 0f
        for (y in 0 until dstH) {
            val sy = (y * yRatio).coerceIn(0f, (validH - 1).toFloat())
            val y0 = sy.toInt().coerceIn(0, validH - 1)
            val y1 = min(y0 + 1, validH - 1)
            val wy = sy - y0
            for (x in 0 until dstW) {
                val sx = (x * xRatio).coerceIn(0f, (validW - 1).toFloat())
                val x0 = sx.toInt().coerceIn(0, validW - 1)
                val x1 = min(x0 + 1, validW - 1)
                val wx = sx - x0
                val i00 = (y0 * srcStrideW + x0) * 3
                val i10 = (y0 * srcStrideW + x1) * 3
                val i01 = (y1 * srcStrideW + x0) * 3
                val i11 = (y1 * srcStrideW + x1) * 3
                val di = (y * dstW + x) * 3
                for (c in 0..2) {
                    val top = src[i00 + c] + (src[i10 + c] - src[i00 + c]) * wx
                    val bot = src[i01 + c] + (src[i11 + c] - src[i01 + c]) * wx
                    out[di + c] = sanitizeChannel(top + (bot - top) * wy)
                }
            }
        }
        return out
    }

    private fun bilinearSampleTileFromSource(
        source: FloatRgbImage,
        tile: AiRestoreTile,
        dstW: Int,
        dstH: Int
    ): FloatArray {
        val out = FloatArray(dstW * dstH * 3)
        val xRatio = if (dstW > 1) (tile.paddedWidth - 1).toFloat() / (dstW - 1).toFloat() else 0f
        val yRatio = if (dstH > 1) (tile.paddedHeight - 1).toFloat() / (dstH - 1).toFloat() else 0f
        for (y in 0 until dstH) {
            val sy = tile.paddedTop + y * yRatio
            val y0 = sy.toInt().coerceIn(0, source.height - 1)
            val y1 = min(y0 + 1, source.height - 1)
            val wy = (sy - y0).coerceIn(0f, 1f)
            for (x in 0 until dstW) {
                val sx = tile.paddedLeft + x * xRatio
                val x0 = sx.toInt().coerceIn(0, source.width - 1)
                val x1 = min(x0 + 1, source.width - 1)
                val wx = (sx - x0).coerceIn(0f, 1f)
                val i00 = (y0 * source.width + x0) * 3
                val i10 = (y0 * source.width + x1) * 3
                val i01 = (y1 * source.width + x0) * 3
                val i11 = (y1 * source.width + x1) * 3
                val di = (y * dstW + x) * 3
                for (c in 0..2) {
                    val top = source.rgb[i00 + c] + (source.rgb[i10 + c] - source.rgb[i00 + c]) * wx
                    val bot = source.rgb[i01 + c] + (source.rgb[i11 + c] - source.rgb[i01 + c]) * wx
                    out[di + c] = sanitizeChannel(top + (bot - top) * wy)
                }
            }
        }
        return out
    }

    internal fun sanitizeChannel(v: Float): Float =
        if (v.isFinite()) v.coerceIn(0f, 64f) else 0f
}
