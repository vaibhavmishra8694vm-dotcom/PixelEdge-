package com.example.core.gpu

import com.example.core.common.AppConstants
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.MemoryProfile
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

enum class MemoryPressureTier {
    NONE,
    MODERATE,
    LOW_MEMORY,
    CRITICAL;

    companion object {
        // Matches android.content.ComponentCallbacks2 constants without requiring Android framework types
        private const val TRIM_RUNNING_MODERATE = 5
        private const val TRIM_RUNNING_LOW = 10
        private const val TRIM_RUNNING_CRITICAL = 15
        private const val TRIM_UI_HIDDEN = 20
        private const val TRIM_BACKGROUND = 40
        private const val TRIM_MODERATE = 60
        private const val TRIM_COMPLETE = 80

        fun fromTrimLevel(level: Int): MemoryPressureTier = when {
            level >= TRIM_COMPLETE || level == TRIM_RUNNING_CRITICAL -> CRITICAL
            level >= TRIM_BACKGROUND || level == TRIM_RUNNING_LOW -> LOW_MEMORY
            level >= TRIM_RUNNING_MODERATE || level >= TRIM_UI_HIDDEN -> MODERATE
            else -> NONE
        }
    }
}

data class CachedGpuResourceFootprint(
    val key: String,
    val estimatedBytes: Long
)

