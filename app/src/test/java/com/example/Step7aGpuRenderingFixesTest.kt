package com.example

import com.example.core.gpu.CompiledGpuNode
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.gpu.GlOverlayTexture
import com.example.core.gpu.MemoryPressureTier
import com.example.core.gpu.OffscreenTileRenderer
import com.example.core.gpu.PixelEdgeGlRenderer
import com.example.core.gpu.StudioRawDemosaicShaders
import com.example.core.gpu.StudioShaders
import com.example.core.gpu.TileMemoryBudget
import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Step7aGpuRenderingFixesTest {

    // --- BUG-044: Double Exposure premultiplied alpha contract ---

    @Test
    fun bug044_premultiplyRgbaInPlace_matchesExpectedAlphaContract() {
        val rgba = byteArrayOf(
            200.toByte(), 100.toByte(), 50.toByte(), 0.toByte(),     // transparent -> RGB zeroed
            255.toByte(), 128.toByte(), 64.toByte(), 128.toByte(),   // half alpha -> premultiplied
            10.toByte(), 20.toByte(), 30.toByte(), 255.toByte()      // opaque -> unchanged
        )
        GlOverlayTexture.premultiplyRgbaInPlace(rgba)

        assertEquals(0, rgba[0].toInt() and 0xFF)
        assertEquals(0, rgba[1].toInt() and 0xFF)
        assertEquals(0, rgba[2].toInt() and 0xFF)
        assertEquals(0, rgba[3].toInt() and 0xFF)

        assertEquals(128, rgba[4].toInt() and 0xFF)
        assertEquals(64, rgba[5].toInt() and 0xFF)
        assertEquals(32, rgba[6].toInt() and 0xFF)
        assertEquals(128, rgba[7].toInt() and 0xFF)

        assertEquals(10, rgba[8].toInt() and 0xFF)
        assertEquals(20, rgba[9].toInt() and 0xFF)
        assertEquals(30, rgba[10].toInt() and 0xFF)
        assertEquals(255, rgba[11].toInt() and 0xFF)
    }

    @Test
    fun bug044_applyDoubleExposureUnpremultipliesBeforeEotfAndMixesOnce() {
        val shader = StudioShaders.NODE_EVAL_FRAGMENT_SHADER
        val fnStart = shader.indexOf("vec3 applyDoubleExposure(")
        val fnEnd = shader.indexOf("float portraitSkinLikelihood(")
        assertTrue("applyDoubleExposure function missing", fnStart >= 0 && fnEnd > fnStart)
        val body = shader.substring(fnStart, fnEnd)

        val unpremulIdx = body.indexOf("sampled.rgb / ovA")
        val eotfIdx = body.indexOf("overlaySrgbToLinear(straightSrgb)")
        val mixIdx = body.indexOf("mix(base, blended, ovA)")
        assertTrue("Must unpremultiply overlay RGB before EOTF", unpremulIdx in 0 until eotfIdx)
        assertTrue("Must blend straight linear color using single alpha mix", mixIdx > eotfIdx)
        assertTrue("Must early-return base for zero-alpha overlay pixels", body.contains("if (ovA <= 0.0005) return base;"))
    }

    // --- BUG-045: TIFF16 shader parity with StudioShaders NaN/Inf guard and highlight roll-off ---

    @Test
    fun bug045_tiff16ShaderMatchesDisplayShaderSanitizeAndSoftShoulder() {
        val tiffShader = StudioRawDemosaicShaders.LINEAR_TO_TIFF16_FRAGMENT_SHADER
        val displayShader = StudioShaders.DISPLAY_VIEWPORT_FRAGMENT_SHADER

        assertTrue("TIFF16 shader must define sanitizeDisplayLinear", tiffShader.contains("vec3 sanitizeDisplayLinear(vec3 rawRgb)"))
        assertTrue("TIFF16 shader must guard isnan", tiffShader.contains("isnan(rawRgb.r)"))
        assertTrue("TIFF16 shader must guard isinf", tiffShader.contains("isinf(rawRgb.r)"))
        assertTrue("TIFF16 shader must call sanitizeDisplayLinear", tiffShader.contains("sanitizeDisplayLinear(texture(uSceneTex, vTexCoord).rgb)"))

        assertTrue("TIFF16 shader must use softShoulder", tiffShader.contains("float softShoulder(float x)"))
        assertTrue("TIFF16 shader must match 0.85 knee", tiffShader.contains("const float knee = 0.85;"))
        assertTrue("TIFF16 shader must match hyperbolic shoulder", tiffShader.contains("knee + headroom * (excess / (excess + headroom))"))
        assertFalse("Old mismatched softHighlightRollOff must be removed", tiffShader.contains("softHighlightRollOff"))

        // Sanity check both shaders agree on softShoulder definition
        assertTrue(displayShader.contains("const float knee = 0.85;"))
        assertTrue(displayShader.contains("knee + headroom * (excess / (excess + headroom))"))
    }

    // --- BUG-046: CROP_TRANSFORM order and protected currentFbo key during readback ---

    @Test
    fun bug046_orderedNodesForExecutionAlwaysPlacesCropTransformFirst() {
        val exp = EditGraph.defaultNodeForKind(EditNodeKind.EXPOSURE_TONE, EditNodeId("exp"))
        val wb = EditGraph.defaultNodeForKind(EditNodeKind.WHITE_BALANCE, EditNodeId("wb"))
        val crop = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("crop"))

        val noLayers = EditGraph(
            sourceUri = "content://test/1",
            nodes = listOf(exp, wb, crop)
        )
        assertEquals(
            listOf("crop", "exp", "wb"),
            noLayers.orderedNodesForExecution().map { it.id.value }
        )

        val layer = EditLayer(id = "layer_1", name = "Layer 1", order = 0)
        val layerColor = EditGraph.defaultNodeForKind(EditNodeKind.COLOUR, EditNodeId("l_col")).copy(layerId = layer.id)
        val withLayers = EditGraph(
            sourceUri = "content://test/2",
            nodes = listOf(exp, layerColor, wb, crop),
            layers = listOf(layer)
        )
        assertEquals(
            listOf("crop", "exp", "wb", "l_col"),
            withLayers.orderedNodesForExecution().map { it.id.value }
        )
    }

    @Test
    fun bug046_enforceGeometryFirstAndReadbackProtectedKeys() {
        val exp = compiledDummy("exp", EditGraphGpuBridge.SHADER_KIND_EXPOSURE_TONE)
        val geom = compiledDummy("crop", EditGraphGpuBridge.SHADER_KIND_GEOMETRY_TRANSFORM)
        val grain = compiledDummy("grain", EditGraphGpuBridge.SHADER_KIND_FILM_GRAIN)

        val ordered = OffscreenTileRenderer.enforceGeometryFirst(listOf(exp, grain, geom))
        assertEquals(listOf("crop", "exp", "grain"), ordered.map { it.nodeId.value })

        val protected8 = OffscreenTileRenderer.readbackProtectedKeys(
            OffscreenTileRenderer.KEY_READBACK_RGBA8,
            OffscreenTileRenderer.KEY_PING_A
        )
        assertEquals(
            setOf(OffscreenTileRenderer.KEY_READBACK_RGBA8, OffscreenTileRenderer.KEY_PING_A),
            protected8
        )

        val protected16 = OffscreenTileRenderer.readbackProtectedKeys(
            OffscreenTileRenderer.KEY_READBACK_RGBA16F,
            OffscreenTileRenderer.KEY_SRC_LINEAR
        )
        assertEquals(
            setOf(OffscreenTileRenderer.KEY_READBACK_RGBA16F, OffscreenTileRenderer.KEY_SRC_LINEAR),
            protected16
        )
    }

    // --- BUG-047: One renderer per GLSurfaceView, GL-thread-only updates, safe dispose ---

    @Test
    fun bug047_rendererHandlesDeferredBudgetTrimAndReleaseSafelyWithoutContext() {
        val renderer = PixelEdgeGlRenderer(
            preferHalfFloat16Bit = true,
            maxCachedFbos = 4
        )
        val budget = TileMemoryBudget(
            tileSizePx = 1024,
            overlapHaloPx = 64,
            pyramidMaxPreviewDimPx = 2048,
            maxCachedTextures = 4,
            maxCachedFbos = 6,
            useHalfFloat16Bit = true,
            maxFboPoolBytes = 64L * 1024L * 1024L
        )
        // Must never touch GLES on caller thread
        renderer.updateMemoryBudget(budget)
        renderer.trimGpuCaches(MemoryPressureTier.CRITICAL)
        renderer.trimGpuCaches(MemoryPressureTier.LOW_MEMORY)
        renderer.trimGpuCaches(MemoryPressureTier.MODERATE)
        renderer.markDisposed()
        renderer.onSurfaceCreated(null, null)
        renderer.onDrawFrame(null)
        renderer.releaseGlResources()
        assertFalse(renderer.isContextActive)
    }

    @Test
    fun bug047_editorGlCanvasKeysViewAndRendererByPrecisionAndColorTarget() {
        val source = locateSource("app/src/main/java/com/example/ui/editor/EditorGlCanvas.kt")
        assertTrue(source.contains("key(budget.useHalfFloat16Bit, preferDisplayP3)"))
        assertTrue(source.contains("renderer.markDisposed()"))
        assertFalse(
            "Budget update LaunchedEffect must not call updateMemoryBudget off GL thread as fallback",
            source.contains("?: renderer.updateMemoryBudget(budget)")
        )
    }

    // --- BUG-048: Separate overlay textures for portrait mask, brush map, and double exposure ---

    @Test
    fun bug048_bothRenderersUseDistinctOverlayTexturesForPortraitAndDoubleExposure() {
        val previewSrc = locateSource("app/src/main/java/com/example/core/gpu/PixelEdgeGlRenderer.kt")
        assertTrue(previewSrc.contains("private val overlayTexture = GlOverlayTexture()"))
        assertTrue(previewSrc.contains("private val portraitMaskTexture = GlOverlayTexture()"))
        assertTrue(previewSrc.contains("private val brushMaskTexture = GlOverlayTexture()"))
        assertTrue(previewSrc.contains("portraitMaskTexture.bindAndSyncRgbaBytes("))
        assertTrue(previewSrc.contains("brushMaskTexture.bindAndSyncRgbaBytes("))
        assertTrue(previewSrc.contains("portraitMaskTexture.invalidate()"))
        assertTrue(previewSrc.contains("portraitMaskTexture.release()"))

        val exportSrc = locateSource("app/src/main/java/com/example/core/gpu/OffscreenTileRenderer.kt")
        assertTrue(exportSrc.contains("private val overlayTex = GlOverlayTexture()"))
        assertTrue(exportSrc.contains("private val portraitMaskTex = GlOverlayTexture()"))
        assertTrue(exportSrc.contains("private val brushMaskTex = GlOverlayTexture()"))
        assertTrue(exportSrc.contains("portraitMaskTex.bindAndSyncRgbaBytes("))
        assertTrue(exportSrc.contains("brushMaskTex.bindAndSyncRgbaBytes("))
        assertTrue(exportSrc.contains("portraitMaskTex.release()"))
        assertTrue(exportSrc.contains("brushMaskTex.release()"))
    }

    private fun compiledDummy(id: String, shaderKindId: Int): CompiledGpuNode = CompiledGpuNode(
        nodeId = EditNodeId(id),
        shaderKindId = shaderKindId,
        opacity = 1f,
        blendModeId = 0,
        p0 = 0f,
        p1 = 0f,
        p2 = 0f,
        p3 = 0f,
        cumulativeFingerprint = id.hashCode().toLong()
    )

    private fun locateSource(pathFromRoot: String): String {
        val relative = pathFromRoot.removePrefix("app/")
        val file = listOf(File(pathFromRoot), File(relative)).firstOrNull { it.exists() }
            ?: error("Could not locate $pathFromRoot")
        return file.readText()
    }
}
