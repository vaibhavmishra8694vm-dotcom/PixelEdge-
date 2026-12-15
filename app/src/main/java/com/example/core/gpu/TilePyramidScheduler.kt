package com.example.core.gpu

import com.example.core.common.AppConstants
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.MemoryProfile
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class TileMemoryBudget(
    val tileSizePx: Int,
    val overlapHaloPx: Int,
    val pyramidMaxPreviewDimPx: Int,
    val maxCachedTextures: Int,
    val maxCachedFbos: Int,
    val useHalfFloat16Bit: Boolean
)

data class PyramidLevel(
    val levelIndex: Int,
    val width: Int,
    val height: Int,
    val scaleFromOriginal: Float,
    val estimatedBytesFp16: Long
)

data class ImagePyramidPlan(
    val originalWidth: Int,
    val originalHeight: Int,
    val levels: List<PyramidLevel>,
    val interactivePreviewLevelIndex: Int,
    val totalPyramidBytesFp16: Long
) {
    val interactivePreviewLevel: PyramidLevel
        get() = levels[interactivePreviewLevelIndex.coerceIn(0, levels.lastIndex)]
}

data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

data class ImageTileSpec(
    val tileIndex: Int,
    val col: Int,
    val row: Int,
    val coreRect: PixelRect,
    val paddedRect: PixelRect
) {
    val insetLeft: Int get() = coreRect.left - paddedRect.left
    val insetTop: Int get() = coreRect.top - paddedRect.top
    val insetRight: Int get() = paddedRect.right - coreRect.right
    val insetBottom: Int get() = paddedRect.bottom - coreRect.bottom
}

data class TileGridPlan(
    val imageWidth: Int,
    val imageHeight: Int,
    val tileSizePx: Int,
    val overlapHaloPx: Int,
    val columns: Int,
    val rows: Int,
    val tiles: List<ImageTileSpec>,
    val peakSingleTileBytesFp16: Long
) {
    val tileCount: Int get() = tiles.size
}

/**
 * Hardware-aware multi-resolution pyramid planner and overlapping tile scheduler.
 * Keeps 50MP+ photos safely inside GPU texture and RAM limits.
 */
object TilePyramidScheduler {

    private const val BYTES_PER_PIXEL_RGBA16F = 8L
    private const val MIN_PYRAMID_LONG_EDGE = 256

    fun computeBudget(profile: DeviceHardwareProfile): TileMemoryBudget =
        computeBudget(gpu = profile.gpu, memory = profile.memory)

    fun computeBudget(
        gpu: GpuCapabilityProfile,
        memory: MemoryProfile
    ): TileMemoryBudget {
        val safeMaxTex = gpu.maxTextureSize.coerceAtLeast(1024)
        val totalGb = memory.totalRamBytes / (1024.0 * 1024.0 * 1024.0)
        val availMb = memory.availableRamBytes / (1024.0 * 1024.0)
        val constrainedMemory = memory.isLowMemory || totalGb < 4.0 || (availMb in 1.0..900.0)
        val highHeadroom = !constrainedMemory && totalGb >= 8.0 && safeMaxTex >= 8192

        val rawTile = when {
            constrainedMemory -> AppConstants.DEFAULT_TILE_SIZE_LOW_MEM // 512
            highHeadroom -> AppConstants.DEFAULT_TILE_SIZE_HIGH_MEM // 2048
            else -> AppConstants.DEFAULT_TILE_SIZE_STANDARD // 1024
        }
        val halo = when {
            constrainedMemory -> 16
            highHeadroom -> 64
            else -> 32
        }
        // Guarantee tileSize + 2*halo fits inside GL_MAX_TEXTURE_SIZE
        val maxUsableCore = (safeMaxTex - halo * 2).coerceAtLeast(256)
        val clampedTile = min(rawTile, maxUsableCore)

        val previewDim = when {
            constrainedMemory -> min(1600, safeMaxTex)
            highHeadroom -> min(3072, safeMaxTex)
            else -> min(2048, safeMaxTex)
        }

        val maxTextures = when {
            constrainedMemory -> 4
            highHeadroom -> 12
            else -> 8
        }
        val maxFbos = when {
            constrainedMemory -> 2
            highHeadroom -> 6
            else -> 4
        }

        return TileMemoryBudget(
            tileSizePx = clampedTile,
            overlapHaloPx = halo,
            pyramidMaxPreviewDimPx = previewDim,
            maxCachedTextures = maxTextures,
            maxCachedFbos = maxFbos,
            useHalfFloat16Bit = gpu.supports16BitPipeline
        )
    }

