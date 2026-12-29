package com.example.core.gpu

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.util.Log
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.imaging.ColorPipelineTransform
import com.example.core.imaging.ColorSpaceManager
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.InputColorProfile
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.raw.LinearRgba16FBuffer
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
    val lastError: String? = null,
    val isFatalError: Boolean = false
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
    private val maxCachedFbos: Int,
    private val overlayBitmapProvider: ((String) -> Bitmap?)? = null
) : GLSurfaceView.Renderer, GpuContextLifecycleContract {

    private val lock = Any()
    private val contextActive = AtomicBoolean(false)
    private val disposed = AtomicBoolean(false)
    private var pendingBudget: TileMemoryBudget? = null

    private var pendingBitmap: Bitmap? = null
    private var pendingLinearRgba16F: LinearRgba16FBuffer? = null
    private var lastUploadedBitmap: Bitmap? = null
    private var lastUploadedLinearRgba16F: LinearRgba16FBuffer? = null
    private var bitmapVersion: Long = 0L
    private var uploadedBitmapVersion: Long = -1L
    private var failedUploadVersion: Long = -1L

    private var colorTransform: ColorPipelineTransform = ColorSpaceManager.buildTransform(
        inputProfile = InputColorProfile.SRGB,
        outputTarget = DisplayColorTarget.SRGB_DISPLAY
    )
    private var scenePassDirty: Boolean = true

    private var activeGraph: EditGraph? = null
    private var showBeforeOriginal: Boolean = false
    private var applyCropWindow: Boolean = true
    private var maskOverlayNodeId: EditNodeId? = null
    private var maskOverlayLayerId: String? = null
    private var showMaskOverlay: Boolean = false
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
    @Volatile
    private var clearRed: Float = 0.027f
    @Volatile
    private var clearGreen: Float = 0.031f
    @Volatile
    private var clearBlue: Float = 0.039f
    @Volatile
    private var telemetryHudEnabled: Boolean = false
    private var lastTelemetryEmitNs: Long = 0L
    @Volatile
    private var externalInteractiveActive: Boolean = false
    @Volatile
    private var settleRefinePending: Boolean = false
    private var lastEditGraphUpdateMs: Long = 0L
    private var lastGraphWasRapidBurst: Boolean = false
    private var lastRenderedInteractive: Boolean = false
    private var interactiveBaseDirty: Boolean = true
    private var activeInteractiveBaseTarget: GlFramebufferTarget? = null

    private var viewportWidth: Int = 1
    private var viewportHeight: Int = 1
    private var sourceTextureId: Int = 0
    private var sourceWidth: Int = 0
    private var sourceHeight: Int = 0

    private var pass1Program: GlShaderProgram? = null
    private var maskComposeProgram: GlShaderProgram? = null
    private var nodeEvalProgram: GlShaderProgram? = null
    private var fastPointProgram: GlShaderProgram? = null
    private var pass2Program: GlShaderProgram? = null
    private val fboPool = GlFramebufferPool(
        maxCapacity = maxCachedFbos.coerceAtLeast(4),
        maxMemoryBytes = 96L * 1024L * 1024L
    )
    private val maskComposer = GlMaskComposer(maxCachedMaskFbos = 6)
    private val curveLutTexture = GlCurveLutTexture()
    private val overlayTexture = GlOverlayTexture()
    private val portraitMaskTexture = GlOverlayTexture()
    private val brushMaskTexture = GlOverlayTexture()
    private var activeBaseSceneTarget: GlFramebufferTarget? = null
    private var activeBaseTargetKey: String = SCENE_FBO_KEY
    private var activeFinalSceneTarget: GlFramebufferTarget? = null
    private var activeFinalTargetKey: String = SCENE_FBO_KEY
    private var activeMaskOverlayTarget: GlFramebufferTarget? = null

    private val protectedKeyScratch = HashSet<String>(6)
    private val fusedOpKinds = IntArray(StudioFastShaders.MAX_FUSED_OPS)
    private val fusedOpOpacities = FloatArray(StudioFastShaders.MAX_FUSED_OPS)
    private val fusedOpParams0 = FloatArray(StudioFastShaders.MAX_FUSED_OPS * 4)
    private val fusedOpParams1 = FloatArray(StudioFastShaders.MAX_FUSED_OPS * 4)
    private val singleTexIdScratch = IntArray(1)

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

    fun setSourceImage(
        bitmap: Bitmap,
        transform: ColorPipelineTransform,
        linearRgba16F: LinearRgba16FBuffer? = null
    ) {
        synchronized(lock) {
            pendingBitmap = if (!bitmap.isRecycled) bitmap else null
            pendingLinearRgba16F = linearRgba16F
            colorTransform = transform
            bitmapVersion++
            scenePassDirty = true
            graphDirty = true
        }
    }

    fun markDisposed() {
        disposed.set(true)
    }

    fun clearPendingBitmap() {
        synchronized(lock) {
            pendingBitmap = null
            pendingLinearRgba16F = null
            lastUploadedBitmap = null
            lastUploadedLinearRgba16F = null
            failedUploadVersion = -1L
        }
    }

    fun setEditGraph(
        graph: EditGraph,
        showBeforeOriginal: Boolean,
        applyCropWindow: Boolean = true,
        maskOverlayNodeId: EditNodeId? = null,
        showMaskOverlay: Boolean = false,
        maskOverlayLayerId: String? = null
    ) {
        val nowMs = SystemClock.uptimeMillis()
        synchronized(lock) {
            val unchanged = graph === activeGraph &&
                this.showBeforeOriginal == showBeforeOriginal &&
                this.applyCropWindow == applyCropWindow &&
                this.maskOverlayNodeId == maskOverlayNodeId &&
                this.maskOverlayLayerId == maskOverlayLayerId &&
                this.showMaskOverlay == showMaskOverlay
            if (unchanged) return

            val rapid = lastEditGraphUpdateMs > 0L && (nowMs - lastEditGraphUpdateMs) <= RAPID_EDIT_WINDOW_MS
            lastEditGraphUpdateMs = nowMs
            lastGraphWasRapidBurst = rapid
            settleRefinePending = rapid || externalInteractiveActive

            activeGraph = graph
            this.showBeforeOriginal = showBeforeOriginal
            this.applyCropWindow = applyCropWindow
            this.maskOverlayNodeId = maskOverlayNodeId
            this.maskOverlayLayerId = maskOverlayLayerId
            this.showMaskOverlay = showMaskOverlay
            graphDirty = true
        }
    }

    fun setInteractivePreview(active: Boolean) {
        synchronized(lock) {
            val wasActive = externalInteractiveActive
            externalInteractiveActive = active
            if (active) {
                settleRefinePending = true
            } else if (wasActive) {
                lastGraphWasRapidBurst = false
                settleRefinePending = false
                if (lastRenderedInteractive) {
                    graphDirty = true
                }
            }
        }
    }

    fun requestSettleRefine() {
        synchronized(lock) {
            lastGraphWasRapidBurst = false
            settleRefinePending = false
            if (lastRenderedInteractive) {
                graphDirty = true
            }
        }
    }

    fun shouldScheduleSettleRefine(): Boolean = settleRefinePending

    fun setSurfaceWideColorGamut(enabled: Boolean) {
        surfaceSupportsWideP3 = enabled
    }

    /**
     * Updates the GL clear color for the empty area around the photo so the canvas follows
     * the active Light/Dark UI theme. Image shaders and photo colors are never affected.
     */
    fun setCanvasBackgroundColor(red: Float, green: Float, blue: Float) {
        clearRed = red.coerceIn(0f, 1f)
        clearGreen = green.coerceIn(0f, 1f)
        clearBlue = blue.coerceIn(0f, 1f)
    }

    fun setTelemetryHudEnabled(enabled: Boolean) {
        telemetryHudEnabled = enabled
    }

    fun updateMemoryBudget(budget: TileMemoryBudget) {
        synchronized(lock) {
            pendingBudget = budget
        }
    }

    private fun applyPendingBudget() {
        val budget = synchronized(lock) {
            val next = pendingBudget
            pendingBudget = null
            next
        } ?: return
        fboPool.updateBudgets(
            newMaxCapacity = budget.maxCachedFbos.coerceAtLeast(3),
            newMaxMemoryBytes = budget.maxFboPoolBytes
        )
        maskComposer.updateBudgets(
            maxFbos = budget.maxCachedFbos.coerceAtLeast(3),
            maxMemoryBytes = (budget.maxFboPoolBytes / 2L).coerceAtLeast(16L * 1024L * 1024L),
            maxMaskEntries = budget.maxMaskCacheEntries,
            maxTextureEdgePx = budget.maxMaskTexEdgePx
        )
    }

    fun updateViewportTransform(scale: Float, panPixelsX: Float, panPixelsY: Float) {
        viewportScale = scale.coerceIn(1f, 8f)
        viewportPanPixelsX = panPixelsX
        viewportPanPixelsY = panPixelsY
    }

    /**
     * Forgets every GL handle owned by this renderer WITHOUT calling any `glDelete*` functions.
     * Must be called before compiling or allocating new GL objects whenever the EGL context is
     * recreated (`preserveEGLContextOnPause = false`), because stale numeric IDs can match freshly
     * assigned IDs in the new context and deleting them destroys the newly created resources.
     * Preserves source bitmap/linear buffer, edit graph, and viewport transform for immediate redraw.
     */
    internal fun invalidateGlHandles() {
        pass1Program?.invalidate()
        pass1Program = null
        maskComposeProgram?.invalidate()
        maskComposeProgram = null
        nodeEvalProgram?.invalidate()
        nodeEvalProgram = null
        fastPointProgram?.invalidate()
        fastPointProgram = null
        pass2Program?.invalidate()
        pass2Program = null

        sourceTextureId = 0
        sourceWidth = 0
        sourceHeight = 0
        activeBaseSceneTarget = null
        activeInteractiveBaseTarget = null
        activeFinalSceneTarget = null
        activeMaskOverlayTarget = null
        fboPool.invalidateAll()
        maskComposer.invalidateAll()
        curveLutTexture.invalidate()
        overlayTexture.invalidate()
        portraitMaskTexture.invalidate()
        brushMaskTexture.invalidate()
        graphDirtyTracker.invalidateAll()

        synchronized(lock) {
            uploadedBitmapVersion = -1L
            failedUploadVersion = -1L
            scenePassDirty = true
            interactiveBaseDirty = true
            lastRenderedInteractive = false
            graphDirty = true
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // Forget all stale handles from any previous EGL context BEFORE creating anything new.
        invalidateGlHandles()
        if (disposed.get()) return
        applyPendingBudget()

        contextActive.set(true)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glClearColor(clearRed, clearGreen, clearBlue, 1f)

        val p1 = GlShaderProgram.compileAndLink(
            label = "SceneLinearPass1",
            vertexSource = StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
            fragmentSource = StudioShaders.SCENE_LINEAR_FRAGMENT_SHADER
        )
        val pMask = GlShaderProgram.compileAndLink(
            label = "MaskComposePass",
            vertexSource = StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
            fragmentSource = StudioMaskShaders.MASK_COMPOSE_FRAGMENT_SHADER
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

        if (p1.isFailure || pMask.isFailure || pNode.isFailure || p2.isFailure) {
            val err = p1.exceptionOrNull()?.message
                ?: pMask.exceptionOrNull()?.message
                ?: pNode.exceptionOrNull()?.message
                ?: p2.exceptionOrNull()?.message
                ?: "Shader error"
            Log.e(TAG, "GPU pipeline initialization failed: $err")
            p1.getOrNull()?.release()
            pMask.getOrNull()?.release()
            pNode.getOrNull()?.release()
            p2.getOrNull()?.release()
            _telemetry.value = _telemetry.value.copy(isInitialized = false, lastError = err, isFatalError = true)
            return
        }

        pass1Program = p1.getOrThrow()
        maskComposeProgram = pMask.getOrThrow()
        nodeEvalProgram = pNode.getOrThrow()
        pass2Program = p2.getOrThrow()
        // Optional compact low-register shader for fused point ops; falls back cleanly to nodeEvalProgram.
        fastPointProgram = GlShaderProgram.compileAndLink(
            label = "FastPointOpsPass",
            vertexSource = StudioShaders.SCENE_LINEAR_VERTEX_SHADER,
            fragmentSource = StudioFastShaders.FAST_POINT_OPS_FRAGMENT_SHADER
        ).onFailure { err ->
            Log.w(TAG, "FastPointOps shader unavailable, using standard node shader: ${err.message}")
        }.getOrNull()

        val glVersion = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
        _telemetry.value = _telemetry.value.copy(
            isInitialized = true,
            glVersion = glVersion,
            lastError = null,
            isFatalError = false
        )
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (disposed.get()) return
        applyPendingBudget()
        val startNs = SystemClock.elapsedRealtimeNanos()
        GLES30.glClearColor(clearRed, clearGreen, clearBlue, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        val p1 = pass1Program ?: return
        val pMask = maskComposeProgram ?: return
        val pNode = nodeEvalProgram ?: return
        val p2 = pass2Program ?: return

        val bitmapToUpload: Bitmap?
        val linearToUpload: LinearRgba16FBuffer?
        val targetVersion: Long
        val activeTransform: ColorPipelineTransform
        val currentGraph: EditGraph?
        val bypassOriginal: Boolean
        val cropEnabled: Boolean
        val overlayNodeId: EditNodeId?
        val overlayLayerId: String?
        val overlayEnabled: Boolean
        var runPass1: Boolean
        var runGraphPass: Boolean

        val sourceTextureMissingOrInvalid = sourceTextureId == 0
        val hasNewVersion: Boolean
        synchronized(lock) {
            targetVersion = bitmapVersion
            hasNewVersion = targetVersion != uploadedBitmapVersion
            val selection = resolveSourceUploadSelection(
                hasNewVersion = hasNewVersion,
                sourceTextureValid = !sourceTextureMissingOrInvalid,
                pendingBitmap = pendingBitmap,
                pendingLinear = pendingLinearRgba16F,
                lastUploadedBitmap = lastUploadedBitmap,
                lastUploadedLinear = lastUploadedLinearRgba16F
            )
            bitmapToUpload = selection.bitmap
            linearToUpload = selection.linear
            activeTransform = colorTransform
            currentGraph = activeGraph
            bypassOriginal = showBeforeOriginal
            cropEnabled = applyCropWindow
            overlayNodeId = maskOverlayNodeId
            overlayLayerId = maskOverlayLayerId
            overlayEnabled = showMaskOverlay
            runPass1 = scenePassDirty || sourceTextureMissingOrInvalid || bitmapToUpload != null || linearToUpload != null || activeBaseSceneTarget == null
            runGraphPass = runPass1 || graphDirty || activeFinalSceneTarget == null
        }

        if (sourceTextureMissingOrInvalid && sourceTextureId != 0) {
            // The cached texture handle is no longer valid in the current GL context:
            // forget stale caches without calling glDelete* on possibly reused IDs.
            sourceTextureId = 0
            sourceWidth = 0
            sourceHeight = 0
            uploadedBitmapVersion = -1L
            fboPool.invalidateAll()
            maskComposer.invalidateAll()
            curveLutTexture.invalidate()
            overlayTexture.invalidate()
            portraitMaskTexture.invalidate()
            brushMaskTexture.invalidate()
            activeBaseSceneTarget = null
            activeFinalSceneTarget = null
            activeMaskOverlayTarget = null
            graphDirtyTracker.invalidateAll()
        }

        val uploadBitmapCandidate = bitmapToUpload
        val uploadLinearCandidate = linearToUpload
        val shouldAttemptUpload = targetVersion != failedUploadVersion || sourceTextureMissingOrInvalid
        if (shouldAttemptUpload && (uploadLinearCandidate != null || (uploadBitmapCandidate != null && !uploadBitmapCandidate.isRecycled))) {
            val uploaded = if (uploadLinearCandidate != null && uploadLinearSourceTexture(uploadLinearCandidate)) {
                true
            } else if (uploadBitmapCandidate != null && !uploadBitmapCandidate.isRecycled) {
                uploadSourceTexture(uploadBitmapCandidate)
            } else {
                false
            }
            if (uploaded) {
                uploadedBitmapVersion = targetVersion
                failedUploadVersion = -1L
                synchronized(lock) {
                    if (hasNewVersion) {
                        lastUploadedBitmap = uploadBitmapCandidate?.takeIf { !it.isRecycled }
                        lastUploadedLinearRgba16F = uploadLinearCandidate
                    } else {
                        lastUploadedBitmap = uploadBitmapCandidate?.takeIf { !it.isRecycled } ?: lastUploadedBitmap
                        lastUploadedLinearRgba16F = uploadLinearCandidate ?: lastUploadedLinearRgba16F
                    }
                    if (bitmapVersion == targetVersion && pendingBitmap === uploadBitmapCandidate) {
                        pendingBitmap = null
                        pendingLinearRgba16F = null
                    }
                }
                fboPool.releaseAll()
                maskComposer.releaseAll()
                activeInteractiveBaseTarget = null
                activeMaskOverlayTarget = null
                graphDirtyTracker.invalidateAll()
                runPass1 = true
                interactiveBaseDirty = true
                runGraphPass = true
            } else {
                failedUploadVersion = targetVersion
                _telemetry.value = _telemetry.value.copy(
                    lastError = "Source texture upload failed",
                    isFatalError = false
                )
                if (sourceTextureId == 0 || sourceWidth <= 0 || sourceHeight <= 0) {
                    return
                }
            }
        }

        if (sourceTextureId == 0 || sourceWidth <= 0 || sourceHeight <= 0) {
            return
        }

        val useInteractive = viewportScale <= INTERACTIVE_MAX_ZOOM_SCALE &&
            maxOf(sourceWidth, sourceHeight) > INTERACTIVE_MAX_EDGE_PX &&
            (externalInteractiveActive || lastGraphWasRapidBurst)
        if (useInteractive != lastRenderedInteractive) {
            runGraphPass = true
        }

        if (runPass1) {
            protectedKeyScratch.clear()
            protectedKeyScratch.add(SCENE_FBO_KEY)
            val baseFbo = fboPool.acquireOrCreate(
                key = SCENE_FBO_KEY,
                width = sourceWidth,
                height = sourceHeight,
                preferHalfFloat16Bit = preferHalfFloat16Bit,
                protectedKeys = protectedKeyScratch
            )
            if (baseFbo == null) {
                _telemetry.value = _telemetry.value.copy(
                    lastError = "Scene framebuffer allocation failed",
                    isFatalError = false
                )
                return
            }
            activeBaseSceneTarget = baseFbo
            activeBaseTargetKey = SCENE_FBO_KEY
            executeSceneLinearPass(p1, baseFbo, activeTransform)
            synchronized(lock) { scenePassDirty = false }
            interactiveBaseDirty = true
            activeInteractiveBaseTarget = null
        }

        val baseScene = activeBaseSceneTarget ?: return
        var evalBase = baseScene
        var evalBaseKey = SCENE_FBO_KEY
        if (useInteractive) {
            val (iW, iH) = computeInteractiveDimensions(sourceWidth, sourceHeight, INTERACTIVE_MAX_EDGE_PX)
            val existingInteractive = activeInteractiveBaseTarget?.takeIf {
                !interactiveBaseDirty && it.width == iW && it.height == iH && fboPool.containsTarget(it)
            }
            if (existingInteractive != null) {
                evalBase = existingInteractive
                evalBaseKey = INTERACTIVE_SCENE_FBO_KEY
            } else {
                protectedKeyScratch.clear()
                protectedKeyScratch.add(SCENE_FBO_KEY)
                protectedKeyScratch.add(INTERACTIVE_SCENE_FBO_KEY)
                val iFbo = fboPool.acquireOrCreate(
                    key = INTERACTIVE_SCENE_FBO_KEY,
                    width = iW,
                    height = iH,
                    preferHalfFloat16Bit = preferHalfFloat16Bit,
                    protectedKeys = protectedKeyScratch
                )
                if (iFbo != null) {
                    executeLinearDownscalePass(p1, baseScene.textureId, iFbo)
                    activeInteractiveBaseTarget = iFbo
                    interactiveBaseDirty = false
                    evalBase = iFbo
                    evalBaseKey = INTERACTIVE_SCENE_FBO_KEY
                }
            }
        }

        val isInteractiveEval = evalBaseKey == INTERACTIVE_SCENE_FBO_KEY
        var cacheHits = 0
        var evaluatedCount = 0
        var activeNodesTotal = 0

        if (runGraphPass) {
            val compiled = EditGraphGpuBridge.compile(
                graph = currentGraph,
                showBeforeOriginal = bypassOriginal,
                dirtyTracker = graphDirtyTracker,
                sourceWidth = evalBase.width,
                sourceHeight = evalBase.height,
                applyCropWindow = cropEnabled
            )
            val nodes = compiled.activeNodes
            activeNodesTotal = nodes.size
            var currentTarget = evalBase
            var currentProtectedKey = evalBaseKey
            var overlayTargetMatch: GlFramebufferTarget? = null
            var overlayInputTexId = 0
            var overlayTargetW = evalBase.width
            var overlayTargetH = evalBase.height
            var pingToggle = false
            val pFast = fastPointProgram

            var idx = 0
            while (idx < nodes.size) {
                val first = nodes[idx]
                val nodeInputTexId = currentTarget.textureId
                val targetW = first.geometry?.outputWidth ?: currentTarget.width
                val targetH = first.geometry?.outputHeight ?: currentTarget.height
                if (overlayEnabled && !bypassOriginal && first.nodeId == overlayNodeId) {
                    overlayInputTexId = nodeInputTexId
                    overlayTargetW = targetW
                    overlayTargetH = targetH
                }

                // Coalesce contiguous unmasked, Normal-blend point ops into a single compact shader pass.
                var fusedEnd = idx
                var colorGradeUsed = false
                if (pFast != null && isFusablePointOp(first) && !(overlayEnabled && !bypassOriginal && first.nodeId == overlayNodeId)) {
                    while (fusedEnd < nodes.size && (fusedEnd - idx) < StudioFastShaders.MAX_FUSED_OPS) {
                        val cand = nodes[fusedEnd]
                        if (!isFusablePointOp(cand)) break
                        if (fusedEnd > idx && overlayEnabled && !bypassOriginal && cand.nodeId == overlayNodeId) break
                        if (cand.shaderKindId == EditGraphGpuBridge.SHADER_KIND_COLOR_GRADE) {
                            if (colorGradeUsed) break
                            colorGradeUsed = true
                        }
                        fusedEnd++
                    }
                }

                if (pFast != null && fusedEnd > idx) {
                    val lastInBatch = nodes[fusedEnd - 1]
                    val batchKey = if (isInteractiveEval) {
                        if (pingToggle) INTERACTIVE_PING_B_KEY else INTERACTIVE_PING_A_KEY
                    } else {
                        "fused_fp_${lastInBatch.cumulativeFingerprint}_c${if (cropEnabled) 1 else 0}"
                    }
                    val cached = if (isInteractiveEval) null else fboPool.peekValid(batchKey, targetW, targetH)
                    if (cached != null) {
                        currentTarget = cached
                        currentProtectedKey = batchKey
                        cacheHits += (fusedEnd - idx)
                    } else {
                        protectedKeyScratch.clear()
                        protectedKeyScratch.add(SCENE_FBO_KEY)
                        protectedKeyScratch.add(evalBaseKey)
                        protectedKeyScratch.add(currentProtectedKey)
                        val outFbo = fboPool.acquireOrCreate(
                            key = batchKey,
                            width = targetW,
                            height = targetH,
                            preferHalfFloat16Bit = preferHalfFloat16Bit,
                            protectedKeys = protectedKeyScratch
                        ) ?: break
                        executeFusedPointPass(pFast, nodeInputTexId, outFbo, nodes, idx, fusedEnd)
                        currentTarget = outFbo
                        currentProtectedKey = batchKey
                        if (isInteractiveEval) pingToggle = !pingToggle
                        evaluatedCount++
                    }
                    idx = fusedEnd
                    continue
                }

                val cacheKey = if (isInteractiveEval) {
                    if (pingToggle) INTERACTIVE_PING_B_KEY else INTERACTIVE_PING_A_KEY
                } else {
                    "node_fp_${first.cumulativeFingerprint}_c${if (cropEnabled) 1 else 0}"
                }
                val cached = if (isInteractiveEval) null else fboPool.peekValid(cacheKey, targetW, targetH)
                if (cached != null) {
                    currentTarget = cached
                    currentProtectedKey = cacheKey
                    cacheHits++
                } else {
                    protectedKeyScratch.clear()
                    protectedKeyScratch.add(SCENE_FBO_KEY)
                    protectedKeyScratch.add(evalBaseKey)
                    protectedKeyScratch.add(currentProtectedKey)
                    val outFbo = fboPool.acquireOrCreate(
                        key = cacheKey,
                        width = targetW,
                        height = targetH,
                        preferHalfFloat16Bit = preferHalfFloat16Bit,
                        protectedKeys = protectedKeyScratch
                    ) ?: break
                    val composedMask = maskComposer.composeEffectiveMask(
                        program = pMask,
                        quadBuffer = fboQuadBuffer,
                        nodeMask = first.mask,
                        layerMask = first.layerMask,
                        sceneInputTextureId = nodeInputTexId,
                        targetWidth = targetW,
                        targetHeight = targetH,
                        fullImageAspect = targetW.toFloat() / targetH.coerceAtLeast(1).toFloat(),
                        preferHalfFloat = preferHalfFloat16Bit
                    )
                    if (overlayEnabled && !bypassOriginal && overlayLayerId == null && first.nodeId == overlayNodeId && composedMask != null) {
                        overlayTargetMatch = composedMask
                    }
                    executeNodePass(pNode, nodeInputTexId, outFbo, first, composedMask?.textureId)
                    currentTarget = outFbo
                    currentProtectedKey = cacheKey
                    if (isInteractiveEval) pingToggle = !pingToggle
                    evaluatedCount++
                }
                idx++
            }
            activeFinalSceneTarget = currentTarget
            activeFinalTargetKey = currentProtectedKey
            lastRenderedInteractive = isInteractiveEval

            // Compose live translucent ruby/amber mask overlay for either an active common layer
            // or the active tool's per-node mask stack.
            val overlayStack = if (overlayEnabled && !bypassOriginal) {
                when {
                    overlayLayerId != null -> currentGraph?.findLayer(overlayLayerId)?.effectiveMaskStack()?.takeIf { it.hasActiveMask }
                    overlayNodeId != null -> currentGraph?.findNode(overlayNodeId)?.effectiveMaskStack()?.takeIf { it.hasActiveMask }
                    else -> null
                }
            } else {
                null
            }
            activeMaskOverlayTarget = if (overlayStack != null) {
                overlayTargetMatch?.takeIf { maskComposer.isTargetValid(it) } ?: run {
                    val sceneId = if (overlayLayerId != null) {
                        baseScene.textureId
                    } else if (overlayInputTexId != 0) {
                        overlayInputTexId
                    } else {
                        currentTarget.textureId
                    }
                    val ovW = if (overlayLayerId != null) {
                        currentTarget.width
                    } else if (overlayInputTexId != 0) {
                        overlayTargetW
                    } else {
                        currentTarget.width
                    }
                    val ovH = if (overlayLayerId != null) {
                        currentTarget.height
                    } else if (overlayInputTexId != 0) {
                        overlayTargetH
                    } else {
                        currentTarget.height
                    }
                    maskComposer.composeMask(
                        program = pMask,
                        quadBuffer = fboQuadBuffer,
                        stack = overlayStack,
                        stackFingerprint = com.example.core.imaging.MaskEngine.computeMaskStackFingerprint(overlayStack),
                        sceneInputTextureId = sceneId,
                        targetWidth = ovW,
                        targetHeight = ovH,
                        fullImageAspect = ovW.toFloat() / ovH.coerceAtLeast(1).toFloat(),
                        preferHalfFloat = preferHalfFloat16Bit
                    )
                }
            } else {
                null
            }
            synchronized(lock) { graphDirty = false }
        } else {
            val prev = _telemetry.value
            activeNodesTotal = prev.activeNodeCount
            cacheHits = prev.activeNodeCount
            evaluatedCount = 0
        }

        val finalTarget = activeFinalSceneTarget ?: baseScene
        val rollOffAmount = if (bypassOriginal) {
            if (activeTransform.enableSceneToneMapping) 1f else 0f
        } else {
            currentGraph?.sceneToneRollOffAmount(activeTransform.enableSceneToneMapping)
                ?: if (activeTransform.enableSceneToneMapping) 1f else 0f
        }
        executeDisplayPass(p2, finalTarget, activeMaskOverlayTarget, activeTransform, rollOffAmount)

        val nowNs = SystemClock.elapsedRealtimeNanos()
        val elapsedMs = (nowNs - startNs) / 1_000_000f
        val prev = _telemetry.value
        val structuralChanged = !prev.isInitialized ||
            prev.activePrecision != finalTarget.precision ||
            prev.sourceWidth != sourceWidth ||
            prev.sourceHeight != sourceHeight ||
            prev.activeNodeCount != activeNodesTotal ||
            prev.cachedNodeHits != cacheHits ||
            prev.evaluatedNodeCount != evaluatedCount ||
            prev.lastError != null ||
            prev.isFatalError
        val hudDue = telemetryHudEnabled && (nowNs - lastTelemetryEmitNs >= TELEMETRY_HUD_INTERVAL_NS)
        if (structuralChanged || hudDue) {
            lastTelemetryEmitNs = nowNs
            _telemetry.value = prev.copy(
                isInitialized = true,
                activePrecision = finalTarget.precision,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                lastFrameDurationMs = if (telemetryHudEnabled) elapsedMs else prev.lastFrameDurationMs,
                activeNodeCount = activeNodesTotal,
                cachedNodeHits = cacheHits,
                evaluatedNodeCount = evaluatedCount,
                lastError = null,
                isFatalError = false
            )
        }
    }

    fun trimGpuCaches(critical: Boolean) {
        trimGpuCaches(if (critical) MemoryPressureTier.CRITICAL else MemoryPressureTier.MODERATE)
    }

    fun trimGpuCaches(tier: MemoryPressureTier) {
        val canDeleteGl = contextActive.get() && hasCurrentEglContext()
        when (tier) {
            MemoryPressureTier.CRITICAL -> {
                if (canDeleteGl) {
                    fboPool.releaseAll()
                    maskComposer.trimCaches(critical = true)
                    if (sourceTextureId != 0) {
                        singleTexIdScratch[0] = sourceTextureId
                        GLES30.glDeleteTextures(1, singleTexIdScratch, 0)
                        sourceTextureId = 0
                    }
                    curveLutTexture.release()
                    overlayTexture.release()
                    portraitMaskTexture.release()
                    brushMaskTexture.release()
                } else {
                    fboPool.invalidateAll()
                    maskComposer.invalidateAll()
                    sourceTextureId = 0
                    curveLutTexture.invalidate()
                    overlayTexture.invalidate()
                    portraitMaskTexture.invalidate()
                    brushMaskTexture.invalidate()
                }
                activeBaseSceneTarget = null
                activeInteractiveBaseTarget = null
                activeFinalSceneTarget = null
                activeMaskOverlayTarget = null
                graphDirtyTracker.invalidateAll()
                synchronized(lock) {
                    uploadedBitmapVersion = -1L
                    scenePassDirty = true
                    interactiveBaseDirty = true
                    lastRenderedInteractive = false
                    graphDirty = true
                }
            }
            MemoryPressureTier.LOW_MEMORY -> {
                if (canDeleteGl) {
                    fboPool.releaseAll()
                    maskComposer.trimCaches(critical = true)
                } else {
                    fboPool.invalidateAll()
                    maskComposer.invalidateAll()
                }
                activeBaseSceneTarget = null
                activeInteractiveBaseTarget = null
                activeFinalSceneTarget = null
                activeMaskOverlayTarget = null
                graphDirtyTracker.invalidateAll()
                synchronized(lock) {
                    scenePassDirty = true
                    interactiveBaseDirty = true
                    lastRenderedInteractive = false
                    graphDirty = true
                }
            }
            MemoryPressureTier.MODERATE -> {
                if (canDeleteGl) {
                    // Shed idle cached intermediate FBOs while keeping active base/final FBOs if present
                    protectedKeyScratch.clear()
                    protectedKeyScratch.add(activeBaseTargetKey)
                    protectedKeyScratch.add(activeFinalTargetKey)
                    fboPool.trimToMemoryBudget(
                        targetMaxEntries = 2,
                        targetMaxBytes = 32L * 1024L * 1024L,
                        protectedKeys = protectedKeyScratch
                    )
                    maskComposer.trimCaches(critical = false)
                }
                activeInteractiveBaseTarget = null
                interactiveBaseDirty = true
                activeMaskOverlayTarget = null
            }
            MemoryPressureTier.NONE -> Unit
        }
    }

    fun releaseGlResources() {
        val hadActiveContext = contextActive.getAndSet(false)
        val canDeleteGl = hadActiveContext && hasCurrentEglContext()
        if (canDeleteGl) {
            if (sourceTextureId != 0) {
                singleTexIdScratch[0] = sourceTextureId
                GLES30.glDeleteTextures(1, singleTexIdScratch, 0)
                sourceTextureId = 0
            }
            curveLutTexture.release()
            overlayTexture.release()
            portraitMaskTexture.release()
            brushMaskTexture.release()
            maskComposer.releaseAll()
            fboPool.releaseAll()
            pass1Program?.release()
            maskComposeProgram?.release()
            nodeEvalProgram?.release()
            fastPointProgram?.release()
            pass2Program?.release()
        } else {
            sourceTextureId = 0
            curveLutTexture.invalidate()
            overlayTexture.invalidate()
            portraitMaskTexture.invalidate()
            brushMaskTexture.invalidate()
            maskComposer.invalidateAll()
            fboPool.invalidateAll()
            pass1Program?.invalidate()
            maskComposeProgram?.invalidate()
            nodeEvalProgram?.invalidate()
            fastPointProgram?.invalidate()
            pass2Program?.invalidate()
        }
        sourceWidth = 0
        sourceHeight = 0
        activeBaseSceneTarget = null
        activeInteractiveBaseTarget = null
        activeFinalSceneTarget = null
        activeMaskOverlayTarget = null
        graphDirtyTracker.invalidateAll()
        pass1Program = null
        maskComposeProgram = null
        nodeEvalProgram = null
        fastPointProgram = null
        pass2Program = null
        synchronized(lock) {
            pendingBitmap = null
            pendingLinearRgba16F = null
            lastUploadedBitmap = null
            lastUploadedLinearRgba16F = null
            uploadedBitmapVersion = -1L
            failedUploadVersion = -1L
            scenePassDirty = true
            interactiveBaseDirty = true
            lastRenderedInteractive = false
            graphDirty = true
        }
    }

    private fun hasCurrentEglContext(): Boolean = runCatching {
        EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
    }.getOrDefault(false)

    private fun uploadLinearSourceTexture(buffer: LinearRgba16FBuffer): Boolean {
        if (buffer.width <= 0 || buffer.height <= 0) return false
        return try {
            // Drain any stale GL errors before probing RGBA16F upload
            while (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
                // drain
            }
            if (sourceTextureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                sourceTextureId = ids[0]
            }
            if (sourceTextureId == 0) return false
            val halfBuf = buffer.halfFloatRgba
            halfBuf.position(0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA16F,
                buffer.width,
                buffer.height,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_HALF_FLOAT,
                halfBuf
            )
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            val err = GLES30.glGetError()
            if (err != GLES30.GL_NO_ERROR) {
                Log.w(TAG, "GL_RGBA16F linear upload error ($err), falling back to bitmap texture")
                return false
            }
            sourceWidth = buffer.width
            sourceHeight = buffer.height
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Skipped linear FP16 upload: ${t.javaClass.simpleName}")
            false
        }
    }

    private fun uploadSourceTexture(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return false
        val texWidth = bitmap.width
        val texHeight = bitmap.height
        var tempCopy: Bitmap? = null
        return try {
            while (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
                // drain stale GL errors
            }
            val uploadBitmap = if (bitmap.config == Bitmap.Config.ARGB_8888) {
                bitmap
            } else {
                val converted = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    ?: return false
                tempCopy = converted
                converted
            }
            if (sourceTextureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                sourceTextureId = ids[0]
            }
            if (sourceTextureId == 0 || uploadBitmap.isRecycled) return false
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, uploadBitmap, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            val err = GLES30.glGetError()
            if (err != GLES30.GL_NO_ERROR) {
                Log.w(TAG, "GPU source texture upload GL error ($err)")
                return false
            }

            sourceWidth = texWidth
            sourceHeight = texHeight
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Skipped GPU source upload: ${t.javaClass.simpleName}")
            false
        } finally {
            if (tempCopy != null && !tempCopy.isRecycled) {
                tempCopy.recycle()
            }
        }
    }

    private fun executeSceneLinearPass(
        program: GlShaderProgram,
        target: GlFramebufferTarget,
        transform: ColorPipelineTransform
    ) {
        if (sourceTextureId == 0) return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fboId)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
        program.setInt("uSourceTex", 0)
        program.setInt("uInputTransferId", transform.inputProfile.shaderTransferId)
        program.setMat3("uInputToWorkingMatrix", transform.inputToWorkingMatrix3x3)
        program.setVec4("uSourceCropUv", 0f, 0f, 1f, 1f)

        drawQuad(fboQuadBuffer)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun executeLinearDownscalePass(
        program: GlShaderProgram,
        inputTextureId: Int,
        target: GlFramebufferTarget
    ) {
        if (inputTextureId == 0) return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fboId)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
        program.setInt("uSourceTex", 0)
        // Input is already scene-referred linear working space -> bypass EOTF and matrix.
        program.setInt("uInputTransferId", 2)
        program.setMat3("uInputToWorkingMatrix", ColorSpaceManager.MATRIX_IDENTITY)
        program.setVec4("uSourceCropUv", 0f, 0f, 1f, 1f)

        drawQuad(fboQuadBuffer)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun executeFusedPointPass(
        program: GlShaderProgram,
        inputTextureId: Int,
        target: GlFramebufferTarget,
        nodes: List<CompiledGpuNode>,
        startIndex: Int,
        endExclusive: Int
    ) {
        if (inputTextureId == 0) return
        val count = (endExclusive - startIndex).coerceIn(1, StudioFastShaders.MAX_FUSED_OPS)
        var wheelNode: CompiledGpuNode? = null
        for (i in 0 until count) {
            val node = nodes[startIndex + i]
            fusedOpKinds[i] = node.shaderKindId
            fusedOpOpacities[i] = node.opacity
            val base = i * 4
            fusedOpParams0[base] = node.p0
            fusedOpParams0[base + 1] = node.p1
            fusedOpParams0[base + 2] = node.p2
            fusedOpParams0[base + 3] = node.p3
            fusedOpParams1[base] = node.p4
            fusedOpParams1[base + 1] = node.p5
            fusedOpParams1[base + 2] = node.p6
            fusedOpParams1[base + 3] = node.p7
            if (node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_COLOR_GRADE) {
                wheelNode = node
            }
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fboId)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
        program.setInt("uInputTex", 0)
        program.setInt("uOpCount", count)
        program.setIntArray("uOpKinds", fusedOpKinds, count)
        program.setFloatArray("uOpOpacities", fusedOpOpacities, count)
        program.setVec4Array("uOpParams0", fusedOpParams0, count)
        program.setVec4Array("uOpParams1", fusedOpParams1, count)
        val wheels = wheelNode?.colorWheels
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
        program.setVec4("uTileUvWindow", 0f, 0f, 1f, 1f)
        program.setFloat("uFullImageAspect", target.width.toFloat() / target.height.coerceAtLeast(1).toFloat())

        drawQuad(fboQuadBuffer)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun executeNodePass(
        program: GlShaderProgram,
        inputTextureId: Int,
        target: GlFramebufferTarget,
        node: CompiledGpuNode,
        nodeMaskTextureId: Int?
    ) {
        if (inputTextureId == 0) return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fboId)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
        program.setInt("uInputTex", 0)
        val lutTexId = curveLutTexture.bindAndSync(
            payload = node.curveLut,
            preferHalfFloat = preferHalfFloat16Bit,
            textureUnit = GLES30.GL_TEXTURE1
        )
        if (lutTexId == 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            return
        }
        program.setInt("uCurveLutTex", 1)
        val hasMaskTex = nodeMaskTextureId != null && nodeMaskTextureId != 0
        val boundMaskTexId = nodeMaskTextureId?.takeIf { it != 0 } ?: maskComposer.fallbackWhiteTextureId()
        if (boundMaskTexId == 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            return
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boundMaskTexId)
        program.setInt("uNodeMaskTex", 2)
        program.setInt("uHasNodeMaskTex", if (hasMaskTex) 1 else 0)

        val hasOverlayTex = if (node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_PORTRAIT_RETOUCH) {
            val pp = node.portraitParams
            if (pp != null) {
                val asp = (target.width.coerceAtLeast(1).toFloat() / target.height.coerceAtLeast(1).toFloat())
                val maskW = if (asp >= 1f) 256 else (256f * asp).toInt().coerceAtLeast(64)
                val maskH = if (asp >= 1f) (256f / asp).toInt().coerceAtLeast(64) else 256
                portraitMaskTexture.bindAndSyncRgbaBytes(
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
                portraitMaskTexture.bindAndSync(null, GLES30.GL_TEXTURE3, null)
            }
        } else if (node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_BRUSH_ADJUST) {
            val bp = node.brushParams
            if (bp != null && bp.strokes.isNotEmpty()) {
                val asp = (target.width.coerceAtLeast(1).toFloat() / target.height.coerceAtLeast(1).toFloat())
                val maxEdge = EditGraphGpuBridge.BRUSH_ADJUST_MAP_MAX_EDGE
                val mapW = if (asp >= 1f) maxEdge else (maxEdge * asp).toInt().coerceAtLeast(64)
                val mapH = if (asp >= 1f) (maxEdge / asp).toInt().coerceAtLeast(64) else maxEdge
                brushMaskTexture.bindAndSyncRgbaBytes(
                    cacheKey = "${node.overlayAssetId}:${mapW}x$mapH",
                    width = mapW,
                    height = mapH,
                    textureUnit = GLES30.GL_TEXTURE3
                ) {
                    EditGraphGpuBridge.rasterizeBrushAdjustMap(bp, mapW, mapH)
                }
            } else {
                brushMaskTexture.bindAndSync(null, GLES30.GL_TEXTURE3, null)
            }
        } else {
            overlayTexture.bindAndSync(
                assetId = if (node.shaderKindId == EditGraphGpuBridge.SHADER_KIND_DOUBLE_EXPOSURE) node.overlayAssetId else null,
                textureUnit = GLES30.GL_TEXTURE3,
                bitmapProvider = overlayBitmapProvider
            )
        }
        program.setInt("uOverlayTex", 3)
        program.setInt("uHasOverlayTex", if (hasOverlayTex) 1 else 0)

        program.setInt("uNodeKind", node.shaderKindId)
        program.setInt("uBlendMode", node.blendModeId)
        program.setFloat("uOpacity", node.opacity)
        program.setVec4("uParams", node.p0, node.p1, node.p2, node.p3)
        program.setVec4("uParams2", node.p4, node.p5, node.p6, node.p7)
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
        program.setVec4("uGeomSourceWindow", 0f, 0f, 1f, 1f)
        program.setInt("uHasHealSrcTex", 0)
        program.setInt("uHealSrcTex", 4)
        program.setVec4("uHealSrcUvWindow", 0f, 0f, 1f, 1f)
        val heal = node.healPayload
        if (heal != null && heal.count > 0) {
            program.setInt("uHealCount", heal.count)
            program.setVec4Array("uHealGeom", heal.geomVec4, heal.count)
            program.setVec4Array("uHealPatch", heal.patchVec4, heal.count)
            program.setVec4Array("uHealMeta", heal.metaVec4, heal.count)
        } else {
            program.setInt("uHealCount", 0)
        }
        val selective = node.selectivePayload
        if (selective != null && selective.count > 0) {
            program.setInt("uSelectiveCount", selective.count)
            program.setVec4Array("uSelectiveGeom", selective.geomVec4, selective.count)
            program.setVec4Array("uSelectiveSample", selective.sampleVec4, selective.count)
            program.setVec4Array("uSelectiveAdj", selective.adjVec4, selective.count)
        } else {
            program.setInt("uSelectiveCount", 0)
        }
        program.setVec2("uTexelSize", 1f / target.width.coerceAtLeast(1), 1f / target.height.coerceAtLeast(1))
        program.setVec4("uTileUvWindow", 0f, 0f, 1f, 1f)
        program.setFloat("uFullImageAspect", target.width.toFloat() / target.height.coerceAtLeast(1).toFloat())

        drawQuad(fboQuadBuffer)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun executeDisplayPass(
        program: GlShaderProgram,
        sceneTarget: GlFramebufferTarget,
        maskOverlayTarget: GlFramebufferTarget?,
        transform: ColorPipelineTransform,
        rollOffAmount: Float
    ) {
        if (sceneTarget.textureId == 0) return
        val validOverlayTarget = maskOverlayTarget?.takeIf { maskComposer.isTargetValid(it) }
        val overlayTexId = validOverlayTarget?.textureId ?: maskComposer.fallbackWhiteTextureId()
        if (overlayTexId == 0) return

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneTarget.textureId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTexId)
        val outputMatrix = if (transform.outputTarget == DisplayColorTarget.DISPLAY_P3_WIDE && surfaceSupportsWideP3) {
            transform.workingToOutputMatrix3x3
        } else {
            ColorSpaceManager.MATRIX_IDENTITY
        }
        val panNdcX = (viewportPanPixelsX / viewportWidth.coerceAtLeast(1).toFloat()) * 2f
        val panNdcY = -(viewportPanPixelsY / viewportHeight.coerceAtLeast(1).toFloat()) * 2f

        program.setInt("uSceneTex", 0)
        program.setInt("uMaskOverlayTex", 1)
        program.setFloat("uMaskOverlayAlpha", if (validOverlayTarget != null) 0.46f else 0f)
        program.setMat3("uWorkingToOutputMatrix", outputMatrix)
        program.setInt("uToneMapEnabled", if (transform.enableSceneToneMapping && rollOffAmount > 0.001f) 1 else 0)
        program.setFloat("uToneRollOffAmount", rollOffAmount.coerceIn(0f, 1f))
        program.setFloat("uImageAspect", sceneTarget.width.toFloat() / sceneTarget.height.coerceAtLeast(1).toFloat())
        program.setFloat("uViewportAspect", viewportWidth.toFloat() / viewportHeight.coerceAtLeast(1).toFloat())
        program.setFloat("uScale", viewportScale)
        program.setVec2("uPanNdc", panNdcX, panNdcY)

        drawQuad(displayQuadBuffer)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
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

    internal data class SourceUploadSelection<B, L>(
        val bitmap: B?,
        val linear: L?
    )

    internal companion object {
        const val TAG = "PixelEdgeGlRenderer"
        const val SCENE_FBO_KEY = "studio_scene_linear"
        const val INTERACTIVE_SCENE_FBO_KEY = "studio_scene_interactive"
        const val INTERACTIVE_PING_A_KEY = "studio_interactive_ping_a"
        const val INTERACTIVE_PING_B_KEY = "studio_interactive_ping_b"
        const val INTERACTIVE_MAX_EDGE_PX = 1080
        const val INTERACTIVE_MAX_ZOOM_SCALE = 1.25f
        const val RAPID_EDIT_WINDOW_MS = 220L
        const val SETTLE_REFINE_DELAY_MS = 180L
        const val TELEMETRY_HUD_INTERVAL_NS = 250_000_000L

        fun computeInteractiveDimensions(
            sourceWidth: Int,
            sourceHeight: Int,
            maxEdgePx: Int = INTERACTIVE_MAX_EDGE_PX
        ): Pair<Int, Int> {
            val w = sourceWidth.coerceAtLeast(1)
            val h = sourceHeight.coerceAtLeast(1)
            val cap = maxEdgePx.coerceAtLeast(256)
            val longEdge = maxOf(w, h)
            if (longEdge <= cap) return w to h
            val scale = cap.toFloat() / longEdge.toFloat()
            return (w * scale).toInt().coerceAtLeast(1) to (h * scale).toInt().coerceAtLeast(1)
        }

        fun isFusablePointOp(node: CompiledGpuNode): Boolean {
            if (node.blendModeId != 0) return false
            if (node.mask.hasMaskStack || node.mask.maskType != 0) return false
            val lm = node.layerMask
            if (lm != null && (lm.hasMaskStack || lm.maskType != 0)) return false
            return when (node.shaderKindId) {
                EditGraphGpuBridge.SHADER_KIND_EXPOSURE_TONE,
                EditGraphGpuBridge.SHADER_KIND_WHITE_BALANCE,
                EditGraphGpuBridge.SHADER_KIND_COLOR_GRADE,
                EditGraphGpuBridge.SHADER_KIND_COLOUR,
                EditGraphGpuBridge.SHADER_KIND_VIGNETTE -> true
                else -> false
            }
        }

        fun shouldReuploadSource(
            targetVersion: Long,
            uploadedVersion: Long,
            sourceTextureValid: Boolean
        ): Boolean = !sourceTextureValid || targetVersion != uploadedVersion

        /**
         * Selects which source bitmap/linear buffer should be uploaded on the current frame.
         * - When a new source version is pending (`pendingBitmap` or `pendingLinear` is non-null),
         *   uses the pending pair verbatim so a new JPEG never inherits a previous RAW buffer.
         * - When recovering from context loss (`uploadedBitmapVersion == -1L` or invalid texture)
         *   with no pending source queued yet, falls back to the last uploaded pair so the photo
         *   redraws immediately instead of rendering blank.
         */
        fun <B, L> resolveSourceUploadSelection(
            hasNewVersion: Boolean,
            sourceTextureValid: Boolean,
            pendingBitmap: B?,
            pendingLinear: L?,
            lastUploadedBitmap: B?,
            lastUploadedLinear: L?
        ): SourceUploadSelection<B, L> {
            val hasPending = pendingBitmap != null || pendingLinear != null
            if (hasNewVersion && hasPending) {
                return SourceUploadSelection(bitmap = pendingBitmap, linear = pendingLinear)
            }
            if (hasNewVersion || !sourceTextureValid) {
                return SourceUploadSelection(
                    bitmap = pendingBitmap ?: lastUploadedBitmap,
                    linear = pendingLinear ?: lastUploadedLinear
                )
            }
            return SourceUploadSelection(bitmap = null, linear = null)
        }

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
