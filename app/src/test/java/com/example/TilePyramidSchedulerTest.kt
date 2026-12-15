package com.example

import com.example.core.gpu.GpuCapabilityProfile
import com.example.core.gpu.PixelRect
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.gpu.VulkanSupportInfo
import com.example.core.ml.MemoryProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TilePyramidSchedulerTest {

    private fun fakeGpu(
        supportsGlEs32: Boolean = true,
        maxTextureSize: Int = 8192,
        supportsHalfFloat: Boolean = true
    ): GpuCapabilityProfile = GpuCapabilityProfile(
        glEsVersionString = if (supportsGlEs32) "OpenGL ES 3.2" else "OpenGL ES 3.0",
        glEsMajorVersion = 3,
        glEsMinorVersion = if (supportsGlEs32) 2 else 0,
        supportsGlEs32 = supportsGlEs32,
        maxTextureSize = maxTextureSize,
        supportsTextureFloat = supportsHalfFloat,
        supportsColorBufferHalfFloat = supportsHalfFloat,
        supportsColorBufferFloat = supportsHalfFloat,
        glRenderer = "TestGPU",
        glVendor = "TestVendor",
        vulkan = VulkanSupportInfo(false, 0, 0, 0)
    )

    private fun fakeMemory(
        totalGb: Long,
        availMb: Long,
        isLowMemory: Boolean = false
    ): MemoryProfile = MemoryProfile(
        totalRamBytes = totalGb * 1024L * 1024L * 1024L,
        availableRamBytes = availMb * 1024L * 1024L,
        lowMemoryThresholdBytes = 256L * 1024L * 1024L,
        isLowMemory = isLowMemory,
        recommendedTileSizePx = 1024
    )

    @Test
    fun computeBudgetClampsConservativelyOnLowMemoryAndSmallTextureLimits() {
        val lowMemBudget = TilePyramidScheduler.computeBudget(
            gpu = fakeGpu(supportsGlEs32 = false, maxTextureSize = 1024, supportsHalfFloat = false),
            memory = fakeMemory(totalGb = 3, availMb = 512, isLowMemory = true)
        )
        assertEquals(512, lowMemBudget.tileSizePx)
        assertEquals(16, lowMemBudget.overlapHaloPx)
        assertEquals(1024, lowMemBudget.pyramidMaxPreviewDimPx)
        assertEquals(4, lowMemBudget.maxCachedTextures)
        assertEquals(2, lowMemBudget.maxCachedFbos)
        assertFalse(lowMemBudget.useHalfFloat16Bit)
        assertTrue(lowMemBudget.tileSizePx + lowMemBudget.overlapHaloPx * 2 <= 1024)
    }

    @Test
    fun computeBudgetAllocatesFlagshipHeadroomWith16BitFp16() {
        val flagshipBudget = TilePyramidScheduler.computeBudget(
            gpu = fakeGpu(supportsGlEs32 = true, maxTextureSize = 16384, supportsHalfFloat = true),
            memory = fakeMemory(totalGb = 12, availMb = 6144, isLowMemory = false)
        )
        assertEquals(2048, flagshipBudget.tileSizePx)
        assertEquals(64, flagshipBudget.overlapHaloPx)
        assertEquals(3072, flagshipBudget.pyramidMaxPreviewDimPx)
        assertEquals(12, flagshipBudget.maxCachedTextures)
        assertEquals(6, flagshipBudget.maxCachedFbos)
        assertTrue(flagshipBudget.useHalfFloat16Bit)
    }

    @Test
    fun computeBudgetUsesStandardMidRangeTier() {
        val midBudget = TilePyramidScheduler.computeBudget(
            gpu = fakeGpu(supportsGlEs32 = true, maxTextureSize = 4096, supportsHalfFloat = true),
            memory = fakeMemory(totalGb = 6, availMb = 2400, isLowMemory = false)
        )
        assertEquals(1024, midBudget.tileSizePx)
        assertEquals(32, midBudget.overlapHaloPx)
        assertEquals(2048, midBudget.pyramidMaxPreviewDimPx)
        assertEquals(8, midBudget.maxCachedTextures)
        assertEquals(4, midBudget.maxCachedFbos)
        assertTrue(midBudget.useHalfFloat16Bit)
    }

    @Test
    fun buildPyramidPlanFor50MpImageHalvesMonotonicallyAndSelectsBoundedPreview() {
        val budget = TilePyramidScheduler.computeBudget(
            gpu = fakeGpu(supportsGlEs32 = true, maxTextureSize = 8192, supportsHalfFloat = true),
            memory = fakeMemory(totalGb = 6, availMb = 2048, isLowMemory = false)
        )
        // 50.3 MP (8192 x 6144)
        val plan = TilePyramidScheduler.buildPyramidPlan(8192, 6144, budget)

        assertTrue("Expected at least 5 pyramid levels for 50MP", plan.levels.size >= 5)
        assertEquals(8192, plan.levels.first().width)
        assertEquals(6144, plan.levels.first().height)
        assertTrue(maxOf(plan.levels.last().width, plan.levels.last().height) <= 256)

        for (i in 1 until plan.levels.size) {
            assertTrue(plan.levels[i].width < plan.levels[i - 1].width)
            assertTrue(plan.levels[i].height < plan.levels[i - 1].height)
        }

        val preview = plan.interactivePreviewLevel
        assertTrue(
            "Interactive preview must stay within pyramidMaxPreviewDimPx",
            maxOf(preview.width, preview.height) <= budget.pyramidMaxPreviewDimPx
        )
        assertEquals(2048, preview.width)
        assertEquals(1536, preview.height)
    }

    @Test
    fun buildTileGridPlanCoversNonDivisible50MpImageWithExactCoresAndClampedHalos() {
        val width = 8160
        val height = 6120
        val tileSize = 1024
        val halo = 32

        val grid = TilePyramidScheduler.buildTileGridPlan(
            imageWidth = width,
            imageHeight = height,
            tileSizePx = tileSize,
            overlapHaloPx = halo
        )

        assertEquals(8, grid.columns)
        assertEquals(6, grid.rows)
        assertEquals(48, grid.tileCount)

        // Verify total core area equals exact image area (zero gaps or double-counted core pixels)
        val totalCorePixels = grid.tiles.sumOf { it.coreRect.width.toLong() * it.coreRect.height.toLong() }
        assertEquals(width.toLong() * height.toLong(), totalCorePixels)

        // Top-left corner tile: no left/top halo, right/bottom halo = 32
        val topLeft = grid.tiles.first { it.col == 0 && it.row == 0 }
        assertEquals(0, topLeft.insetLeft)
        assertEquals(0, topLeft.insetTop)
        assertEquals(halo, topLeft.insetRight)
        assertEquals(halo, topLeft.insetBottom)

        // Interior tile: full halo on all 4 sides
        val interior = grid.tiles.first { it.col == 2 && it.row == 2 }
        assertEquals(halo, interior.insetLeft)
        assertEquals(halo, interior.insetTop)
        assertEquals(halo, interior.insetRight)
        assertEquals(halo, interior.insetBottom)
        assertEquals(tileSize + 2 * halo, interior.paddedRect.width)
        assertEquals(tileSize + 2 * halo, interior.paddedRect.height)

        // Bottom-right border tile: clamped strictly to image bounds
        val bottomRight = grid.tiles.first { it.col == grid.columns - 1 && it.row == grid.rows - 1 }
        assertEquals(width, bottomRight.coreRect.right)
        assertEquals(height, bottomRight.coreRect.bottom)
        assertEquals(width, bottomRight.paddedRect.right)
        assertEquals(height, bottomRight.paddedRect.bottom)
        assertEquals(0, bottomRight.insetRight)
        assertEquals(0, bottomRight.insetBottom)
        assertEquals(halo, bottomRight.insetLeft)
        assertEquals(halo, bottomRight.insetTop)
    }

    @Test
    fun scheduleTilesByViewportPriorityPlacesVisibleTilesFirst() {
        val grid = TilePyramidScheduler.buildTileGridPlan(
            imageWidth = 4096,
            imageHeight = 4096,
            tileSizePx = 1024,
            overlapHaloPx = 32
        )
        // Viewport centered on tile (col=2, row=2) -> [2100..2900, 2100..2900]
        val viewport = PixelRect(left = 2100, top = 2100, right = 2900, bottom = 2900)
        val ordered = TilePyramidScheduler.scheduleTilesByViewportPriority(grid, viewport)

        assertEquals(grid.tileCount, ordered.size)
        assertEquals(2, ordered.first().col)
        assertEquals(2, ordered.first().row)
        // Corner (0, 0) is farthest from (2, 2), should be near the end
        val cornerIndex = ordered.indexOfFirst { it.col == 0 && it.row == 0 }
        assertTrue("Expected far offscreen corner tile to be deprioritized", cornerIndex > 10)
    }
}
