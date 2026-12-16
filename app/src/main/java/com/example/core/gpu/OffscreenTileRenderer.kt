package com.example.core.gpu

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.imaging.ColorPipelineTransform
import com.example.core.imaging.GeometryTransformEngine
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Offscreen EGL14 tiled renderer for high-resolution (50MP+) image processing.
 * Executes the exact same GL_RGBA16F linear scene-referred color + EditGraph shader stack
 * on each overlapping tile, strips the halo margin cleanly, and releases all EGL/GL handles.
 */
class OffscreenTileRenderer(
    private val dispatchers: DispatcherProvider
) {

    suspend fun renderTile(
        paddedTileBitmap: Bitmap,
        tileSpec: ImageTileSpec,
        transform: ColorPipelineTransform,
        preferHalfFloat16Bit: Boolean,
        editGraph: EditGraph? = null,
        fullImageWidth: Int = tileSpec.paddedRect.right.coerceAtLeast(paddedTileBitmap.width),
        fullImageHeight: Int = tileSpec.paddedRect.bottom.coerceAtLeast(paddedTileBitmap.height)
    ): AppResult<Bitmap> = withContext(dispatchers.default) {
        val width = paddedTileBitmap.width
        val height = paddedTileBitmap.height
        if (width <= 0 || height <= 0) {
            return@withContext AppResult.Error(
                message = "Invalid tile bitmap dimensions.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var srcTexId = 0
        var pass1: GlShaderProgram? = null
        var maskPass: GlShaderProgram? = null
        var nodePass: GlShaderProgram? = null
        var pass2: GlShaderProgram? = null
        val fboPool = GlFramebufferPool(maxCapacity = 3)
        val maskComposer = GlMaskComposer(maxCachedMaskFbos = 4)
        val curveLutTex = GlCurveLutTexture()

        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) {
                return@withContext AppResult.Error("EGL display unavailable.", reason = ErrorReason.IO_FAILURE)
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                return@withContext AppResult.Error("EGL init failed.", reason = ErrorReason.IO_FAILURE)
            }

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x0040,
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
                return@withContext AppResult.Error("No ES 3.x EGL config available.", reason = ErrorReason.IO_FAILURE)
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
                intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE),
                0
            )
            if (eglContext == EGL14.EGL_NO_CONTEXT || surface == EGL14.EGL_NO_SURFACE ||
                !EGL14.eglMakeCurrent(display, surface, surface, eglContext)
            ) {
                return@withContext AppResult.Error("Failed to bind offscreen EGL context.", reason = ErrorReason.IO_FAILURE)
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

            val texIds = IntArray(1)
            GLES30.glGenTextures(1, texIds, 0)
            srcTexId = texIds[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTexId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, paddedTileBitmap, 0)

            val pingA = fboPool.acquireOrCreate("tile_ping_a", width, height, preferHalfFloat16Bit)
                ?: return@withContext AppResult.Error("Failed to create tile FBO.", reason = ErrorReason.IO_FAILURE)
            val quad = createIdentityQuad()

            // Pass 1: Source -> GL_RGBA16F Scene Linear FBO
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, pingA.fboId)
            GLES30.glViewport(0, 0, width, height)
            pass1.use()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTexId)
            pass1.setInt("uSourceTex", 0)
            pass1.setInt("uInputTransferId", transform.inputProfile.shaderTransferId)
            pass1.setMat3("uInputToWorkingMatrix", transform.inputToWorkingMatrix3x3)
            drawQuad(quad)

            // Pass 1.5: Execute ordered EditGraph nodes in GL_RGBA16F ping-pong FBOs
            var currentFbo = pingA
            val compiledPlan = EditGraphGpuBridge.compile(
                graph = editGraph,
                showBeforeOriginal = false,
                dirtyTracker = EditGraphDirtyTracker(maxCacheEntries = 8),
                sourceWidth = fullImageWidth,
                sourceHeight = fullImageHeight
            )
            if (compiledPlan.activeNodes.isNotEmpty()) {
                val pingB = fboPool.acquireOrCreate(
                    key = "tile_ping_b",
                    width = width,
                    height = height,
                    preferHalfFloat16Bit = preferHalfFloat16Bit,
                    protectedKeys = setOf("tile_ping_a")
                ) ?: return@withContext AppResult.Error("Failed to create ping-pong FBO.", reason = ErrorReason.IO_FAILURE)
                var nextFbo = pingB
                val fullW = fullImageWidth.coerceAtLeast(width).toFloat()
                val fullH = fullImageHeight.coerceAtLeast(height).toFloat()
                val tileUvLeft = (tileSpec.paddedRect.left / fullW).coerceIn(0f, 1f)
                val tileUvTop = (tileSpec.paddedRect.top / fullH).coerceIn(0f, 1f)
                val tileUvW = (tileSpec.paddedRect.width / fullW).coerceIn(1e-4f, 1f)
                val tileUvH = (tileSpec.paddedRect.height / fullH).coerceIn(1e-4f, 1f)
                val fullAspect = fullW / fullH.coerceAtLeast(1f)

                for (node in compiledPlan.activeNodes) {
                    val composedMask = if (node.mask.hasMaskStack && node.mask.maskStack != null) {
                        maskComposer.composeMask(
                            program = maskPass,
                            quadBuffer = quad,
                            stack = node.mask.maskStack,
                            stackFingerprint = node.mask.maskStackFingerprint,
                            sceneInputTextureId = currentFbo.textureId,
                            targetWidth = width,
                            targetHeight = height,
                            fullImageAspect = fullAspect,
                            preferHalfFloat = preferHalfFloat16Bit,
                            uvLeft = tileUvLeft,
                            uvTop = tileUvTop,
                            uvWidth = tileUvW,
                            uvHeight = tileUvH
                        )
                    } else {
                        null
                    }

                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nextFbo.fboId)
                    GLES30.glViewport(0, 0, width, height)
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
                        if (hasMaskTex) composedMask!!.textureId else maskComposer.fallbackWhiteTextureId()
                    )
                    nodePass.setInt("uNodeMaskTex", 2)
                    nodePass.setInt("uHasNodeMaskTex", if (hasMaskTex) 1 else 0)

                    nodePass.setInt("uNodeKind", node.shaderKindId)
                    nodePass.setInt("uBlendMode", node.blendModeId)
                    nodePass.setFloat("uOpacity", node.opacity)
                    nodePass.setVec4("uParams", node.p0, node.p1, node.p2, node.p3)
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
                    nodePass.setVec2("uTexelSize", 1f / width, 1f / height)
                    nodePass.setVec4("uTileUvWindow", tileUvLeft, tileUvTop, tileUvW, tileUvH)
                    nodePass.setFloat("uFullImageAspect", fullAspect)
                    drawQuad(quad)
                    val tmp = currentFbo
                    currentFbo = nextFbo
                    nextFbo = tmp
                }
            }

            // Pass 2: Final Scene Linear FBO -> Display Pbuffer Surface
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, width, height)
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

            val coreW = tileSpec.coreRect.width.coerceAtMost(width - tileSpec.insetLeft)
            val coreH = tileSpec.coreRect.height.coerceAtMost(height - tileSpec.insetTop)
            val pixelBuf = ByteBuffer.allocateDirect(coreW * coreH * 4).order(ByteOrder.nativeOrder())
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
            val outBitmap = Bitmap.createBitmap(coreW, coreH, Bitmap.Config.ARGB_8888)
            outBitmap.copyPixelsFromBuffer(pixelBuf)
            AppResult.Success(outBitmap)
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Offscreen GPU tile render failed: ${t.localizedMessage ?: "unknown"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        } finally {
            runCatching {
                if (srcTexId != 0) GLES30.glDeleteTextures(1, intArrayOf(srcTexId), 0)
                curveLutTex.release()
                maskComposer.releaseAll()
                fboPool.releaseAll()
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
        }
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
}
