package com.example.core.gpu

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Build
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.imaging.ColorPipelineTransform
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.LinearRgba16FBuffer
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Source texture window `(srcLeft, srcTop, srcWidth, srcHeight)` in normalized `[0..1]²` input-image
 * coordinates so tiled geometry passes can read small cropped/warped input regions instead of full 50MP frames.
 */
data class GeometrySourceWindowUv(
    val left: Float = 0f,
    val top: Float = 0f,
    val width: Float = 1f,
    val height: Float = 1f
) {
    companion object {
        val FULL = GeometrySourceWindowUv(0f, 0f, 1f, 1f)
    }
}

/**
 * Bounded raw source region supplied on demand when a heal/clone stroke reads pixels outside
 * the current export tile's padded rect. Exactly one of [sourceBitmap] or [sourceLinear] is
 * non-null; if [sourceBitmap] is provided, ownership transfers to the renderer for recycling.
 */
data class HealSourceRegion(
    val sourceBitmap: Bitmap? = null,
    val sourceLinear: LinearRgba16FBuffer? = null,
    val geomSourceWindowUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
    val sourceCropUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL
)

fun interface HealSourceRegionProvider {
    suspend fun loadRegion(outputRect: PixelRect, maxTargetDimension: Int): HealSourceRegion?
}

/**
 * Offscreen EGL14 tiled renderer for high-resolution (50MP+) image processing.
 * Shares a single EGL context, compiled GLSL shader programs, FBO pool, and mask composer across
 * all tiles in an export session on a dedicated GL thread, executing the exact same GL_RGBA16F
 * scene-referred EditGraph pipeline with zero tile seams and zero OOM spikes.
 */