    fun buildPyramidPlan(
        originalWidth: Int,
        originalHeight: Int,
        budget: TileMemoryBudget
    ): ImagePyramidPlan {
        val safeW = originalWidth.coerceAtLeast(1)
        val safeH = originalHeight.coerceAtLeast(1)
        val levels = mutableListOf<PyramidLevel>()

        var w = safeW
        var h = safeH
        var levelIndex = 0
        var scale = 1.0f

        while (true) {
            val bytes = w.toLong() * h.toLong() * BYTES_PER_PIXEL_RGBA16F
            levels.add(
                PyramidLevel(
                    levelIndex = levelIndex,
                    width = w,
                    height = h,
                    scaleFromOriginal = scale,
                    estimatedBytesFp16 = bytes
                )
            )
            if (max(w, h) <= MIN_PYRAMID_LONG_EDGE || (w <= 1 && h <= 1)) {
                break
            }
            w = max(1, (w + 1) / 2)
            h = max(1, (h + 1) / 2)
            scale *= 0.5f
            levelIndex++
        }

        val previewIdx = levels.indexOfFirst {
            max(it.width, it.height) <= budget.pyramidMaxPreviewDimPx
        }.let { if (it >= 0) it else levels.lastIndex }

        return ImagePyramidPlan(
            originalWidth = safeW,
            originalHeight = safeH,
            levels = levels,
            interactivePreviewLevelIndex = previewIdx,
            totalPyramidBytesFp16 = levels.sumOf { it.estimatedBytesFp16 }
        )
    }

    fun buildTileGridPlan(
        imageWidth: Int,
        imageHeight: Int,
        tileSizePx: Int,
        overlapHaloPx: Int
    ): TileGridPlan {
        val safeW = imageWidth.coerceAtLeast(1)
        val safeH = imageHeight.coerceAtLeast(1)
        val safeTile = tileSizePx.coerceAtLeast(64)
        val safeHalo = overlapHaloPx.coerceIn(0, safeTile / 2)

        val cols = ceil(safeW.toDouble() / safeTile.toDouble()).toInt().coerceAtLeast(1)
        val rows = ceil(safeH.toDouble() / safeTile.toDouble()).toInt().coerceAtLeast(1)

        val tiles = ArrayList<ImageTileSpec>(cols * rows)
        var peakBytes = 0L
        var index = 0

        for (row in 0 until rows) {
            val coreTop = row * safeTile
            val coreBottom = min(safeH, coreTop + safeTile)
            val padTop = max(0, coreTop - safeHalo)
            val padBottom = min(safeH, coreBottom + safeHalo)

            for (col in 0 until cols) {
                val coreLeft = col * safeTile
                val coreRight = min(safeW, coreLeft + safeTile)
                val padLeft = max(0, coreLeft - safeHalo)
                val padRight = min(safeW, coreRight + safeHalo)

                val core = PixelRect(coreLeft, coreTop, coreRight, coreBottom)
                val padded = PixelRect(padLeft, padTop, padRight, padBottom)
                val bytes = padded.width.toLong() * padded.height.toLong() * BYTES_PER_PIXEL_RGBA16F
                if (bytes > peakBytes) peakBytes = bytes

                tiles.add(
                    ImageTileSpec(
                        tileIndex = index++,
                        col = col,
                        row = row,
                        coreRect = core,
                        paddedRect = padded
                    )
                )
            }
        }

        return TileGridPlan(
            imageWidth = safeW,
            imageHeight = safeH,
            tileSizePx = safeTile,
            overlapHaloPx = safeHalo,
            columns = cols,
            rows = rows,
            tiles = tiles,
            peakSingleTileBytesFp16 = peakBytes
        )
    }

    /**
     * Orders tiles so tiles intersecting the visible viewport region render first,
     * followed by nearest neighboring tiles outward.
     */
    fun scheduleTilesByViewportPriority(
        plan: TileGridPlan,
        visibleRect: PixelRect
    ): List<ImageTileSpec> {
        val centerX = (visibleRect.left + visibleRect.right) / 2.0
        val centerY = (visibleRect.top + visibleRect.bottom) / 2.0

        return plan.tiles.sortedWith(
            compareByDescending<ImageTileSpec> { intersects(it.coreRect, visibleRect) }
                .thenBy { tile ->
                    val tx = (tile.coreRect.left + tile.coreRect.right) / 2.0
                    val ty = (tile.coreRect.top + tile.coreRect.bottom) / 2.0
                    val dx = tx - centerX
                    val dy = ty - centerY
                    dx * dx + dy * dy
                }
        )
    }

    private fun intersects(a: PixelRect, b: PixelRect): Boolean =
        a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
}
