package com.example

import com.example.core.gpu.GpuCapabilityProfile
import com.example.core.gpu.HealStrokeGpuPayload
import com.example.core.gpu.MemoryPressureTier
import com.example.core.gpu.PixelRect
import com.example.core.gpu.StudioHealingShaders
import com.example.core.gpu.StudioOpticalShaders
import com.example.core.gpu.StudioShaders
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.gpu.VulkanSupportInfo
import com.example.core.imaging.BlurEffectEngine
import com.example.core.imaging.LensBlurParams
import com.example.core.imaging.MotionBlurMode
import com.example.core.imaging.MotionBlurParams
import com.example.core.ml.MemoryProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class TiledExportSeamsTest {

    private fun fakeGpu(maxTextureSize: Int = 8192): GpuCapabilityProfile = GpuCapabilityProfile(
        glEsVersionString = "OpenGL ES 3.2",
        glEsMajorVersion = 3,
        glEsMinorVersion = 2,
        supportsGlEs32 = true,
        maxTextureSize = maxTextureSize,
        supportsTextureFloat = true,
        supportsColorBufferHalfFloat = true,
        supportsColorBufferFloat = true,
        glRenderer = "TestGPU",
        glVendor = "TestVendor",
        vulkan = VulkanSupportInfo(false, 0, 0, 0)
    )

    private fun fakeMemory(totalGb: Long, availMb: Long, isLowMemory: Boolean = false): MemoryProfile =
        MemoryProfile(
            totalRamBytes = totalGb * 1024L * 1024L * 1024L,
            availableRamBytes = availMb * 1024L * 1024L,
            lowMemoryThresholdBytes = 256L * 1024L * 1024L,
            isLowMemory = isLowMemory,
            recommendedTileSizePx = 1024
        )

    private fun singleStrokePayload(
        ax: Float,
        ay: Float,
        bx: Float = ax,
        by: Float = ay,
        srcOffX: Float,
        srcOffY: Float,
        radius: Float,
        opacity: Float = 1f,
        isClone: Boolean = false
    ): HealStrokeGpuPayload = HealStrokeGpuPayload(
        count = 1,
        geomVec4 = floatArrayOf(ax, ay, bx, by),
        patchVec4 = floatArrayOf(srcOffX, srcOffY, radius, 0.5f),
        metaVec4 = floatArrayOf(opacity, if (isClone) 1f else 0f, 0f, 0f)
    )

    // --- BUG-005: Blur halo & core shrinking ---

    @Test
    fun opticalBlurHaloConstantsCoverMaxLensAndMotionReach() {
        assertEquals(44.0f, StudioOpticalShaders.MAX_LENS_BLUR_RADIUS_PX, 1e-4f)
        assertEquals(52.8f, StudioOpticalShaders.MAX_MOTION_BLUR_SPAN_PX, 1e-4f)
        assertEquals(53, StudioOpticalShaders.MAX_BLUR_HALO_PX)
        assertEquals(StudioOpticalShaders.MAX_BLUR_HALO_PX, BlurEffectEngine.MAX_TILE_HALO_PX)

        // Ensure shader code interpolates the exact same caps (preview/export single source of truth)
        assertTrue(StudioOpticalShaders.OPTICAL_FUNCTIONS_GLSL.contains("44.0"))
        assertTrue(StudioOpticalShaders.OPTICAL_FUNCTIONS_GLSL.contains("1.2"))
    }

    @Test
    fun requiredBlurHaloDistinguishesNeutralLensLinearAndRadialMotion() {
        val w = 8192
        val h = 6144
        assertEquals(0, BlurEffectEngine.computeRequiredHaloPx(w, h))

        val lensMax = BlurEffectEngine.computeRequiredHaloPx(
            w, h, lensBlur = LensBlurParams(amount = 1f)
        )
        assertEquals(44, lensMax)

        val linearMotionMax = BlurEffectEngine.computeRequiredHaloPx(
            w, h, motionBlur = MotionBlurParams(mode = MotionBlurMode.LINEAR, strength = 1f, distancePct = 0.12f)
        )
        assertEquals(44, linearMotionMax)

        val spinMotionMax = BlurEffectEngine.computeRequiredHaloPx(
            w, h, motionBlur = MotionBlurParams(mode = MotionBlurMode.RADIAL_SPIN, strength = 1f, distancePct = 0.12f)
        )
        assertEquals(53, spinMotionMax)

        val zoomMotionMax = BlurEffectEngine.computeRequiredHaloPx(
            w, h, motionBlur = MotionBlurParams(mode = MotionBlurMode.ZOOM, strength = 1f, distancePct = 0.12f)
        )
        assertEquals(53, zoomMotionMax)

        // Moderate zoom blur (below 44px base cap) must still round UP after 1.2x multiplier
        // 1000x1000 -> diag ~= 1414.21, base = 1414.21 * 0.04 * 0.5 * 1.0 = 28.284, * 1.2 = 33.94 -> 34
        val moderateZoom = BlurEffectEngine.computeRequiredHaloPx(
            1000, 1000, motionBlur = MotionBlurParams(mode = MotionBlurMode.ZOOM, strength = 1f, distancePct = 0.04f)
        )
        assertEquals(ceil(kotlin.math.hypot(1000.0, 1000.0) * 0.04 * 0.5 * 1.2).toInt(), moderateZoom)
    }

    @Test
    fun adaptiveTileDimensionsShrinkCoreToKeepPaddedMemoryWithinBudget() {
        val maxBlurHalo = StudioOpticalShaders.MAX_BLUR_HALO_PX // 53

        // Standard: base 1024 + 2*32 = 1088
        val standard = TilePyramidScheduler.resolveAdaptiveTileDimensions(
            baseTileSizePx = 1024,
            baseHaloPx = 32,
            requiredHaloPx = maxBlurHalo,
            maxTextureSizePx = 4096
        )
        assertEquals(53, standard.overlapHaloPx)
        assertEquals(982, standard.tileSizePx)
        assertTrue(standard.paddedEdgePx <= 1024 + 2 * 32)

        // Low memory: base 512 + 2*16 = 544
        val lowMem = TilePyramidScheduler.resolveAdaptiveTileDimensions(
            baseTileSizePx = 512,
            baseHaloPx = 16,
            requiredHaloPx = maxBlurHalo,
            maxTextureSizePx = 1024
        )
        assertEquals(53, lowMem.overlapHaloPx)
        assertEquals(438, lowMem.tileSizePx)
        assertTrue(lowMem.paddedEdgePx <= 512 + 2 * 16)

        // Critical: base 256 + 2*16 = 288
        val critical = TilePyramidScheduler.resolveAdaptiveTileDimensions(
            baseTileSizePx = 256,
            baseHaloPx = 16,
            requiredHaloPx = maxBlurHalo,
            maxTextureSizePx = 1024
        )
        assertEquals(53, critical.overlapHaloPx)
        assertEquals(182, critical.tileSizePx)
        assertTrue(critical.paddedEdgePx <= 256 + 2 * 16)

        // High headroom: base halo 64 already covers 53 -> core unchanged
        val high = TilePyramidScheduler.resolveAdaptiveTileDimensions(
            baseTileSizePx = 2048,
            baseHaloPx = 64,
            requiredHaloPx = maxBlurHalo,
            maxTextureSizePx = 16384
        )
        assertEquals(64, high.overlapHaloPx)
        assertEquals(2048, high.tileSizePx)

        // Verify buildTileGridPlan preserves the exact requested 53px halo and stays within byte budget
        val baseGrid = TilePyramidScheduler.buildTileGridPlan(8192, 6144, 512, 16)
        val adaptiveGrid = TilePyramidScheduler.buildTileGridPlan(8192, 6144, lowMem.tileSizePx, lowMem.overlapHaloPx)
        assertEquals(53, adaptiveGrid.overlapHaloPx)
        assertTrue(adaptiveGrid.peakSingleTileBytesFp16 <= baseGrid.peakSingleTileBytesFp16)
        val totalCore = adaptiveGrid.tiles.sumOf { it.coreRect.width.toLong() * it.coreRect.height.toLong() }
        assertEquals(8192L * 6144L, totalCore)
    }

    @Test
    fun computeBudgetWithRequiredHaloRespectsLowMemoryAndPressureLimits() {
        val baseBudget = TilePyramidScheduler.computeBudget(
            gpu = fakeGpu(maxTextureSize = 1024),
            memory = fakeMemory(totalGb = 3, availMb = 512, isLowMemory = true),
            pressureTier = MemoryPressureTier.LOW_MEMORY
        )
        val blurBudget = TilePyramidScheduler.computeBudget(
            gpu = fakeGpu(maxTextureSize = 1024),
            memory = fakeMemory(totalGb = 3, availMb = 512, isLowMemory = true),
            pressureTier = MemoryPressureTier.LOW_MEMORY,
            requiredHaloPx = StudioOpticalShaders.MAX_BLUR_HALO_PX
        )
        assertEquals(53, blurBudget.overlapHaloPx)
        assertTrue(blurBudget.tileSizePx < baseBudget.tileSizePx)
        assertTrue(
            blurBudget.tileSizePx + 2 * blurBudget.overlapHaloPx <=
                baseBudget.tileSizePx + 2 * baseBudget.overlapHaloPx
        )
    }

    // --- BUG-006: Out-of-tile heal/clone source & ring bounds ---

    @Test
    fun healingShaderUsesExternalSourceSamplerInsteadOfTileEdgeClamp() {
        val shader = StudioShaders.NODE_EVAL_FRAGMENT_SHADER
        assertTrue(shader.contains("uniform int uHasHealSrcTex;"))
        assertTrue(shader.contains("uniform sampler2D uHealSrcTex;"))
        assertTrue(shader.contains("uniform vec4 uHealSrcUvWindow;"))
        assertTrue(shader.contains("sampleHealInput("))
    }

    @Test
    fun healStrokeStrictlyInsideTileRequiresNoExternalFetch() {
        val tile = PixelRect(left = 1000, top = 1000, right = 2000, bottom = 2000)
        val payload = singleStrokePayload(
            ax = 0.375f, ay = 0.375f, // (1500, 1500) on 4000x4000
            srcOffX = 0.02f, srcOffY = 0.02f, // +80 px
            radius = 0.02f // 80 px, ring 94.4 px -> max reach 174.4 px (< 500 px to tile border)
        )
        val needed = StudioHealingShaders.computeRequiredExternalRectPx(
            healPayload = payload,
            tilePaddedRect = tile,
            fullImageWidth = 4000,
            fullImageHeight = 4000
        )
        assertNull(needed)
    }

    @Test
    fun healStrokeOnOuterImageEdgeDoesNotTriggerFalsePositiveExternalFetch() {
        val topLeftTile = PixelRect(left = 0, top = 0, right = 1056, bottom = 1056)
        val payload = singleStrokePayload(
            ax = 0.01f, ay = 0.01f, // (40, 40) on 4000x4000
            srcOffX = 0.01f, srcOffY = 0.01f,
            radius = 0.02f // ring hits true full-image top/left edge (0,0)
        )
        val needed = StudioHealingShaders.computeRequiredExternalRectPx(
            healPayload = payload,
            tilePaddedRect = topLeftTile,
            fullImageWidth = 4000,
            fullImageHeight = 4000
        )
        assertNull(needed)
    }

    @Test
    fun cloneStrokeReadingOutsideTileReturnsExactSourceRectWithoutUnioningTarget() {
        val tile = PixelRect(left = 4000, top = 3000, right = 5088, bottom = 4088)
        val payload = singleStrokePayload(
            ax = 0.56f, ay = 0.58f, // inside tile on 8000x6000 (4480, 3480)
            srcOffX = -0.35f, srcOffY = -0.30f, // jumps to (1680, 1680) far outside tile!
            radius = 0.01f, // 60px isotropic radius (aspect 4/3 -> 60px X, 60px Y)
            isClone = true
        )
        val needed = StudioHealingShaders.computeRequiredExternalRectPx(
            healPayload = payload,
            tilePaddedRect = tile,
            fullImageWidth = 8000,
            fullImageHeight = 6000,
            marginPx = 2
        )
        assertNotNull(needed)
        // Expected source center (1680, 1680) +/- 60 px +/- 2 px margin -> ~[1618..1742, 1618..1742]
        assertTrue("Source rect must stay tight around source patch, not union target", needed!!.width < 140)
        assertTrue(needed.height < 140)
        assertTrue(needed.left <= 1620 && needed.right >= 1740)
        assertTrue(needed.top <= 1620 && needed.bottom >= 1740)
    }

    @Test
    fun healRingCrossingTileBorderReturnsTightOverflowRect() {
        // Interior tile starting at x=1000; stroke centered at x=1040 with radius 80px and ring 1.18x (94.4px)
        val tile = PixelRect(left = 1000, top = 1000, right = 2088, bottom = 2088)
        val payload = singleStrokePayload(
            ax = 0.26f, ay = 0.375f, // (1040, 1500) on 4000x4000
            srcOffX = 0.02f, srcOffY = 0f, // source slightly to right inside tile
            radius = 0.02f, // 80px, ring = 94.4px -> reaches x = 945.6 (outside tile left=1000!)
            isClone = false
        )
        val needed = StudioHealingShaders.computeRequiredExternalRectPx(
            healPayload = payload,
            tilePaddedRect = tile,
            fullImageWidth = 4000,
            fullImageHeight = 4000,
            marginPx = 2
        )
        assertNotNull(needed)
        assertTrue("Left bound must extend past tile border to cover outer heal ring", needed!!.left < 950)
        assertTrue("Right bound must cover full ring", needed.right >= 1134)
    }

    @Test
    fun nonOverlappingAndZeroOpacityStrokesAreIgnored() {
        val tile = PixelRect(left = 1000, top = 1000, right = 2000, bottom = 2000)
        val farStroke = singleStrokePayload(
            ax = 0.90f, ay = 0.90f,
            srcOffX = -0.50f, srcOffY = -0.50f,
            radius = 0.02f
        )
        assertNull(StudioHealingShaders.computeRequiredExternalRectPx(farStroke, tile, 4000, 4000))

        val transparent = singleStrokePayload(
            ax = 0.375f, ay = 0.375f,
            srcOffX = -0.25f, srcOffY = -0.25f,
            radius = 0.02f,
            opacity = 0f
        )
        assertNull(StudioHealingShaders.computeRequiredExternalRectPx(transparent, tile, 4000, 4000))
    }

    @Test
    fun externalTargetSizeKeepsSmallPatchesNativeAndBoundsLargeRegions() {
        assertEquals(240 to 180, StudioHealingShaders.computeExternalTargetSize(PixelRect(0, 0, 240, 180), 1024))
        val (boundedW, boundedH) = StudioHealingShaders.computeExternalTargetSize(
            PixelRect(0, 0, 8000, 6000),
            StudioHealingShaders.HEALING_MAX_EXTERNAL_TEX_EDGE_PX
        )
        assertEquals(1024, boundedW)
        assertEquals(768, boundedH)
        val (lowW, lowH) = StudioHealingShaders.computeExternalTargetSize(
            PixelRect(0, 0, 4000, 8000),
            StudioHealingShaders.HEALING_LOW_MEM_EXTERNAL_TEX_EDGE_PX
        )
        assertEquals(256, lowW)
        assertEquals(512, lowH)
    }
}
