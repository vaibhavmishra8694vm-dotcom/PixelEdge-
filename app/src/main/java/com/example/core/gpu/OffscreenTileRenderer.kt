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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors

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
 * Offscreen EGL14 tiled renderer for high-resolution (50MP+) image processing.
 * Shares a single EGL context, compiled GLSL shader programs, FBO pool, and mask composer across
 * all tiles in an export session on a dedicated GL thread, executing the exact same GL_RGBA16F
 * scene-referred EditGraph pipeline with zero tile seams and zero OOM spikes.
 */
class OffscreenTileRenderer(
    private val dispatchers: DispatcherProvider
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
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var pass1: GlShaderProgram? = null
        var maskPass: GlShaderProgram? = null
        var nodePass: GlShaderProgram? = null
        var pass2: GlShaderProgram? = null
        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) {
                return AppResult.Error("EGL display unavailable.", reason = ErrorReason.IO_FAILURE)
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                return AppResult.Error("EGL init failed.", reason = ErrorReason.IO_FAILURE)
            }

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
                return AppResult.Error("No ES 3.x EGL config available.", reason = ErrorReason.IO_FAILURE)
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
                return AppResult.Error("Failed to bind offscreen EGL context.", reason = ErrorReason.IO_FAILURE)
            }

            pass1 = GlShaderProgram.compileAndLink(
                "TilePass1",
                StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
                StudioShaders.SCENE_LINEAR_FRAGMENT_SHADER
            ).getOrThrow()
            maskPass = GlShaderProgram.compileAndLink(
                "TileMaskPass",
                StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
                StudioMaskShaders.MASK_COMPOSE_FRAGMENT_SHADER
            ).getOrThrow()
            nodePass = GlShaderProgram.compileAndLink(
                "TileNodePass",
                StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
                StudioShaders.NODE_EVAL_FRAGMENT_SHADER
            ).getOrThrow()
            pass2 = GlShaderProgram.compileAndLink(
                "TilePass2",
                StudioShaders.DISPLAY_VIEWPORT_VERTEX_SHADER,
                StudioShaders.DISPLAY_VIEWPORT_FRAGMENT_SHADER
            ).getOrThrow()

            AppResult.Success(
                TileRenderSession(
                    display = display,
                    eglContext = eglContext,
                    surface = surface,
                    pass1 = pass1,
                    maskPass = maskPass,
                    nodePass = nodePass,
                    pass2 = pass2,
                    budget = budget
                )
            )
        } catch (t: Throwable) {
            runCatching {
                pass1?.release()
                maskPass?.release()
                nodePass?.release()
                pass2?.release()
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                    if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                    EGL14.eglTerminate(display)
                }
            }
            AppResult.Error(
                message = "Failed to initialize offscreen GPU session: ${t.localizedMessage ?: "unknown"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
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
        budget: TileMemoryBudget? = null
    ) : AutoCloseable {

        private val fboPool = GlFramebufferPool(
            maxCapacity = (budget?.maxCachedFbos ?: 4).coerceAtLeast(4),
            maxMemoryBytes = budget?.maxFboPoolBytes ?: 96L * 1024L * 1024L
        )
        private val maskComposer = GlMaskComposer(
            maxCachedMaskFbos = (budget?.maxCachedFbos ?: 4).coerceAtLeast(4),
            maxMemoryBytes = ((budget?.maxFboPoolBytes ?: 96L * 1024L * 1024L) / 2L)
                .coerceAtLeast(16L * 1024L * 1024L),
            maxMaskEntries = budget?.maxMaskCacheEntries ?: 6,
            maxTextureEdgePx = budget?.maxMaskTexEdgePx ?: 512
        )
        private val curveLutTex = GlCurveLutTexture()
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

        fun renderTile(
            sourceBitmap: Bitmap,
            tileSpec: ImageTileSpec,
            transform: ColorPipelineTransform,
            preferHalfFloat16Bit: Boolean,
            editGraph: EditGraph? = null,
            compiledPlanOverride: CompiledGpuGraphPlan? = null,
            fullOutputWidth: Int = tileSpec.paddedRect.right.coerceAtLeast(sourceBitmap.width),
            fullOutputHeight: Int = tileSpec.paddedRect.bottom.coerceAtLeast(sourceBitmap.height),
            geomSourceWindowUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL,
            sourceCropUv: GeometrySourceWindowUv = GeometrySourceWindowUv.FULL
        ): AppResult<Bitmap> {
            if (closed) {
                return AppResult.Error("Offscreen GPU session already closed.", reason = ErrorReason.IO_FAILURE)
            }
            val srcW = sourceBitmap.width
            val srcH = sourceBitmap.height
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
                val texIds = IntArray(1)
                GLES30.glGenTextures(1, texIds, 0)
                srcTexId = texIds[0]
                if (srcTexId == 0) {
                    return AppResult.Error("Failed to allocate GPU source tile texture.", reason = ErrorReason.IO_FAILURE)
                }
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTexId)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, sourceBitmap, 0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

                val compiledPlan = compiledPlanOverride ?: compileGraphPlan(
                    editGraph = editGraph,
                    fullImageWidth = fullOutputWidth,
                    fullImageHeight = fullOutputHeight
                )
                val activeNodes = compiledPlan.activeNodes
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
                ) ?: return AppResult.Error("Failed to create source linear tile FBO.", reason = ErrorReason.IO_FAILURE)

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
                if (activeNodes.isNotEmpty()) {
                    val pingA = fboPool.acquireOrCreate(
                        key = KEY_PING_A,
                        width = outTileW,
                        height = outTileH,
                        preferHalfFloat16Bit = preferHalfFloat16Bit,
                        protectedKeys = setOf(KEY_SRC_LINEAR, KEY_PING_A, KEY_PING_B)
                    ) ?: return AppResult.Error("Failed to create output ping FBO A.", reason = ErrorReason.IO_FAILURE)
                    val pingB = fboPool.acquireOrCreate(
                        key = KEY_PING_B,
                        width = outTileW,
                        height = outTileH,
                        preferHalfFloat16Bit = preferHalfFloat16Bit,
                        protectedKeys = setOf(KEY_SRC_LINEAR, KEY_PING_A, KEY_PING_B)
                    ) ?: return AppResult.Error("Failed to create output ping FBO B.", reason = ErrorReason.IO_FAILURE)

                    var nextFbo = pingA
                    for (node in activeNodes) {
                        val isGeomNode = node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_GEOMETRY_TRANSFORM
                        val composedMask = if (!isGeomNode && node.mask.hasMaskStack && node.mask.maskStack != null) {
                            maskComposer.composeMask(
                                program = maskPass,
                                quadBuffer = quad,
                                stack = node.mask.maskStack,
                                stackFingerprint = node.mask.maskStackFingerprint,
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

                        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, currentFbo.textureId)
                        nodePass.setInt("uInputTex", 0)
                        curveLutTex.bindAndSync(node.curveLut, preferHalfFloat16Bit, GLES30.GL_TEXTURE1)
                        nodePass.setInt("uCurveLutTex", 1)

                        val hasMaskTex = composedMask != null && composedMask.textureId != 0
                        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                        GLES30.glBindTexture(
                            GLES30.GL_TEXTURE_2D,
                            composedMask?.textureId?.takeIf { hasMaskTex } ?: maskComposer.fallbackWhiteTextureId()
                        )
                        nodePass.setInt("uNodeMaskTex", 2)
                        nodePass.setInt("uHasNodeMaskTex", if (hasMaskTex) 1 else 0)

                        nodePass.setInt("uNodeKind", node.shaderKindId)
                        nodePass.setInt("uBlendMode", node.blendModeId)
                        nodePass.setFloat("uOpacity", node.opacity)

                        if (isGeomNode) {
                            // Map local tile texCoord into sub-window inside full cropped geometry output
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
                        nodePass.setVec4("uParams2", node.p4, node.p5, node.p6, 0f)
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
                        val heal = node.healPayload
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

                        currentFbo = nextFbo
                        nextFbo = if (currentFbo === pingA) pingB else pingA
                    }
                }

                // Pass 2: Final Scene Linear FBO -> RGBA8 Readback FBO matching exact output tile size
                val readbackFbo = fboPool.acquireOrCreate(
                    key = KEY_READBACK_RGBA8,
                    width = outTileW,
                    height = outTileH,
                    preferHalfFloat16Bit = false,
                    protectedKeys = setOf(KEY_READBACK_RGBA8)
                ) ?: return AppResult.Error("Failed to create RGBA8 readback FBO.", reason = ErrorReason.IO_FAILURE)

                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, readbackFbo.fboId)
                GLES30.glViewport(0, 0, outTileW, outTileH)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                pass2.use()
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, currentFbo.textureId)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskComposer.fallbackWhiteTextureId())
                pass2.setInt("uSceneTex", 0)
                pass2.setInt("uMaskOverlayTex", 1)
                pass2.setFloat("uMaskOverlayAlpha", 0f)
                pass2.setMat3("uWorkingToOutputMatrix", transform.workingToOutputMatrix3x3)
                pass2.setInt("uToneMapEnabled", if (transform.enableSceneToneMapping) 1 else 0)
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
                maskComposer.releaseAll()
                fboPool.releaseAll()
                pass1.release()
                maskPass.release()
                nodePass.release()
                pass2.release()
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

    private companion object {
        const val KEY_SRC_LINEAR = "tile_src_linear"
        const val KEY_PING_A = "tile_ping_a"
        const val KEY_PING_B = "tile_ping_b"
        const val KEY_READBACK_RGBA8 = "tile_readback_rgba8"
    }
}
