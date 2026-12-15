package com.example.core.gpu

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.util.Log
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.imaging.ColorPipelineTransform
import com.example.core.imaging.ColorSpaceManager
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.InputColorProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

data class GpuRenderTelemetry(
    val isInitialized: Boolean = false,
    val activePrecision: RenderTargetPrecision = RenderTargetPrecision.RGBA16F_LINEAR,
    val glVersion: String = "",
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val lastFrameDurationMs: Float = 0f,
    val activeNodeCount: Int = 0,
    val cachedNodeHits: Int = 0,
    val evaluatedNodeCount: Int = 0,
    val lastError: String? = null
)

/**
 * Multi-pass OpenGL ES 3.x Studio Renderer:
 *  - Pass 1: Source bitmap texture -> GL_RGBA16F (or RGBA8 fallback) linear scene-referred FBO.
 *  - Pass 1.5: Ordered non-destructive EditGraph nodes evaluated in GL_RGBA16F with cumulative-
 *    fingerprint per-node FBO caching (skipping unchanged upstream nodes cleanly).
 *  - Pass 2: Final linear FBO -> display-referred screen viewport with tone mapping, zoom/pan & OETF.
 */
class PixelEdgeGlRenderer(
    private val preferHalfFloat16Bit: Boolean,
    private val maxCachedFbos: Int
) : GLSurfaceView.Renderer, GpuContextLifecycleContract {

    private val lock = Any()
    private val contextActive = AtomicBoolean(false)

    private var pendingBitmap: Bitmap? = null
    private var bitmapVersion: Long = 0L
    private var uploadedBitmapVersion: Long = -1L

    private var colorTransform: ColorPipelineTransform = ColorSpaceManager.buildTransform(
        inputProfile = InputColorProfile.SRGB,
        outputTarget = DisplayColorTarget.SRGB_DISPLAY
    )
    private var scenePassDirty: Boolean = true

    private var activeGraph: EditGraph? = null
    private var showBeforeOriginal: Boolean = false
    private var applyCropWindow: Boolean = true
    private var graphDirty: Boolean = true
    private val graphDirtyTracker = EditGraphDirtyTracker<Unit>(maxCacheEntries = 32)

    @Volatile
    private var viewportScale: Float = 1f
    @Volatile
    private var viewportPanPixelsX: Float = 0f
    @Volatile
    private var viewportPanPixelsY: Float = 0f
    @Volatile
    private var surfaceSupportsWideP3: Boolean = false

    private var viewportWidth: Int = 1
    private var viewportHeight: Int = 1
    private var sourceTextureId: Int = 0
    private var sourceWidth: Int = 0
    private var sourceHeight: Int = 0

    private var pass1Program: GlShaderProgram? = null
    private var nodeEvalProgram: GlShaderProgram? = null
    private var pass2Program: GlShaderProgram? = null
    private val fboPool = GlFramebufferPool(maxCapacity = maxCachedFbos.coerceAtLeast(3))
    private val curveLutTexture = GlCurveLutTexture()
    private var activeBaseSceneTarget: GlFramebufferTarget? = null
    private var activeFinalSceneTarget: GlFramebufferTarget? = null

    private val _telemetry = MutableStateFlow(GpuRenderTelemetry())
    val telemetry: StateFlow<GpuRenderTelemetry> = _telemetry.asStateFlow()

    private val fboQuadBuffer: FloatBuffer = createFloatBuffer(
        floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )
    )

    private val displayQuadBuffer: FloatBuffer = createFloatBuffer(
        floatArrayOf(
            -1f, -1f, 0f, 1f,
            1f, -1f, 1f, 1f,
            -1f, 1f, 0f, 0f,
            1f, 1f, 1f, 0f
        )
    )

    override val isContextActive: Boolean
        get() = contextActive.get()

    override fun acquireContext(): Boolean = contextActive.get()

    override fun releaseContext() {
        releaseGlResources()
    }

    fun setSourceImage(bitmap: Bitmap, transform: ColorPipelineTransform) {
        synchronized(lock) {
            pendingBitmap = bitmap
            colorTransform = transform
            bitmapVersion++
            scenePassDirty = true
            graphDirty = true
        }
    }

    fun setEditGraph(
        graph: EditGraph,
        showBeforeOriginal: Boolean,
        applyCropWindow: Boolean = true
    ) {
        synchronized(lock) {
            activeGraph = graph
            this.showBeforeOriginal = showBeforeOriginal
            this.applyCropWindow = applyCropWindow
            graphDirty = true
        }
    }

    fun setSurfaceWideColorGamut(enabled: Boolean) {
        surfaceSupportsWideP3 = enabled
    }

    fun updateViewportTransform(scale: Float, panPixelsX: Float, panPixelsY: Float) {
        viewportScale = scale.coerceIn(1f, 8f)
        viewportPanPixelsX = panPixelsX
        viewportPanPixelsY = panPixelsY
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        contextActive.set(true)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glClearColor(0.027f, 0.031f, 0.039f, 1f)

        val p1 = GlShaderProgram.compileAndLink(
            label = "SceneLinearPass1",
            vertexSource = StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
            fragmentSource = StudioShaders.SCENE_LINEAR_FRAGMENT_SHADER
        )
        val pNode = GlShaderProgram.compileAndLink(
            label = "GraphNodeEvalPass",
            vertexSource = StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
            fragmentSource = StudioShaders.NODE_EVAL_FRAGMENT_SHADER
        )
        val p2 = GlShaderProgram.compileAndLink(
            label = "DisplayViewportPass2",
            vertexSource = StudioShaders.DISPLAY_VIEWPORT_VERTEX_SHADER,
            fragmentSource = StudioShaders.DISPLAY_VIEWPORT_FRAGMENT_SHADER
        )

        if (p1.isFailure || pNode.isFailure || p2.isFailure) {
            val err = p1.exceptionOrNull()?.message
                ?: pNode.exceptionOrNull()?.message
                ?: p2.exceptionOrNull()?.message
                ?: "Shader error"
            Log.e(TAG, "GPU pipeline initialization failed: $err")
            p1.getOrNull()?.release()
            pNode.getOrNull()?.release()
            p2.getOrNull()?.release()
            _telemetry.value = _telemetry.value.copy(isInitialized = false, lastError = err)
            return
        }

        pass1Program?.release()
        nodeEvalProgram?.release()
        pass2Program?.release()
        pass1Program = p1.getOrThrow()
        nodeEvalProgram = pNode.getOrThrow()
        pass2Program = p2.getOrThrow()

        uploadedBitmapVersion = -1L
        sourceTextureId = 0
        activeBaseSceneTarget = null
        activeFinalSceneTarget = null
        fboPool.releaseAll()
        curveLutTexture.release()
        graphDirtyTracker.invalidateAll()
        scenePassDirty = true
        graphDirty = true

        val glVersion = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
        _telemetry.value = _telemetry.value.copy(
            isInitialized = true,
            glVersion = glVersion,
            lastError = null
        )
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val startNs = SystemClock.elapsedRealtimeNanos()
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        val p1 = pass1Program ?: return
        val pNode = nodeEvalProgram ?: return
        val p2 = pass2Program ?: return

        val bitmapToUpload: Bitmap?
        val targetVersion: Long
        val activeTransform: ColorPipelineTransform
        val currentGraph: EditGraph?
        val bypassOriginal: Boolean
        val cropEnabled: Boolean
        var runPass1: Boolean
        var runGraphPass: Boolean

        synchronized(lock) {
            targetVersion = bitmapVersion
            bitmapToUpload = if (targetVersion != uploadedBitmapVersion) pendingBitmap else null
            activeTransform = colorTransform
            currentGraph = activeGraph
            bypassOriginal = showBeforeOriginal
            cropEnabled = applyCropWindow
            runPass1 = scenePassDirty || bitmapToUpload != null || activeBaseSceneTarget == null
            runGraphPass = runPass1 || graphDirty || activeFinalSceneTarget == null
        }

        if (bitmapToUpload != null && !bitmapToUpload.isRecycled) {
            uploadSourceTexture(bitmapToUpload)
            uploadedBitmapVersion = targetVersion
            fboPool.releaseAll()
            graphDirtyTracker.invalidateAll()
            runPass1 = true
            runGraphPass = true
        }

        if (sourceTextureId == 0 || sourceWidth <= 0 || sourceHeight <= 0) return

        if (runPass1) {
            val baseFbo = fboPool.acquireOrCreate(
                key = SCENE_FBO_KEY,
                width = sourceWidth,
                height = sourceHeight,
                preferHalfFloat16Bit = preferHalfFloat16Bit,
                protectedKeys = setOf(SCENE_FBO_KEY)
            ) ?: return
            activeBaseSceneTarget = baseFbo
            executeSceneLinearPass(p1, baseFbo, activeTransform)
            synchronized(lock) { scenePassDirty = false }
        }

        val baseScene = activeBaseSceneTarget ?: return
        var cacheHits = 0
        var evaluatedCount = 0
        var activeNodesTotal = 0

        if (runGraphPass) {
            val compiled = EditGraphGpuBridge.compile(
                graph = currentGraph,
                showBeforeOriginal = bypassOriginal,
                dirtyTracker = graphDirtyTracker,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                applyCropWindow = cropEnabled
            )
            activeNodesTotal = compiled.activeNodes.size
            var currentTarget = baseScene
            var currentProtectedKey = SCENE_FBO_KEY

            for (node in compiled.activeNodes) {
                val targetW = node.geometry?.outputWidth ?: currentTarget.width
                val targetH = node.geometry?.outputHeight ?: currentTarget.height
                val cacheKey = "node_fp_${node.cumulativeFingerprint}_c${if (cropEnabled) 1 else 0}"
                val cached = fboPool.peekValid(cacheKey, targetW, targetH)
                if (cached != null) {
                    currentTarget = cached
                    currentProtectedKey = cacheKey
                    cacheHits++
                } else {
                    val outFbo = fboPool.acquireOrCreate(
                        key = cacheKey,
                        width = targetW,
                        height = targetH,
                        preferHalfFloat16Bit = preferHalfFloat16Bit,
                        protectedKeys = setOf(SCENE_FBO_KEY, currentProtectedKey)
                    ) ?: break
                    executeNodePass(pNode, currentTarget.textureId, outFbo, node)
                    currentTarget = outFbo
                    currentProtectedKey = cacheKey
                    evaluatedCount++
                }
            }
            activeFinalSceneTarget = currentTarget
            synchronized(lock) { graphDirty = false }
        } else {
            val prev = _telemetry.value
            activeNodesTotal = prev.activeNodeCount
            cacheHits = prev.activeNodeCount
            evaluatedCount = 0
        }

        val finalTarget = activeFinalSceneTarget ?: baseScene
        executeDisplayPass(p2, finalTarget, activeTransform)

        val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000f
        _telemetry.value = _telemetry.value.copy(
            isInitialized = true,
            activePrecision = finalTarget.precision,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            lastFrameDurationMs = elapsedMs,
            activeNodeCount = activeNodesTotal,
            cachedNodeHits = cacheHits,
            evaluatedNodeCount = evaluatedCount,
            lastError = null
        )
    }

    fun trimGpuCaches(critical: Boolean) {
        fboPool.releaseAll()
        activeBaseSceneTarget = null
        activeFinalSceneTarget = null
        graphDirtyTracker.invalidateAll()
        synchronized(lock) {
            scenePassDirty = true
            graphDirty = true
        }
        if (critical && sourceTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(sourceTextureId), 0)
            sourceTextureId = 0
            uploadedBitmapVersion = -1L
        }
        if (critical) {
            curveLutTexture.release()
        }
    }

    fun releaseGlResources() {
        contextActive.set(false)
        if (sourceTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(sourceTextureId), 0)
            sourceTextureId = 0
        }
        curveLutTexture.release()
        fboPool.releaseAll()
        activeBaseSceneTarget = null
        activeFinalSceneTarget = null
        graphDirtyTracker.invalidateAll()
        pass1Program?.release()
        pass1Program = null
        nodeEvalProgram?.release()
        nodeEvalProgram = null
        pass2Program?.release()
        pass2Program = null
        synchronized(lock) {
            pendingBitmap = null
            uploadedBitmapVersion = -1L
            scenePassDirty = true
            graphDirty = true
        }
    }

    private fun uploadSourceTexture(bitmap: Bitmap) {
        if (sourceTextureId == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            sourceTextureId = ids[0]
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        sourceWidth = bitmap.width
        sourceHeight = bitmap.height
    }

    private fun executeSceneLinearPass(
        program: GlShaderProgram,
        target: GlFramebufferTarget,
        transform: ColorPipelineTransform
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fboId)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
        program.setInt("uSourceTex", 0)
        program.setInt("uInputTransferId", transform.inputProfile.shaderTransferId)
        program.setMat3("uInputToWorkingMatrix", transform.inputToWorkingMatrix3x3)

        drawQuad(fboQuadBuffer)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun executeNodePass(
        program: GlShaderProgram,
        inputTextureId: Int,
        target: GlFramebufferTarget,
        node: CompiledGpuNode
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fboId)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
        program.setInt("uInputTex", 0)
        curveLutTexture.bindAndSync(
            payload = node.curveLut,
            preferHalfFloat = preferHalfFloat16Bit,
            textureUnit = GLES30.GL_TEXTURE1
        )
        program.setInt("uCurveLutTex", 1)
        program.setInt("uNodeKind", node.shaderKindId)
        program.setInt("uBlendMode", node.blendModeId)
        program.setFloat("uOpacity", node.opacity)
        program.setVec4("uParams", node.p0, node.p1, node.p2, node.p3)
        program.setVec4("uParams2", node.p4, node.p5, node.p6, 0f)
        program.setVec4(
            "uMaskParams",
            node.mask.maskType.toFloat(),
            node.mask.inverted,
            node.mask.feather,
            0f
        )
        val wheels = node.colorWheels
        if (wheels != null) {
            val s = wheels.shadowsRgba
            val m = wheels.midtonesRgba
            val h = wheels.highlightsRgba
            program.setVec4("uWheelShadows", s[0], s[1], s[2], s[3])
            program.setVec4("uWheelMidtones", m[0], m[1], m[2], m[3])
            program.setVec4("uWheelHighlights", h[0], h[1], h[2], h[3])
        } else {
            program.setVec4("uWheelShadows", 0f, 0f, 0f, 0f)
            program.setVec4("uWheelMidtones", 0f, 0f, 0f, 0f)
            program.setVec4("uWheelHighlights", 0f, 0f, 0f, 0f)
        }
        program.setMat3(
            "uGeomMatrix",
            node.geometry?.inverseHomographyColMajor3x3 ?: GeometryTransformEngine.MATRIX_IDENTITY_3X3
        )
        program.setVec2("uTexelSize", 1f / target.width.coerceAtLeast(1), 1f / target.height.coerceAtLeast(1))

        drawQuad(fboQuadBuffer)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun executeDisplayPass(
        program: GlShaderProgram,
        sceneTarget: GlFramebufferTarget,
        transform: ColorPipelineTransform
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneTarget.textureId)
        val outputMatrix = if (transform.outputTarget == DisplayColorTarget.DISPLAY_P3_WIDE && surfaceSupportsWideP3) {
            transform.workingToOutputMatrix3x3
        } else {
            ColorSpaceManager.MATRIX_IDENTITY
        }
        val panNdcX = (viewportPanPixelsX / viewportWidth.coerceAtLeast(1).toFloat()) * 2f
        val panNdcY = -(viewportPanPixelsY / viewportHeight.coerceAtLeast(1).toFloat()) * 2f

        program.setInt("uSceneTex", 0)
        program.setMat3("uWorkingToOutputMatrix", outputMatrix)
        program.setInt("uToneMapEnabled", if (transform.enableSceneToneMapping) 1 else 0)
        program.setFloat("uImageAspect", sceneTarget.width.toFloat() / sceneTarget.height.coerceAtLeast(1).toFloat())
        program.setFloat("uViewportAspect", viewportWidth.toFloat() / viewportHeight.coerceAtLeast(1).toFloat())
        program.setFloat("uScale", viewportScale)
        program.setVec2("uPanNdc", panNdcX, panNdcY)

        drawQuad(displayQuadBuffer)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun drawQuad(buffer: FloatBuffer) {
        val strideBytes = 4 * 4
        buffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, strideBytes, buffer)

        buffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, strideBytes, buffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private companion object {
        const val TAG = "PixelEdgeGlRenderer"
        const val SCENE_FBO_KEY = "studio_scene_linear"

        fun createFloatBuffer(values: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(values)
                    position(0)
                }
    }
}