data class TileMemoryBudget(
    val tileSizePx: Int,
    val overlapHaloPx: Int,
    val pyramidMaxPreviewDimPx: Int,
    val maxCachedTextures: Int,
    val maxCachedFbos: Int,
    val useHalfFloat16Bit: Boolean,
    val maxFboPoolBytes: Long = 96L * 1024L * 1024L,
    val maxMaskCacheEntries: Int = 6,
    val maxMaskTexEdgePx: Int = 512,
    val pressureTier: MemoryPressureTier = MemoryPressureTier.NONE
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

data class AdaptiveTileDimensions(
    val tileSizePx: Int,
    val overlapHaloPx: Int
) {
    val paddedEdgePx: Int get() = tileSizePx + overlapHaloPx * 2
}

/**
 * Hardware-aware multi-resolution pyramid planner and overlapping tile scheduler.
 * Keeps 50MP+ photos safely inside GPU texture and RAM limits.
 */
object TilePyramidScheduler {

    private const val BYTES_PER_PIXEL_RGBA16F = 8L
    private const val MIN_PYRAMID_LONG_EDGE = 256
    private const val MB = 1024L * 1024L

    fun computeBudget(
        profile: DeviceHardwareProfile,
        pressureTier: MemoryPressureTier = MemoryPressureTier.NONE,
        requiredHaloPx: Int = 0
    ): TileMemoryBudget = computeBudget(
        gpu = profile.gpu,
        memory = profile.memory,
        pressureTier = pressureTier,
        requiredHaloPx = requiredHaloPx
    )

    fun computeBudget(
        gpu: GpuCapabilityProfile,
        memory: MemoryProfile,
        pressureTier: MemoryPressureTier = MemoryPressureTier.NONE,
        requiredHaloPx: Int = 0
    ): TileMemoryBudget {
        val safeMaxTex = gpu.maxTextureSize.coerceAtLeast(1024)
        val totalGb = memory.totalRamBytes / (1024.0 * 1024.0 * 1024.0)
        val availMb = memory.availableRamBytes / (1024.0 * 1024.0)
        val criticalLowRam = memory.availableRamBytes > 0L &&
            ((memory.lowMemoryThresholdBytes > 0L && memory.availableRamBytes <= memory.lowMemoryThresholdBytes) ||
                availMb <= 320.0)
        val effectiveTier = when {
            pressureTier == MemoryPressureTier.CRITICAL || (criticalLowRam && pressureTier != MemoryPressureTier.NONE) ->
                MemoryPressureTier.CRITICAL
            else -> pressureTier
        }

        val constrainedMemory = memory.isLowMemory || totalGb < 4.0 || (availMb in 1.0..900.0)
        val highHeadroom = !constrainedMemory &&
            effectiveTier == MemoryPressureTier.NONE &&
            totalGb >= 8.0 &&
            safeMaxTex >= 8192

        val rawTile = when {
            effectiveTier == MemoryPressureTier.CRITICAL -> 256
            effectiveTier == MemoryPressureTier.LOW_MEMORY -> AppConstants.DEFAULT_TILE_SIZE_LOW_MEM // 512
            constrainedMemory -> AppConstants.DEFAULT_TILE_SIZE_LOW_MEM // 512
            effectiveTier == MemoryPressureTier.MODERATE -> AppConstants.DEFAULT_TILE_SIZE_STANDARD // 1024
            highHeadroom -> AppConstants.DEFAULT_TILE_SIZE_HIGH_MEM // 2048
            else -> AppConstants.DEFAULT_TILE_SIZE_STANDARD // 1024
        }
        val halo = when {
            constrainedMemory || effectiveTier >= MemoryPressureTier.LOW_MEMORY -> 16
            highHeadroom -> 64
            else -> 32
        }
        // Guarantee tileSize + 2*halo fits inside GL_MAX_TEXTURE_SIZE and halo <= tile/4
        val maxUsableCore = (safeMaxTex - halo * 2).coerceAtLeast(256)
        val baseTile = min(rawTile, maxUsableCore)
        val baseHalo = halo.coerceIn(8, baseTile / 4)
        val adaptive = resolveAdaptiveTileDimensions(
            baseTileSizePx = baseTile,
            baseHaloPx = baseHalo,
            requiredHaloPx = requiredHaloPx,
            maxTextureSizePx = safeMaxTex
        )
        val clampedTile = adaptive.tileSizePx
        val clampedHalo = adaptive.overlapHaloPx

        val previewDim = when {
            effectiveTier == MemoryPressureTier.CRITICAL -> min(1280, safeMaxTex)
            effectiveTier == MemoryPressureTier.LOW_MEMORY || constrainedMemory -> min(1600, safeMaxTex)
            effectiveTier == MemoryPressureTier.MODERATE -> min(2048, safeMaxTex)
            highHeadroom -> min(3072, safeMaxTex)
            else -> min(2048, safeMaxTex)
        }

        val maxTextures = when {
            effectiveTier == MemoryPressureTier.CRITICAL -> 2
            effectiveTier == MemoryPressureTier.LOW_MEMORY || constrainedMemory -> 4
            effectiveTier == MemoryPressureTier.MODERATE -> 6
            highHeadroom -> 12
            else -> 8
        }
        val maxFbos = when {
            effectiveTier == MemoryPressureTier.CRITICAL -> 2
            constrainedMemory -> 2
            effectiveTier == MemoryPressureTier.LOW_MEMORY -> 3
            effectiveTier == MemoryPressureTier.MODERATE -> 4
            highHeadroom -> 6
            else -> 4
        }
        val maxFboBytes = when {
            effectiveTier == MemoryPressureTier.CRITICAL -> 24L * MB
            effectiveTier == MemoryPressureTier.LOW_MEMORY || constrainedMemory -> 48L * MB
            effectiveTier == MemoryPressureTier.MODERATE -> 80L * MB
            highHeadroom -> 192L * MB
            else -> 96L * MB
        }
        val maxMaskEntries = when {
            effectiveTier == MemoryPressureTier.CRITICAL -> 2
            effectiveTier == MemoryPressureTier.LOW_MEMORY || constrainedMemory -> 4
            effectiveTier == MemoryPressureTier.MODERATE -> 5
            highHeadroom -> 8
            else -> 6
        }
        val maxMaskEdge = when {
            effectiveTier == MemoryPressureTier.CRITICAL -> 256
            effectiveTier == MemoryPressureTier.LOW_MEMORY || constrainedMemory -> 384
            highHeadroom -> 512
            else -> 512
        }

        return TileMemoryBudget(
            tileSizePx = clampedTile,
            overlapHaloPx = clampedHalo,
            pyramidMaxPreviewDimPx = previewDim,
            maxCachedTextures = maxTextures,
            maxCachedFbos = maxFbos,
            useHalfFloat16Bit = gpu.supports16BitPipeline,
            maxFboPoolBytes = maxFboBytes,
            maxMaskCacheEntries = maxMaskEntries,
            maxMaskTexEdgePx = min(maxMaskEdge, safeMaxTex),
            pressureTier = effectiveTier
        )
    }

    /**
     * Expands the tile overlap halo to cover [requiredHaloPx] while shrinking the tile core
     * so `tileSizePx + 2 * overlapHaloPx` stays strictly within both the budgeted padded edge
     * (`baseTileSizePx + 2 * baseHaloPx`) and [maxTextureSizePx].
     *
     * Also caps the effective halo at `targetPaddedEdge / 4` so `core >= 2 * halo` and
     * [buildTileGridPlan] never silently clips the requested halo.
     */
    fun resolveAdaptiveTileDimensions(
        baseTileSizePx: Int,
        baseHaloPx: Int,
        requiredHaloPx: Int,
        maxTextureSizePx: Int = Int.MAX_VALUE,
        minCoreSizePx: Int = 64
    ): AdaptiveTileDimensions {
        val safeBaseCore = baseTileSizePx.coerceAtLeast(minCoreSizePx)
        val safeBaseHalo = baseHaloPx.coerceAtLeast(0)
        val safeRequired = requiredHaloPx.coerceAtLeast(0)
        val budgetPaddedEdge = safeBaseCore + safeBaseHalo * 2
        val targetPaddedEdge = min(budgetPaddedEdge, maxTextureSizePx.coerceAtLeast(minCoreSizePx))

        if (safeRequired <= safeBaseHalo && budgetPaddedEdge <= targetPaddedEdge) {
            return AdaptiveTileDimensions(
                tileSizePx = safeBaseCore,
                overlapHaloPx = safeBaseHalo
            )
        }

        val maxHaloByMinCore = ((targetPaddedEdge - minCoreSizePx) / 2).coerceAtLeast(0)
        val maxHaloForPlan = targetPaddedEdge / 4
        val maxHalo = min(maxHaloByMinCore, maxHaloForPlan)
        val effectiveHalo = max(safeBaseHalo, safeRequired).coerceIn(0, maxHalo)
        val shrunkCore = (targetPaddedEdge - effectiveHalo * 2).coerceAtLeast(minCoreSizePx)
        return AdaptiveTileDimensions(
            tileSizePx = shrunkCore,
            overlapHaloPx = effectiveHalo
        )
    }

    /**
     * Pure-Kotlin LRU + byte-budget eviction planner used by [GlFramebufferPool].
     * Iterates oldest-first entries and marks keys to evict until both [maxEntries] and
     * [maxBytes] headroom are satisfied, never evicting [protectedKeys].
     */
    fun selectKeysToEvict(
        lruEntriesOldestFirst: List<CachedGpuResourceFootprint>,
        reservedSlots: Int,
        incomingBytes: Long,
        maxEntries: Int,
        maxBytes: Long,
        protectedKeys: Set<String>
    ): List<String> {
        val targetMaxEntries = (maxEntries - reservedSlots.coerceAtLeast(0)).coerceAtLeast(0)
        val effectiveMaxBytes = maxBytes.coerceAtLeast(0L)
        var currentCount = lruEntriesOldestFirst.size
        var currentBytes = lruEntriesOldestFirst.sumOf { it.estimatedBytes.coerceAtLeast(0L) } +
            incomingBytes.coerceAtLeast(0L)

        val toEvict = ArrayList<String>()
        for (entry in lruEntriesOldestFirst) {
            val overCount = currentCount > targetMaxEntries
            val overBytes = effectiveMaxBytes > 0L && currentBytes > effectiveMaxBytes
            if (!overCount && !overBytes) break
            if (entry.key in protectedKeys) continue
            toEvict.add(entry.key)
            currentCount--
            currentBytes -= entry.estimatedBytes.coerceAtLeast(0L)
        }
        return toEvict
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