class OffscreenTileRenderer(
    private val dispatchers: DispatcherProvider,
    private val overlayBitmapProvider: ((String) -> Bitmap?)? = null
) {

    /**
     * Single-tile convenience helper preserving backwards compatibility for callers/tests.
     */
    suspend fun renderTile(
        paddedTileBitmap: Bitmap,
        tileSpec: ImageTileSpec,
        transform: ColorPipelineTransform,
        preferHalfFloat16Bit: Boolean,
        editGraph: EditGraph? = null,
        fullImageWidth: Int = tileSpec.paddedRect.right.coerceAtLeast(paddedTileBitmap.width),
        fullImageHeight: Int = tileSpec.paddedRect.bottom.coerceAtLeast(paddedTileBitmap.height)
    ): AppResult<Bitmap> = withExportSession { session ->
        session.renderTile(
            sourceBitmap = paddedTileBitmap,
            tileSpec = tileSpec,
            transform = transform,
            preferHalfFloat16Bit = preferHalfFloat16Bit,
            editGraph = editGraph,
            fullOutputWidth = fullImageWidth,
            fullOutputHeight = fullImageHeight,
            geomSourceWindowUv = GeometrySourceWindowUv.FULL
        )
    }

    /**
     * Opens a dedicated single-thread EGL14 + GLES 3.0 rendering session for multi-tile exports,
     * compiles all shaders once, and automatically tears down every GL/EGL/thread resource in `finally`.
     */
    suspend fun <T> withExportSession(
        budget: TileMemoryBudget? = null,
        block: suspend (TileRenderSession) -> AppResult<T>
    ): AppResult<T> {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "PixelEdge-ExportGL").apply { isDaemon = true }
        }
        val glDispatcher = executor.asCoroutineDispatcher()
        return try {
            withContext(glDispatcher) {
                when (val openRes = openSessionInternal(budget)) {
                    is AppResult.Success -> {
                        val session = openRes.data
                        try {
                            block(session)
                        } finally {
                            session.close()
                        }
                    }
                    is AppResult.Error -> openRes
                    AppResult.Loading -> AppResult.Loading
                }
            }
        } finally {
            runCatching { glDispatcher.close() }
            runCatching { executor.shutdownNow() }
        }
    }

    private fun openSessionInternal(budget: TileMemoryBudget? = null): AppResult<TileRenderSession> {
        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglInitialized = false
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var pass1: GlShaderProgram? = null
        var maskPass: GlShaderProgram? = null
        var nodePass: GlShaderProgram? = null
        var pass2: GlShaderProgram? = null
        var tiff16Pass: GlShaderProgram? = null

        fun cleanupFailedSession() {
            cleanupEglInitResources(
                hasDisplay = display != EGL14.EGL_NO_DISPLAY,
                eglInitialized = eglInitialized,
                hasSurface = surface != EGL14.EGL_NO_SURFACE,
                hasContext = eglContext != EGL14.EGL_NO_CONTEXT,
                releasePrograms = {
                    runCatching { pass1?.release() }
                    runCatching { maskPass?.release() }
                    runCatching { nodePass?.release() }
                    runCatching { pass2?.release() }
                    runCatching { tiff16Pass?.release() }
                },
                clearCurrent = {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                },
                destroySurface = { EGL14.eglDestroySurface(display, surface) },
                destroyContext = { EGL14.eglDestroyContext(display, eglContext) },
                terminateDisplay = { EGL14.eglTerminate(display) }
            )
            pass1 = null
            maskPass = null
            nodePass = null
            pass2 = null
            tiff16Pass = null
            surface = EGL14.EGL_NO_SURFACE
            eglContext = EGL14.EGL_NO_CONTEXT
            display = EGL14.EGL_NO_DISPLAY
            eglInitialized = false
        }

        fun failInit(message: String, cause: Throwable? = null): AppResult.Error {
            cleanupFailedSession()
            return AppResult.Error(message = message, cause = cause, reason = ErrorReason.IO_FAILURE)
        }

        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) {
                return failInit("EGL display unavailable.")
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                return failInit("EGL init failed.")
            }
            eglInitialized = true

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT_KHR
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0 || configs[0] == null
            ) {
                return failInit("No ES 3.x EGL config available.")
            }

            eglContext = EGL14.eglCreateContext(
                display,
                configs[0],
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE),
                0
            )
            surface = EGL14.eglCreatePbufferSurface(
                display,
                configs[0],
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
                0
            )
            if (eglContext == EGL14.EGL_NO_CONTEXT || surface == EGL14.EGL_NO_SURFACE ||
                !EGL14.eglMakeCurrent(display, surface, surface, eglContext)
            ) {
                return failInit("Failed to bind offscreen EGL context.")
            }

            val compiledPass1 = GlShaderProgram.compileAndLink(
                "TilePass1",
                StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
                StudioShaders.SCENE_LINEAR_FRAGMENT_SHADER
            ).getOrThrow().also { pass1 = it }
            val compiledMaskPass = GlShaderProgram.compileAndLink(
                "TileMaskPass",
                StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
                StudioMaskShaders.MASK_COMPOSE_FRAGMENT_SHADER
            ).getOrThrow().also { maskPass = it }
            val compiledNodePass = GlShaderProgram.compileAndLink(
                "TileNodePass",
                StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
                StudioShaders.NODE_EVAL_FRAGMENT_SHADER
            ).getOrThrow().also { nodePass = it }
            val compiledPass2 = GlShaderProgram.compileAndLink(
                "TilePass2",
                StudioShaders.DISPLAY_VIEWPORT_VERTEX_SHADER,
                StudioShaders.DISPLAY_VIEWPORT_FRAGMENT_SHADER
            ).getOrThrow().also { pass2 = it }
            val compiledTiff16Pass = GlShaderProgram.compileAndLink(
                "TileTiff16Pass",
                StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
                StudioRawDemosaicShaders.LINEAR_TO_TIFF16_FRAGMENT_SHADER
            ).getOrNull().also { tiff16Pass = it }

            AppResult.Success(
                TileRenderSession(
                    display = display,
                    eglContext = eglContext,
                    surface = surface,
                    pass1 = compiledPass1,
                    maskPass = compiledMaskPass,
                    nodePass = compiledNodePass,
                    pass2 = compiledPass2,
                    tiff16Pass = compiledTiff16Pass,
                    budget = budget
                )
            )
        } catch (t: Throwable) {
            failInit(
                message = "Failed to initialize offscreen GPU session: ${t.localizedMessage ?: "unknown"}",
                cause = t
            )
        }
    }

    /**
     * Reusable single-thread EGL + GLES 3.0 session executing any number of full-res tiles.
     */
    inner class TileRenderSession internal constructor(
        private val display: EGLDisplay,
        private val eglContext: EGLContext,
        private val surface: EGLSurface,
        private val pass1: GlShaderProgram,
        private val maskPass: GlShaderProgram,
        private val nodePass: GlShaderProgram,
        private val pass2: GlShaderProgram,
        private val tiff16Pass: GlShaderProgram? = null,
        budget: TileMemoryBudget? = null
    ) : AutoCloseable {

        private val fboPool = GlFramebufferPool(
            maxCapacity = (budget?.maxCachedFbos ?: 4).coerceAtLeast(5),
            maxMemoryBytes = budget?.maxFboPoolBytes ?: 96L * 1024L * 1024L
        )
        private val maxHealEdgePx: Int = if (
            budget == null || budget.maxFboPoolBytes > 48L * 1024L * 1024L
        ) {
            StudioHealingShaders.HEALING_MAX_EXTERNAL_TEX_EDGE_PX
        } else {
            StudioHealingShaders.HEALING_LOW_MEM_EXTERNAL_TEX_EDGE_PX
        }
        private val maskComposer = GlMaskComposer(
            maxCachedMaskFbos = (budget?.maxCachedFbos ?: 4).coerceAtLeast(4),
            maxMemoryBytes = ((budget?.maxFboPoolBytes ?: 96L * 1024L * 1024L) / 2L)
                .coerceAtLeast(16L * 1024L * 1024L),
            maxMaskEntries = budget?.maxMaskCacheEntries ?: 6,
            maxTextureEdgePx = budget?.maxMaskTexEdgePx ?: 512
        )
        private val curveLutTex = GlCurveLutTexture()
        private val overlayTex = GlOverlayTexture()
        private val portraitMaskTex = GlOverlayTexture()
        private val brushMaskTex = GlOverlayTexture()
        private val dirtyTracker = EditGraphDirtyTracker<Unit>(maxCacheEntries = 8)
        private val quad: FloatBuffer = createIdentityQuad()
        private var readbackPixelBuffer: ByteBuffer? = null
        private var closed = false

        fun compileGraphPlan(
            editGraph: EditGraph?,
            fullImageWidth: Int,
            fullImageHeight: Int
        ): CompiledGpuGraphPlan = EditGraphGpuBridge.compile(
            graph = editGraph,
            showBeforeOriginal = false,
            dirtyTracker = dirtyTracker,
            sourceWidth = fullImageWidth,
            sourceHeight = fullImageHeight
        )

        suspend fun renderTile(
            sourceBitmap: Bitmap,
            tileSpec: ImageTileSpec,
            transform: ColorPipelineTransform,
            preferHalfFloat16Bit: Boolean,
            editGraph: EditGraph? = null,
            compiledPlanOverride: CompiledGpuGraphPlan? = null,
            fullOutputWidth: Int = tileSpec.paddedRect.right.coerceAtLeast(sourceBitmap.width),
            fullOutputHeight: Int = tileSpec.paddedRect.bottom.coerceAtLeast(sourceBitmap.height),
            geomSourceWindowUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
            sourceCropUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
            healSourceRegionProvider: HealSourceRegionProvider? = null
        ): AppResult<Bitmap> = renderTileInternal(
            sourceBitmap = sourceBitmap,
            sourceLinear = null,
            tileSpec = tileSpec,
            transform = transform,
            preferHalfFloat16Bit = preferHalfFloat16Bit,
            editGraph = editGraph,
            compiledPlanOverride = compiledPlanOverride,
            fullOutputWidth = fullOutputWidth,
            fullOutputHeight = fullOutputHeight,
            geomSourceWindowUv = geomSourceWindowUv,
            sourceCropUv = sourceCropUv,
            healSourceRegionProvider = healSourceRegionProvider
        )

        suspend fun renderTileFromLinearRgba16F(
            sourceLinear: LinearRgba16FBuffer,
            tileSpec: ImageTileSpec,
            transform: ColorPipelineTransform,
            preferHalfFloat16Bit: Boolean,
            editGraph: EditGraph? = null,
            compiledPlanOverride: CompiledGpuGraphPlan? = null,
            fullOutputWidth: Int = tileSpec.paddedRect.right.coerceAtLeast(sourceLinear.width),
            fullOutputHeight: Int = tileSpec.paddedRect.bottom.coerceAtLeast(sourceLinear.height),
            geomSourceWindowUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
            sourceCropUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
            healSourceRegionProvider: HealSourceRegionProvider? = null
        ): AppResult<Bitmap> = renderTileInternal(
            sourceBitmap = null,
            sourceLinear = sourceLinear,
            tileSpec = tileSpec,
            transform = transform,
            preferHalfFloat16Bit = preferHalfFloat16Bit,
            editGraph = editGraph,
            compiledPlanOverride = compiledPlanOverride,
            fullOutputWidth = fullOutputWidth,
            fullOutputHeight = fullOutputHeight,
            geomSourceWindowUv = geomSourceWindowUv,
            sourceCropUv = sourceCropUv,
            healSourceRegionProvider = healSourceRegionProvider
        )

        /**
         * Renders a tile through the `GL_RGBA16F` EditGraph and reads back **true 16-bit unsigned
         * interleaved RGB** samples (`R, G, B`) for streaming `Tiff16Writer` export.
         */
        suspend fun renderTileToU16Rgb(
            sourceBitmap: Bitmap?,
            sourceLinear: LinearRgba16FBuffer?,
            tileSpec: ImageTileSpec,
            transform: ColorPipelineTransform,
            preferHalfFloat16Bit: Boolean,
            editGraph: EditGraph? = null,
            compiledPlanOverride: CompiledGpuGraphPlan? = null,
            fullOutputWidth: Int,
            fullOutputHeight: Int,
            geomSourceWindowUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
            sourceCropUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
            healSourceRegionProvider: HealSourceRegionProvider? = null
        ): AppResult<ShortArray> {
            if (closed) {
                return AppResult.Error("Offscreen GPU session already closed.", reason = ErrorReason.IO_FAILURE)
            }
            val srcW = sourceLinear?.width ?: sourceBitmap?.width ?: 0
            val srcH = sourceLinear?.height ?: sourceBitmap?.height ?: 0
            val outTileW = tileSpec.paddedRect.width
            val outTileH = tileSpec.paddedRect.height
            if (srcW <= 0 || srcH <= 0 || outTileW <= 0 || outTileH <= 0) {
                return AppResult.Error("Invalid tile dimensions.", reason = ErrorReason.CORRUPTED_IMAGE)
            }
            if (!EGL14.eglMakeCurrent(display, surface, surface, eglContext)) {
                return AppResult.Error("Lost offscreen EGL context.", reason = ErrorReason.IO_FAILURE)
            }

            var srcTexId = 0
            return try {
                srcTexId = uploadTileSourceTexture(sourceBitmap, sourceLinear)
                    ?: return AppResult.Error("Failed to upload source tile texture.", reason = ErrorReason.IO_FAILURE)

                val executed = executeGraphOnTile(
                    srcTexId = srcTexId,
                    srcW = srcW,
                    srcH = srcH,
                    tileSpec = tileSpec,
                    transform = transform,
                    preferHalfFloat16Bit = preferHalfFloat16Bit,
                    editGraph = editGraph,
                    compiledPlanOverride = compiledPlanOverride,
                    fullOutputWidth = fullOutputWidth,
                    fullOutputHeight = fullOutputHeight,
                    geomSourceWindowUv = geomSourceWindowUv,
                    sourceCropUv = sourceCropUv,
                    healSourceRegionProvider = healSourceRegionProvider
                ) ?: return AppResult.Error("Failed to evaluate EditGraph on tile.", reason = ErrorReason.IO_FAILURE)
                val currentFbo = executed.target

                val coreW = tileSpec.coreRect.width.coerceIn(1, outTileW - tileSpec.insetLeft)
                val coreH = tileSpec.coreRect.height.coerceIn(1, outTileH - tileSpec.insetTop)
                val outRgb = ShortArray(coreW * coreH * 3)

                val t16Program = tiff16Pass
                if (t16Program != null && preferHalfFloat16Bit) {
                    val f16Fbo = fboPool.acquireOrCreate(
                        key = KEY_READBACK_RGBA16F,
                        width = outTileW,
                        height = outTileH,
                        preferHalfFloat16Bit = true,
                        protectedKeys = readbackProtectedKeys(KEY_READBACK_RGBA16F, executed.fboKey)
                    )
                    if (f16Fbo != null && f16Fbo.precision == RenderTargetPrecision.RGBA16F_LINEAR) {
                        while (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
                            // drain stale errors before probing half-float readback
                        }
                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f16Fbo.fboId)
                        GLES30.glViewport(0, 0, outTileW, outTileH)
                        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                        t16Program.use()
                        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, currentFbo.textureId)
                        t16Program.setInt("uSceneTex", 0)
                        t16Program.setMat3("uWorkingToOutputMatrix", transform.workingToOutputMatrix3x3)
                        val rollOff = editGraph?.sceneToneRollOffAmount(transform.enableSceneToneMapping)
                            ?: if (transform.enableSceneToneMapping) 1f else 0f
                        t16Program.setInt("uToneMapEnabled", if (transform.enableSceneToneMapping && rollOff > 0.001f) 1 else 0)
                        t16Program.setFloat("uToneRollOffAmount", rollOff)
                        drawQuad(quad)

                        val requiredBytes = coreW * coreH * 8 // 4 x uint16/half
                        val halfBuf = acquireReadbackBuffer(requiredBytes)
                        halfBuf.clear()
                        halfBuf.limit(requiredBytes)
                        val shortView = halfBuf.asShortBuffer()
                        shortView.clear()
                        GLES30.glReadPixels(
                            tileSpec.insetLeft,
                            tileSpec.insetTop,
                            coreW,
                            coreH,
                            GLES30.GL_RGBA,
                            GLES30.GL_HALF_FLOAT,
                            halfBuf
                        )
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

                        if (GLES30.glGetError() == GLES30.GL_NO_ERROR) {
                            var dst = 0
                            val pixelCount = coreW * coreH
                            for (i in 0 until pixelCount) {
                                val base = i * 4
                                val r = HalfFloatCodec.halfToFloat(shortView.get(base)).coerceIn(0f, 1f)
                                val g = HalfFloatCodec.halfToFloat(shortView.get(base + 1)).coerceIn(0f, 1f)
                                val b = HalfFloatCodec.halfToFloat(shortView.get(base + 2)).coerceIn(0f, 1f)
                                outRgb[dst++] = (r * 65535f).roundToInt().coerceIn(0, 65535).toShort()
                                outRgb[dst++] = (g * 65535f).roundToInt().coerceIn(0, 65535).toShort()
                                outRgb[dst++] = (b * 65535f).roundToInt().coerceIn(0, 65535).toShort()
                            }
                            return AppResult.Success(outRgb)
                        }
                    }
                }

                // Never silently write 8-bit data inside a 16-bit TIFF container.
                return AppResult.Error(
                    message = "True 16-bit GPU readback (GL_HALF_FLOAT) is unavailable on this device. " +
                        "Export as PNG, JPEG, or WebP instead of 16-bit TIFF.",
                    reason = ErrorReason.IO_FAILURE
                )
            } catch (t: Throwable) {
                AppResult.Error(
                    message = "Offscreen 16-bit TIFF tile render failed: ${t.localizedMessage ?: "unknown"}",
                    cause = t,
                    reason = ErrorReason.IO_FAILURE
                )
            } finally {
                if (srcTexId != 0) {
                    runCatching { GLES30.glDeleteTextures(1, intArrayOf(srcTexId), 0) }
                }
            }
        }

        private suspend fun renderTileInternal(
            sourceBitmap: Bitmap?,
            sourceLinear: LinearRgba16FBuffer?,
            tileSpec: ImageTileSpec,
            transform: ColorPipelineTransform,
            preferHalfFloat16Bit: Boolean,
            editGraph: EditGraph? = null,
            compiledPlanOverride: CompiledGpuGraphPlan? = null,
            fullOutputWidth: Int,
            fullOutputHeight: Int,
            geomSourceWindowUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
            sourceCropUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
            healSourceRegionProvider: HealSourceRegionProvider? = null
        ): AppResult<Bitmap> {
            if (closed) {
                return AppResult.Error("Offscreen GPU session already closed.", reason = ErrorReason.IO_FAILURE)
            }
            val srcW = sourceLinear?.width ?: sourceBitmap?.width ?: 0
            val srcH = sourceLinear?.height ?: sourceBitmap?.height ?: 0
            val outTileW = tileSpec.paddedRect.width
            val outTileH = tileSpec.paddedRect.height
            if (srcW <= 0 || srcH <= 0 || outTileW <= 0 || outTileH <= 0) {
                return AppResult.Error("Invalid tile dimensions.", reason = ErrorReason.CORRUPTED_IMAGE)
            }

            if (!EGL14.eglMakeCurrent(display, surface, surface, eglContext)) {
                return AppResult.Error("Lost offscreen EGL context.", reason = ErrorReason.IO_FAILURE)
            }

            var srcTexId = 0
            return try {
                srcTexId = uploadTileSourceTexture(sourceBitmap, sourceLinear)
                    ?: return AppResult.Error("Failed to allocate GPU source tile texture.", reason = ErrorReason.IO_FAILURE)

                val executed = executeGraphOnTile(
                    srcTexId = srcTexId,
                    srcW = srcW,
                    srcH = srcH,
                    tileSpec = tileSpec,
                    transform = transform,
                    preferHalfFloat16Bit = preferHalfFloat16Bit,
                    editGraph = editGraph,
                    compiledPlanOverride = compiledPlanOverride,
                    fullOutputWidth = fullOutputWidth,
                    fullOutputHeight = fullOutputHeight,
                    geomSourceWindowUv = geomSourceWindowUv,
                    sourceCropUv = sourceCropUv,
                    healSourceRegionProvider = healSourceRegionProvider
                ) ?: return AppResult.Error("Failed to evaluate EditGraph on tile.", reason = ErrorReason.IO_FAILURE)
                val currentFbo = executed.target
                // Continue directly to Pass 2 readback using currentFbo

                // Pass 2: Final Scene Linear FBO -> RGBA8 Readback FBO matching exact output tile size
                val readbackFbo = fboPool.acquireOrCreate(
                    key = KEY_READBACK_RGBA8,
                    width = outTileW,
                    height = outTileH,
                    preferHalfFloat16Bit = false,
                    protectedKeys = readbackProtectedKeys(KEY_READBACK_RGBA8, executed.fboKey)
                ) ?: return AppResult.Error("Failed to create RGBA8 readback FBO.", reason = ErrorReason.IO_FAILURE)

                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, readbackFbo.fboId)
                GLES30.glViewport(0, 0, outTileW, outTileH)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                pass2.use()
                val whiteFallbackId = maskComposer.fallbackWhiteTextureId()
                if (currentFbo.textureId == 0 || whiteFallbackId == 0) {
                    return AppResult.Error("Invalid GPU texture handle during tile display pass.", reason = ErrorReason.IO_FAILURE)
                }
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, currentFbo.textureId)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, whiteFallbackId)
                pass2.setInt("uSceneTex", 0)
                pass2.setInt("uMaskOverlayTex", 1)
                pass2.setFloat("uMaskOverlayAlpha", 0f)
                pass2.setMat3("uWorkingToOutputMatrix", transform.workingToOutputMatrix3x3)
                val rollOff = editGraph?.sceneToneRollOffAmount(transform.enableSceneToneMapping)
                    ?: if (transform.enableSceneToneMapping) 1f else 0f
                pass2.setInt("uToneMapEnabled", if (transform.enableSceneToneMapping && rollOff > 0.001f) 1 else 0)
                pass2.setFloat("uToneRollOffAmount", rollOff)
                pass2.setFloat("uImageAspect", 1f)
                pass2.setFloat("uViewportAspect", 1f)
                pass2.setFloat("uScale", 1f)
                pass2.setVec2("uPanNdc", 0f, 0f)
                drawQuad(quad)

                val coreW = tileSpec.coreRect.width.coerceIn(1, outTileW - tileSpec.insetLeft)
                val coreH = tileSpec.coreRect.height.coerceIn(1, outTileH - tileSpec.insetTop)
                val requiredBytes = coreW * coreH * 4
                val pixelBuf = acquireReadbackBuffer(requiredBytes)
                pixelBuf.clear()
                pixelBuf.limit(requiredBytes)
                GLES30.glReadPixels(
                    tileSpec.insetLeft,
                    tileSpec.insetTop,
                    coreW,
                    coreH,
                    GLES30.GL_RGBA,
                    GLES30.GL_UNSIGNED_BYTE,
                    pixelBuf
                )
                pixelBuf.rewind()
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

                val outBitmap = createColorTaggedBitmap(coreW, coreH, transform.outputTarget)
                outBitmap.copyPixelsFromBuffer(pixelBuf)
                AppResult.Success(outBitmap)
            } catch (t: Throwable) {
                AppResult.Error(
                    message = "Offscreen GPU tile render failed: ${t.localizedMessage ?: "unknown"}",
                    cause = t,
                    reason = ErrorReason.IO_FAILURE
                )
            } finally {
                if (srcTexId != 0) {
                    runCatching { GLES30.glDeleteTextures(1, intArrayOf(srcTexId), 0) }
                }
            }
        }

        private fun uploadTileSourceTexture(
            sourceBitmap: Bitmap?,
            sourceLinear: LinearRgba16FBuffer?
        ): Int? {
            val texIds = IntArray(1)
            GLES30.glGenTextures(1, texIds, 0)
            val srcTexId = texIds[0]
            if (srcTexId == 0) return null
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTexId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            if (sourceLinear != null) {
                val halfBuf = sourceLinear.halfFloatRgba
                halfBuf.position(0)
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D,
                    0,
                    GLES30.GL_RGBA16F,
                    sourceLinear.width,
                    sourceLinear.height,
                    0,
                    GLES30.GL_RGBA,
                    GLES30.GL_HALF_FLOAT,
                    halfBuf
                )
            } else if (sourceBitmap != null && !sourceBitmap.isRecycled) {
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, sourceBitmap, 0)
            } else {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                GLES30.glDeleteTextures(1, intArrayOf(srcTexId), 0)
                return null
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            return srcTexId
        }

        private suspend fun executeGraphOnTile(
            srcTexId: Int,
            srcW: Int,
            srcH: Int,
            tileSpec: ImageTileSpec,
            transform: ColorPipelineTransform,
            preferHalfFloat16Bit: Boolean,
            editGraph: EditGraph?,
            compiledPlanOverride: CompiledGpuGraphPlan?,
            fullOutputWidth: Int,
            fullOutputHeight: Int,
            geomSourceWindowUv: GeometrySourceWindowUv,
            sourceCropUv: GeometrySourceWindowUv,
            healSourceRegionProvider: HealSourceRegionProvider?
        ): ExecutedTileTarget? {
            val outTileW = tileSpec.paddedRect.width
            val outTileH = tileSpec.paddedRect.height
            val compiledPlan = compiledPlanOverride ?: compileGraphPlan(
                editGraph = editGraph,
                fullImageWidth = fullOutputWidth,
                fullImageHeight = fullOutputHeight
            )
            val activeNodes = enforceGeometryFirst(compiledPlan.activeNodes)
            val hasActiveGeomNode = activeNodes.any {
                it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_GEOMETRY_TRANSFORM
            }
            val linearFboW = if (hasActiveGeomNode) srcW else outTileW
            val linearFboH = if (hasActiveGeomNode) srcH else outTileH

            val srcLinearFbo = fboPool.acquireOrCreate(
                key = KEY_SRC_LINEAR,
                width = linearFboW,
                height = linearFboH,
                preferHalfFloat16Bit = preferHalfFloat16Bit,
                protectedKeys = setOf(KEY_SRC_LINEAR)
            ) ?: return null

            // Pass 1: Source Tile -> Linear Scene-Referred FBO (GL_RGBA16F)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, srcLinearFbo.fboId)
            GLES30.glViewport(0, 0, linearFboW, linearFboH)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            pass1.use()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTexId)
            pass1.setInt("uSourceTex", 0)
            pass1.setInt("uInputTransferId", transform.inputProfile.shaderTransferId)
            pass1.setMat3("uInputToWorkingMatrix", transform.inputToWorkingMatrix3x3)
            if (hasActiveGeomNode) {
                pass1.setVec4("uSourceCropUv", 0f, 0f, 1f, 1f)
            } else {
                pass1.setVec4(
                    "uSourceCropUv",
                    sourceCropUv.left,
                    sourceCropUv.top,
                    sourceCropUv.width.coerceAtLeast(1e-4f),
                    sourceCropUv.height.coerceAtLeast(1e-4f)
                )
            }
            drawQuad(quad)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

            val fullW = fullOutputWidth.coerceAtLeast(outTileW).toFloat()
            val fullH = fullOutputHeight.coerceAtLeast(outTileH).toFloat()
            val outTileUvLeft = (tileSpec.paddedRect.left / fullW).coerceIn(0f, 1f)
            val outTileUvTop = (tileSpec.paddedRect.top / fullH).coerceIn(0f, 1f)
            val outTileUvW = (outTileW / fullW).coerceIn(1e-4f, 1f)
            val outTileUvH = (outTileH / fullH).coerceIn(1e-4f, 1f)
            val fullAspect = fullW / fullH.coerceAtLeast(1f)

            var currentFbo = srcLinearFbo
            var currentFboKey = KEY_SRC_LINEAR
            if (activeNodes.isNotEmpty()) {
                val pingA = fboPool.acquireOrCreate(
                    key = KEY_PING_A,
                    width = outTileW,
                    height = outTileH,
                    preferHalfFloat16Bit = preferHalfFloat16Bit,
                    protectedKeys = setOf(KEY_SRC_LINEAR, KEY_PING_A, KEY_PING_B)
                ) ?: return null
                val pingB = fboPool.acquireOrCreate(
                    key = KEY_PING_B,
                    width = outTileW,
                    height = outTileH,
                    preferHalfFloat16Bit = preferHalfFloat16Bit,
                    protectedKeys = setOf(KEY_SRC_LINEAR, KEY_PING_A, KEY_PING_B)
                ) ?: return null

                var nextFbo = pingA
                var nextFboKey = KEY_PING_A
                for ((nodeIndex, node) in activeNodes.withIndex()) {
                    val isGeomNode = node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_GEOMETRY_TRANSFORM
                    val heal = node.healPayload
                    val healExternal = if (
                        node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_HEAL_RETOUCH &&
                        heal != null && heal.count > 0 &&
                        healSourceRegionProvider != null
                    ) {
                        val neededRect = StudioHealingShaders.computeRequiredExternalRectPx(
                            healPayload = heal,
                            tilePaddedRect = tileSpec.paddedRect,
                            fullImageWidth = fullOutputWidth,
                            fullImageHeight = fullOutputHeight
                        )
                        if (neededRect != null) {
                            prepareHealSourceFbo(
                                neededRect = neededRect,
                                precedingNodes = activeNodes.subList(0, nodeIndex),
                                healSourceRegionProvider = healSourceRegionProvider,
                                transform = transform,
                                preferHalfFloat16Bit = preferHalfFloat16Bit,
                                fullOutputWidth = fullOutputWidth,
                                fullOutputHeight = fullOutputHeight
                            )?.let { fbo -> fbo to neededRect }
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                    val composedMask = if (!isGeomNode) {
                        maskComposer.composeEffectiveMask(
                            program = maskPass,
                            quadBuffer = quad,
                            nodeMask = node.mask,
                            layerMask = node.layerMask,
                            sceneInputTextureId = currentFbo.textureId,
                            targetWidth = outTileW,
                            targetHeight = outTileH,
                            fullImageAspect = fullAspect,
                            preferHalfFloat = preferHalfFloat16Bit,
                            uvLeft = outTileUvLeft,
                            uvTop = outTileUvTop,
                            uvWidth = outTileUvW,
                            uvHeight = outTileUvH
                        )
                    } else {
                        null
                    }

                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nextFbo.fboId)
                    GLES30.glViewport(0, 0, nextFbo.width, nextFbo.height)
                    GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                    nodePass.use()

                    if (currentFbo.textureId == 0) return null
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, currentFbo.textureId)
                    nodePass.setInt("uInputTex", 0)
                    val lutTexId = curveLutTex.bindAndSync(node.curveLut, preferHalfFloat16Bit, GLES30.GL_TEXTURE1)
                    if (lutTexId == 0) return null
                    nodePass.setInt("uCurveLutTex", 1)

                    val hasMaskTex = composedMask != null && composedMask.textureId != 0
                    val boundMaskTexId = composedMask?.textureId?.takeIf { hasMaskTex }
                        ?: maskComposer.fallbackWhiteTextureId()
                    if (boundMaskTexId == 0) return null
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boundMaskTexId)
                    nodePass.setInt("uNodeMaskTex", 2)
                    nodePass.setInt("uHasNodeMaskTex", if (hasMaskTex) 1 else 0)

                    val hasOverlayTex = if (node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_PORTRAIT_RETOUCH) {
                        val pp = node.portraitParams
                        if (pp != null) {
                            val asp = (fullOutputWidth.coerceAtLeast(1).toFloat() / fullOutputHeight.coerceAtLeast(1).toFloat())
                            val maskW = if (asp >= 1f) 256 else (256f * asp).toInt().coerceAtLeast(64)
                            val maskH = if (asp >= 1f) (256f / asp).toInt().coerceAtLeast(64) else 256
                            portraitMaskTex.bindAndSyncRgbaBytes(
                                cacheKey = "${node.overlayAssetId}:${maskW}x$maskH",
                                width = maskW,
                                height = maskH,
                                textureUnit = GLES30.GL_TEXTURE3
                            ) {
                                val regions = pp.activeRegions()
                                if (regions.isEmpty()) null
                                else com.example.core.imaging.PortraitRetouchEngine
                                    .rasterizeMasks(regions, maskW, maskH, guideLuma = null)
                                    .toRgbaBytes()
                            }
                        } else {
                            portraitMaskTex.bindAndSync(null, GLES30.GL_TEXTURE3, null)
                        }
                    } else if (node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_BRUSH_ADJUST) {
                        val bp = node.brushParams
                        if (bp != null && bp.strokes.isNotEmpty()) {
                            val asp = (fullOutputWidth.coerceAtLeast(1).toFloat() / fullOutputHeight.coerceAtLeast(1).toFloat())
                            val maxEdge = EditGraphGpuBridge.BRUSH_ADJUST_MAP_MAX_EDGE
                            val mapW = if (asp >= 1f) maxEdge else (maxEdge * asp).toInt().coerceAtLeast(64)
                            val mapH = if (asp >= 1f) (maxEdge / asp).toInt().coerceAtLeast(64) else maxEdge
                            brushMaskTex.bindAndSyncRgbaBytes(
                                cacheKey = "${node.overlayAssetId}:${mapW}x$mapH",
                                width = mapW,
                                height = mapH,
                                textureUnit = GLES30.GL_TEXTURE3
                            ) {
                                EditGraphGpuBridge.rasterizeBrushAdjustMap(bp, mapW, mapH)
                            }
                        } else {
                            brushMaskTex.bindAndSync(null, GLES30.GL_TEXTURE3, null)
                        }
                    } else {
                        overlayTex.bindAndSync(
                            assetId = if (node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_DOUBLE_EXPOSURE) node.overlayAssetId else null,
                            textureUnit = GLES30.GL_TEXTURE3,
                            bitmapProvider = overlayBitmapProvider
                        )
                    }
                    nodePass.setInt("uOverlayTex", 3)
                    nodePass.setInt("uHasOverlayTex", if (hasOverlayTex) 1 else 0)

                    nodePass.setInt("uNodeKind", node.shaderKindId)
                    nodePass.setInt("uBlendMode", node.blendModeId)
                    nodePass.setFloat("uOpacity", node.opacity)

                    if (isGeomNode) {
                        val subCropLeft = node.p0 + outTileUvLeft * node.p2
                        val subCropTop = node.p1 + outTileUvTop * node.p3
                        val subCropWidth = outTileUvW * node.p2
                        val subCropHeight = outTileUvH * node.p3
                        nodePass.setVec4("uParams", subCropLeft, subCropTop, subCropWidth, subCropHeight)
                        nodePass.setVec4(
                            "uGeomSourceWindow",
                            geomSourceWindowUv.left,
                            geomSourceWindowUv.top,
                            geomSourceWindowUv.width.coerceAtLeast(1e-4f),
                            geomSourceWindowUv.height.coerceAtLeast(1e-4f)
                        )
                    } else {
                        nodePass.setVec4("uParams", node.p0, node.p1, node.p2, node.p3)
                        nodePass.setVec4("uGeomSourceWindow", 0f, 0f, 1f, 1f)
                    }
                    nodePass.setVec4("uParams2", node.p4, node.p5, node.p6, node.p7)
                    nodePass.setVec4("uMaskParams", node.mask.maskType.toFloat(), node.mask.inverted, node.mask.feather, 0f)

                    val wheels = node.colorWheels
                    if (wheels != null) {
                        val s = wheels.shadowsRgba
                        val m = wheels.midtonesRgba
                        val h = wheels.highlightsRgba
                        nodePass.setVec4("uWheelShadows", s[0], s[1], s[2], s[3])
                        nodePass.setVec4("uWheelMidtones", m[0], m[1], m[2], m[3])
                        nodePass.setVec4("uWheelHighlights", h[0], h[1], h[2], h[3])
                    } else {
                        nodePass.setVec4("uWheelShadows", 0f, 0f, 0f, 0f)
                        nodePass.setVec4("uWheelMidtones", 0f, 0f, 0f, 0f)
                        nodePass.setVec4("uWheelHighlights", 0f, 0f, 0f, 0f)
                    }
                    nodePass.setMat3(
                        "uGeomMatrix",
                        node.geometry?.inverseHomographyColMajor3x3 ?: GeometryTransformEngine.MATRIX_IDENTITY_3X3
                    )
                    val healExtTexId = healExternal?.first?.textureId ?: 0
                    if (healExtTexId != 0 && healExternal != null) {
                        val extRect = healExternal.second
                        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, healExtTexId)
                        nodePass.setInt("uHealSrcTex", 4)
                        nodePass.setInt("uHasHealSrcTex", 1)
                        nodePass.setVec4(
                            "uHealSrcUvWindow",
                            (extRect.left / fullW).coerceIn(0f, 1f),
                            (extRect.top / fullH).coerceIn(0f, 1f),
                            (extRect.width / fullW).coerceIn(1e-4f, 1f),
                            (extRect.height / fullH).coerceIn(1e-4f, 1f)
                        )
                    } else {
                        nodePass.setInt("uHealSrcTex", 4)
                        nodePass.setInt("uHasHealSrcTex", 0)
                        nodePass.setVec4("uHealSrcUvWindow", 0f, 0f, 1f, 1f)
                    }
                    if (heal != null && heal.count > 0) {
                        nodePass.setInt("uHealCount", heal.count)
                        nodePass.setVec4Array("uHealGeom", heal.geomVec4, heal.count)
                        nodePass.setVec4Array("uHealPatch", heal.patchVec4, heal.count)
                        nodePass.setVec4Array("uHealMeta", heal.metaVec4, heal.count)
                    } else {
                        nodePass.setInt("uHealCount", 0)
                    }
                    val selective = node.selectivePayload
                    if (selective != null && selective.count > 0) {
                        nodePass.setInt("uSelectiveCount", selective.count)
                        nodePass.setVec4Array("uSelectiveGeom", selective.geomVec4, selective.count)
                        nodePass.setVec4Array("uSelectiveSample", selective.sampleVec4, selective.count)
                        nodePass.setVec4Array("uSelectiveAdj", selective.adjVec4, selective.count)
                    } else {
                        nodePass.setInt("uSelectiveCount", 0)
                    }
                    nodePass.setVec2("uTexelSize", 1f / nextFbo.width, 1f / nextFbo.height)
                    nodePass.setVec4("uTileUvWindow", outTileUvLeft, outTileUvTop, outTileUvW, outTileUvH)
                    nodePass.setFloat("uFullImageAspect", fullAspect)
                    drawQuad(quad)
                    if (healExtTexId != 0) {
                        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                    }

                    currentFbo = nextFbo
                    currentFboKey = nextFboKey
                    if (currentFbo === pingA) {
                        nextFbo = pingB
                        nextFboKey = KEY_PING_B
                    } else {
                        nextFbo = pingA
                        nextFboKey = KEY_PING_A
                    }
                }
            }
            return ExecutedTileTarget(fboKey = currentFboKey, target = currentFbo)
        }

        /**
         * Decodes and converts only the bounded out-of-tile region needed by active heal/clone
         * strokes into a small pooled linear FBO so `uHealSrcTex` matches `uInputTex`'s working
         * color space (and any preceding geometry/tone passes) without any full-image allocation.
         */
        private suspend fun prepareHealSourceFbo(
            neededRect: PixelRect,
            precedingNodes: List<CompiledGpuNode>,
            healSourceRegionProvider: HealSourceRegionProvider,
            transform: ColorPipelineTransform,
            preferHalfFloat16Bit: Boolean,
            fullOutputWidth: Int,
            fullOutputHeight: Int
        ): GlFramebufferTarget? {
            val region = healSourceRegionProvider.loadRegion(neededRect, maxHealEdgePx) ?: return null
            var extRawTexId = 0
            return try {
                if (!EGL14.eglMakeCurrent(display, surface, surface, eglContext)) {
                    return null
                }
                val rawSrcW = region.sourceLinear?.width ?: region.sourceBitmap?.width ?: return null
                val rawSrcH = region.sourceLinear?.height ?: region.sourceBitmap?.height ?: return null
                extRawTexId = uploadTileSourceTexture(region.sourceBitmap, region.sourceLinear) ?: return null

                val (extW, extH) = StudioHealingShaders.computeExternalTargetSize(neededRect, maxHealEdgePx)
                val fullW = fullOutputWidth.coerceAtLeast(1).toFloat()
                val fullH = fullOutputHeight.coerceAtLeast(1).toFloat()
                val extUvLeft = (neededRect.left / fullW).coerceIn(0f, 1f)
                val extUvTop = (neededRect.top / fullH).coerceIn(0f, 1f)
                val extUvW = (neededRect.width / fullW).coerceIn(1e-4f, 1f)
                val extUvH = (neededRect.height / fullH).coerceIn(1e-4f, 1f)
                val fullAspect = fullW / fullH

                val hasPrecedingGeom = precedingNodes.any {
                    it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_GEOMETRY_TRANSFORM
                }
                val healProtected = setOf(
                    KEY_SRC_LINEAR, KEY_PING_A, KEY_PING_B, KEY_HEAL_SRC_A, KEY_HEAL_SRC_B
                )
                val pass1W = if (hasPrecedingGeom) rawSrcW.coerceIn(1, maxHealEdgePx) else extW
                val pass1H = if (hasPrecedingGeom) rawSrcH.coerceIn(1, maxHealEdgePx) else extH
                val fboA = fboPool.acquireOrCreate(
                    key = KEY_HEAL_SRC_A,
                    width = pass1W,
                    height = pass1H,
                    preferHalfFloat16Bit = preferHalfFloat16Bit,
                    protectedKeys = healProtected
                ) ?: return null

                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboA.fboId)
                GLES30.glViewport(0, 0, pass1W, pass1H)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                pass1.use()
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, extRawTexId)
                pass1.setInt("uSourceTex", 0)
                pass1.setInt("uInputTransferId", transform.inputProfile.shaderTransferId)
                pass1.setMat3("uInputToWorkingMatrix", transform.inputToWorkingMatrix3x3)
                if (hasPrecedingGeom) {
                    pass1.setVec4("uSourceCropUv", 0f, 0f, 1f, 1f)
                } else {
                    pass1.setVec4(
                        "uSourceCropUv",
                        region.sourceCropUv.left,
                        region.sourceCropUv.top,
                        region.sourceCropUv.width.coerceAtLeast(1e-4f),
                        region.sourceCropUv.height.coerceAtLeast(1e-4f)
                    )
                }
                drawQuad(quad)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

                var cur = fboA
                var geomApplied = false
                for (prev in precedingNodes) {
                    val isGeom = prev.shaderKindId == EditGraphGpuBridge.SHADER_KIND_GEOMETRY_TRANSFORM
                    val isPointwise = prev.shaderKindId in HEAL_SRC_POINTWISE_SHADER_KINDS
                    if (!isGeom && !isPointwise) continue

                    val preGeomSpace = hasPrecedingGeom && !geomApplied && !isGeom
                    val stepW = if (preGeomSpace) pass1W else extW
                    val stepH = if (preGeomSpace) pass1H else extH
                    val stepUvLeft = if (preGeomSpace) region.geomSourceWindowUv.left else extUvLeft
                    val stepUvTop = if (preGeomSpace) region.geomSourceWindowUv.top else extUvTop
                    val stepUvW = if (preGeomSpace) region.geomSourceWindowUv.width.coerceAtLeast(1e-4f) else extUvW
                    val stepUvH = if (preGeomSpace) region.geomSourceWindowUv.height.coerceAtLeast(1e-4f) else extUvH

                    val dstKey = if (cur.fboId == fboA.fboId) KEY_HEAL_SRC_B else KEY_HEAL_SRC_A
                    val dst = fboPool.acquireOrCreate(
                        key = dstKey,
                        width = stepW,
                        height = stepH,
                        preferHalfFloat16Bit = preferHalfFloat16Bit,
                        protectedKeys = healProtected
                    ) ?: break
                    val composedMask = if (!isGeom) {
                        maskComposer.composeEffectiveMask(
                            program = maskPass,
                            quadBuffer = quad,
                            nodeMask = prev.mask,
                            layerMask = prev.layerMask,
                            sceneInputTextureId = cur.textureId,
                            targetWidth = stepW,
                            targetHeight = stepH,
                            fullImageAspect = fullAspect,
                            preferHalfFloat = preferHalfFloat16Bit,
                            uvLeft = stepUvLeft,
                            uvTop = stepUvTop,
                            uvWidth = stepUvW,
                            uvHeight = stepUvH
                        )
                    } else {
                        null
                    }
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dst.fboId)
                    GLES30.glViewport(0, 0, stepW, stepH)
                    GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                    nodePass.use()
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cur.textureId)
                    nodePass.setInt("uInputTex", 0)
                    val lutId = curveLutTex.bindAndSync(prev.curveLut, preferHalfFloat16Bit, GLES30.GL_TEXTURE1)
                    if (lutId == 0) break
                    nodePass.setInt("uCurveLutTex", 1)
                    val hasMaskTex = composedMask != null && composedMask.textureId != 0
                    val boundMaskId = composedMask?.textureId?.takeIf { hasMaskTex }
                        ?: maskComposer.fallbackWhiteTextureId()
                    if (boundMaskId == 0) break
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boundMaskId)
                    nodePass.setInt("uNodeMaskTex", 2)
                    nodePass.setInt("uHasNodeMaskTex", if (hasMaskTex) 1 else 0)
                    nodePass.setInt("uOverlayTex", 3)
                    nodePass.setInt("uHasOverlayTex", 0)
                    nodePass.setInt("uNodeKind", prev.shaderKindId)
                    nodePass.setInt("uBlendMode", prev.blendModeId)
                    nodePass.setFloat("uOpacity", prev.opacity)
                    if (isGeom) {
                        nodePass.setVec4(
                            "uParams",
                            prev.p0 + extUvLeft * prev.p2,
                            prev.p1 + extUvTop * prev.p3,
                            extUvW * prev.p2,
                            extUvH * prev.p3
                        )
                        nodePass.setVec4(
                            "uGeomSourceWindow",
                            region.geomSourceWindowUv.left,
                            region.geomSourceWindowUv.top,
                            region.geomSourceWindowUv.width.coerceAtLeast(1e-4f),
                            region.geomSourceWindowUv.height.coerceAtLeast(1e-4f)
                        )
                        geomApplied = true
                    } else {
                        nodePass.setVec4("uParams", prev.p0, prev.p1, prev.p2, prev.p3)
                        nodePass.setVec4("uGeomSourceWindow", 0f, 0f, 1f, 1f)
                    }
                    nodePass.setVec4("uParams2", prev.p4, prev.p5, prev.p6, prev.p7)
                    nodePass.setVec4("uMaskParams", prev.mask.maskType.toFloat(), prev.mask.inverted, prev.mask.feather, 0f)
                    val wheels = prev.colorWheels
                    if (wheels != null) {
                        val s = wheels.shadowsRgba
                        val m = wheels.midtonesRgba
                        val h = wheels.highlightsRgba
                        nodePass.setVec4("uWheelShadows", s[0], s[1], s[2], s[3])
                        nodePass.setVec4("uWheelMidtones", m[0], m[1], m[2], m[3])
                        nodePass.setVec4("uWheelHighlights", h[0], h[1], h[2], h[3])
                    } else {
                        nodePass.setVec4("uWheelShadows", 0f, 0f, 0f, 0f)
                        nodePass.setVec4("uWheelMidtones", 0f, 0f, 0f, 0f)
                        nodePass.setVec4("uWheelHighlights", 0f, 0f, 0f, 0f)
                    }
                    nodePass.setMat3(
                        "uGeomMatrix",
                        prev.geometry?.inverseHomographyColMajor3x3 ?: GeometryTransformEngine.MATRIX_IDENTITY_3X3
                    )
                    nodePass.setInt("uHealCount", 0)
                    nodePass.setInt("uHasHealSrcTex", 0)
                    nodePass.setInt("uHealSrcTex", 4)
                    nodePass.setVec4("uHealSrcUvWindow", 0f, 0f, 1f, 1f)
                    val selective = prev.selectivePayload
                    if (selective != null && selective.count > 0) {
                        nodePass.setInt("uSelectiveCount", selective.count)
                        nodePass.setVec4Array("uSelectiveGeom", selective.geomVec4, selective.count)
                        nodePass.setVec4Array("uSelectiveSample", selective.sampleVec4, selective.count)
                        nodePass.setVec4Array("uSelectiveAdj", selective.adjVec4, selective.count)
                    } else {
                        nodePass.setInt("uSelectiveCount", 0)
                    }
                    nodePass.setVec2("uTexelSize", 1f / stepW, 1f / stepH)
                    nodePass.setVec4("uTileUvWindow", stepUvLeft, stepUvTop, stepUvW, stepUvH)
                    nodePass.setFloat("uFullImageAspect", fullAspect)
                    drawQuad(quad)
                    cur = dst
                }
                cur
            } catch (_: Throwable) {
                null
            } finally {
                if (extRawTexId != 0) {
                    runCatching { GLES30.glDeleteTextures(1, intArrayOf(extRawTexId), 0) }
                }
                val bmp = region.sourceBitmap
                if (bmp != null && !bmp.isRecycled) {
                    runCatching { bmp.recycle() }
                }
            }
        }

        private fun acquireReadbackBuffer(requiredBytes: Int): ByteBuffer {
            val existing = readbackPixelBuffer
            if (existing != null && existing.capacity() >= requiredBytes) {
                return existing
            }
            return ByteBuffer.allocateDirect(requiredBytes)
                .order(ByteOrder.nativeOrder())
                .also { readbackPixelBuffer = it }
        }

        override fun close() {
            if (closed) return
            closed = true
            readbackPixelBuffer = null
            runCatching {
                EGL14.eglMakeCurrent(display, surface, surface, eglContext)
                curveLutTex.release()
                overlayTex.release()
                portraitMaskTex.release()
                brushMaskTex.release()
                maskComposer.releaseAll()
                fboPool.releaseAll()
                pass1.release()
                maskPass.release()
                nodePass.release()
                pass2.release()
                tiff16Pass?.release()
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                    if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                    EGL14.eglTerminate(display)
                }
            }
        }
    }

    private fun createColorTaggedBitmap(
        width: Int,
        height: Int,
        target: DisplayColorTarget
    ): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val named = if (target == DisplayColorTarget.DISPLAY_P3_WIDE) {
                ColorSpace.Named.DISPLAY_P3
            } else {
                ColorSpace.Named.SRGB
            }
            return Bitmap.createBitmap(
                null,
                width,
                height,
                Bitmap.Config.ARGB_8888,
                true,
                ColorSpace.get(named)
            )
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }

    private fun createIdentityQuad(): FloatBuffer =
        ByteBuffer.allocateDirect(16 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(
                    floatArrayOf(
                        -1f, -1f, 0f, 0f,
                        1f, -1f, 1f, 0f,
                        -1f, 1f, 0f, 1f,
                        1f, 1f, 1f, 1f
                    )
                )
                position(0)
            }

    private fun drawQuad(buffer: FloatBuffer) {
        val stride = 16
        buffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, stride, buffer)
        buffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, buffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    internal companion object {
        const val KEY_SRC_LINEAR = "tile_src_linear"
        const val KEY_PING_A = "tile_ping_a"
        const val KEY_PING_B = "tile_ping_b"
        const val KEY_READBACK_RGBA8 = "tile_readback_rgba8"
        const val KEY_READBACK_RGBA16F = "tile_readback_rgba16f"
        const val KEY_HEAL_SRC_A = "tile_heal_src_a"
        const val KEY_HEAL_SRC_B = "tile_heal_src_b"
        val HEAL_SRC_POINTWISE_SHADER_KINDS: Set<Int> = setOf(
            EditGraphGpuBridge.SHADER_KIND_EXPOSURE_TONE,
            EditGraphGpuBridge.SHADER_KIND_WHITE_BALANCE,
            EditGraphGpuBridge.SHADER_KIND_COLOR_GRADE,
            EditGraphGpuBridge.SHADER_KIND_VIGNETTE,
            EditGraphGpuBridge.SHADER_KIND_CURVE_LEVELS,
            EditGraphGpuBridge.SHADER_KIND_HSL_MIXER,
            EditGraphGpuBridge.SHADER_KIND_SELECTIVE_POINTS,
            EditGraphGpuBridge.SHADER_KIND_COLOUR
        )

        internal fun readbackProtectedKeys(
            readbackKey: String,
            currentFboKey: String
        ): Set<String> = setOf(readbackKey, currentFboKey)

        internal fun enforceGeometryFirst(nodes: List<CompiledGpuNode>): List<CompiledGpuNode> {
            var seenNonGeom = false
            var needsReorder = false
            for (node in nodes) {
                if (node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_GEOMETRY_TRANSFORM) {
                    if (seenNonGeom) {
                        needsReorder = true
                        break
                    }
                } else {
                    seenNonGeom = true
                }
            }
            if (!needsReorder) return nodes
            val geom = ArrayList<CompiledGpuNode>(1)
            val rest = ArrayList<CompiledGpuNode>(nodes.size)
            for (node in nodes) {
                if (node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_GEOMETRY_TRANSFORM) geom.add(node) else rest.add(node)
            }
            return geom + rest
        }

        internal fun cleanupEglInitResources(
            hasDisplay: Boolean,
            eglInitialized: Boolean,
            hasSurface: Boolean,
            hasContext: Boolean,
            releasePrograms: () -> Unit,
            clearCurrent: () -> Unit,
            destroySurface: () -> Unit,
            destroyContext: () -> Unit,
            terminateDisplay: () -> Unit
        ) {
            runCatching { releasePrograms() }
            if (hasDisplay && eglInitialized) {
                runCatching { clearCurrent() }
                if (hasSurface) runCatching { destroySurface() }
                if (hasContext) runCatching { destroyContext() }
                runCatching { terminateDisplay() }
            }
        }
    }

    private data class ExecutedTileTarget(
        val fboKey: String,
        val target: GlFramebufferTarget
    )
}
