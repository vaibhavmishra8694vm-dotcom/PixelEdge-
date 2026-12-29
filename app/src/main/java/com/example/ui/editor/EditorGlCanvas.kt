package com.example.ui.editor

import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.gpu.GpuRenderTelemetry
import com.example.core.gpu.MemoryPressureTier
import com.example.core.gpu.PixelEdgeGlRenderer
import com.example.core.gpu.TileMemoryBudget
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeId
import com.example.core.imaging.ColorPipelineTransform
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.raw.LinearRgba16FBuffer
import com.example.ui.theme.LocalStudioColors
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface

/**
 * Hardware-accelerated OpenGL ES 3.x Studio Canvas backed by GL_RGBA16F linear FBOs.
 * Executes the ordered non-destructive EditGraph with per-node FBO caching, negotiates Display P3
 * EGL surface colorspace when supported, trims/releases GPU handles on pause/memory-pressure/dispose,
 * and falls back seamlessly to Compose Image if the device lacks ES 3.x or shader compilation fails.
 */
@Composable
fun EditorGlCanvas(
    bitmap: Bitmap,
    displayName: String,
    colorTransform: ColorPipelineTransform,
    editGraph: EditGraph,
    showBeforeOriginal: Boolean,
    applyCropWindow: Boolean = true,
    maskOverlayNodeId: EditNodeId? = null,
    maskOverlayLayerId: String? = null,
    showMaskOverlay: Boolean = false,
    budget: TileMemoryBudget,
    supportsGlEs3: Boolean,
    scale: Float,
    offset: Offset,
    memoryPressureEvents: SharedFlow<Int>,
    onTelemetryChanged: (GpuRenderTelemetry) -> Unit,
    modifier: Modifier = Modifier,
    linearRgba16F: LinearRgba16FBuffer? = null,
    showTelemetryHud: Boolean = false,
    isInteracting: Boolean = false
) {
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val canvasBg = LocalStudioColors.current.canvasBg
    val preferDisplayP3 = colorTransform.outputTarget == DisplayColorTarget.DISPLAY_P3_WIDE
    var glSetupFailed by remember(supportsGlEs3) { mutableStateOf(!supportsGlEs3) }

    if (glSetupFailed || bitmap.isRecycled) {
        if (!bitmap.isRecycled) {
            val fallbackBitmap = remember(bitmap) { bitmap.asImageBitmap() }
            Image(
                bitmap = fallbackBitmap,
                contentDescription = displayName,
                contentScale = ContentScale.Fit,
                modifier = modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
            )
        }
        return
    }

    val latestBitmap = rememberUpdatedState(bitmap)
    val latestTransform = rememberUpdatedState(colorTransform)
    val latestLinear = rememberUpdatedState(linearRgba16F)
    val latestGraph = rememberUpdatedState(editGraph)
    val latestShowBefore = rememberUpdatedState(showBeforeOriginal)
    val latestApplyCrop = rememberUpdatedState(applyCropWindow)
    val latestMaskNodeId = rememberUpdatedState(maskOverlayNodeId)
    val latestMaskLayerId = rememberUpdatedState(maskOverlayLayerId)
    val latestShowMaskOverlay = rememberUpdatedState(showMaskOverlay)
    val latestScale = rememberUpdatedState(scale)
    val latestOffset = rememberUpdatedState(offset)
    val latestOnTelemetryChanged = rememberUpdatedState(onTelemetryChanged)

    // Strictly one PixelEdgeGlRenderer per GLSurfaceView; recreate cleanly if precision or
    // EGL output colorspace target (sRGB vs Display P3) changes.
    key(budget.useHalfFloat16Bit, preferDisplayP3) {
        val renderer = remember {
            PixelEdgeGlRenderer(
                preferHalfFloat16Bit = budget.useHalfFloat16Bit,
                maxCachedFbos = budget.maxCachedFbos,
                overlayBitmapProvider = { assetId ->
                    com.example.core.storage.OverlayAssetStore.loadBitmap(
                        appContext,
                        assetId,
                        maxLongEdgePx = 2048
                    )
                }
            ).apply {
                updateMemoryBudget(budget)
                setCanvasBackgroundColor(canvasBg.red, canvasBg.green, canvasBg.blue)
            }
        }

        val telemetry by renderer.telemetry.collectAsStateWithLifecycle()
        var glSurfaceViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
        val syncTracker = remember { GlCanvasSyncTracker() }
        val settleRefineRunnable = remember(renderer) {
            Runnable {
                renderer.requestSettleRefine()
                glSurfaceViewRef?.requestRender()
            }
        }

        SideEffect {
            var shouldRender = false
            if (syncTracker.lastBg != canvasBg) {
                syncTracker.lastBg = canvasBg
                renderer.setCanvasBackgroundColor(canvasBg.red, canvasBg.green, canvasBg.blue)
                shouldRender = true
            }
            if (syncTracker.lastShowTelemetry != showTelemetryHud) {
                syncTracker.lastShowTelemetry = showTelemetryHud
                renderer.setTelemetryHudEnabled(showTelemetryHud)
            }
            if (syncTracker.lastInteracting != isInteracting) {
                syncTracker.lastInteracting = isInteracting
                renderer.setInteractivePreview(isInteracting)
                if (!isInteracting) {
                    glSurfaceViewRef?.removeCallbacks(settleRefineRunnable)
                }
                shouldRender = true
            }
            val graphChanged = syncTracker.lastGraph !== editGraph ||
                syncTracker.lastShowBefore != showBeforeOriginal ||
                syncTracker.lastApplyCrop != applyCropWindow ||
                syncTracker.lastMaskNodeId != maskOverlayNodeId ||
                syncTracker.lastMaskLayerId != maskOverlayLayerId ||
                syncTracker.lastShowMaskOverlay != showMaskOverlay
            if (graphChanged) {
                syncTracker.lastGraph = editGraph
                syncTracker.lastShowBefore = showBeforeOriginal
                syncTracker.lastApplyCrop = applyCropWindow
                syncTracker.lastMaskNodeId = maskOverlayNodeId
                syncTracker.lastMaskLayerId = maskOverlayLayerId
                syncTracker.lastShowMaskOverlay = showMaskOverlay
                renderer.setEditGraph(
                    graph = editGraph,
                    showBeforeOriginal = showBeforeOriginal,
                    applyCropWindow = applyCropWindow,
                    maskOverlayNodeId = maskOverlayNodeId,
                    maskOverlayLayerId = maskOverlayLayerId,
                    showMaskOverlay = showMaskOverlay
                )
                shouldRender = true
            }
            if (syncTracker.lastScale != scale || syncTracker.lastOffset != offset) {
                syncTracker.lastScale = scale
                syncTracker.lastOffset = offset
                renderer.updateViewportTransform(
                    scale = scale,
                    panPixelsX = offset.x,
                    panPixelsY = offset.y
                )
                shouldRender = true
            }
            val view = glSurfaceViewRef
            if (view != null && shouldRender) {
                view.requestRender()
                if (graphChanged && !isInteracting && renderer.shouldScheduleSettleRefine()) {
                    view.removeCallbacks(settleRefineRunnable)
                    view.postDelayed(settleRefineRunnable, PixelEdgeGlRenderer.SETTLE_REFINE_DELAY_MS)
                }
            }
        }

        LaunchedEffect(telemetry) {
            latestOnTelemetryChanged.value(telemetry)
            if (telemetry.isFatalError && telemetry.lastError != null) {
                glSetupFailed = true
            }
        }

        LaunchedEffect(bitmap, colorTransform, linearRgba16F) {
            if (!bitmap.isRecycled) {
                renderer.setSourceImage(bitmap, colorTransform, linearRgba16F)
                glSurfaceViewRef?.requestRender()
            }
        }

        LaunchedEffect(budget, glSurfaceViewRef) {
            glSurfaceViewRef?.queueEvent {
                renderer.updateMemoryBudget(budget)
            }
        }

        LaunchedEffect(memoryPressureEvents, glSurfaceViewRef) {
            memoryPressureEvents.collectLatest { level ->
                val tier = MemoryPressureTier.fromTrimLevel(level)
                glSurfaceViewRef?.queueEvent {
                    renderer.trimGpuCaches(tier)
                }
            }
        }

        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            glSurfaceViewRef?.let { view ->
                val curBitmap = latestBitmap.value
                if (!curBitmap.isRecycled) {
                    renderer.setSourceImage(curBitmap, latestTransform.value, latestLinear.value)
                }
                renderer.setEditGraph(
                    graph = latestGraph.value,
                    showBeforeOriginal = latestShowBefore.value,
                    applyCropWindow = latestApplyCrop.value,
                    maskOverlayNodeId = latestMaskNodeId.value,
                    maskOverlayLayerId = latestMaskLayerId.value,
                    showMaskOverlay = latestShowMaskOverlay.value
                )
                renderer.updateViewportTransform(
                    scale = latestScale.value,
                    panPixelsX = latestOffset.value.x,
                    panPixelsY = latestOffset.value.y
                )
                view.onResume()
                view.requestRender()
            }
        }

        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
            glSurfaceViewRef?.let { view ->
                view.removeCallbacks(settleRefineRunnable)
                view.onPause()
            }
        }

        DisposableEffect(renderer) {
            onDispose {
                renderer.markDisposed()
                renderer.clearPendingBitmap()
                val view = glSurfaceViewRef
                glSurfaceViewRef = null
                if (view != null) {
                    view.removeCallbacks(settleRefineRunnable)
                    view.queueEvent { renderer.releaseGlResources() }
                    view.onPause()
                } else {
                    renderer.releaseGlResources()
                }
            }
        }

        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { context ->
                GLSurfaceView(context).apply {
                    try {
                        setEGLContextClientVersion(3)
                        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
                        setEGLWindowSurfaceFactory(
                            WideGamutWindowSurfaceFactory(
                                preferDisplayP3 = preferDisplayP3,
                                onWideGamutNegotiated = { wide ->
                                    renderer.setSurfaceWideColorGamut(wide)
                                }
                            )
                        )
                        preserveEGLContextOnPause = false
                        renderer.updateMemoryBudget(budget)
                        setRenderer(renderer)
                        renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                        val curBitmap = latestBitmap.value
                        if (!curBitmap.isRecycled) {
                            renderer.setSourceImage(curBitmap, latestTransform.value, latestLinear.value)
                        }
                        renderer.setEditGraph(
                            graph = latestGraph.value,
                            showBeforeOriginal = latestShowBefore.value,
                            applyCropWindow = latestApplyCrop.value,
                            maskOverlayNodeId = latestMaskNodeId.value,
                            maskOverlayLayerId = latestMaskLayerId.value,
                            showMaskOverlay = latestShowMaskOverlay.value
                        )
                        renderer.updateViewportTransform(
                            latestScale.value,
                            latestOffset.value.x,
                            latestOffset.value.y
                        )
                        requestRender()
                        glSurfaceViewRef = this
                    } catch (_: Throwable) {
                        glSetupFailed = true
                    }
                }
            },
            update = { view ->
                if (glSurfaceViewRef !== view) {
                    glSurfaceViewRef = view
                    view.requestRender()
                }
            }
        )
    }
}

/**
 * Requests a Display P3 EGL window surface when supported by the GPU driver and display,
 * otherwise falls back cleanly to standard sRGB and notifies the renderer so working-to-display
 * matrix conversion matches SurfaceFlinger's expected buffer colorspace exactly.
 */
private class WideGamutWindowSurfaceFactory(
    private val preferDisplayP3: Boolean,
    private val onWideGamutNegotiated: (Boolean) -> Unit
) : GLSurfaceView.EGLWindowSurfaceFactory {

    override fun createWindowSurface(
        egl: EGL10,
        display: EGLDisplay,
        config: EGLConfig,
        nativeWindow: Any
    ): EGLSurface? {
        if (preferDisplayP3) {
            val extensions = egl.eglQueryString(display, EGL_EXTENSIONS).orEmpty()
            val supportsP3Passthrough = extensions.contains("EGL_EXT_gl_colorspace_display_p3_passthrough")
            if (supportsP3Passthrough) {
                val p3Attribs = intArrayOf(
                    EGL_GL_COLORSPACE_KHR,
                    EGL_GL_COLORSPACE_DISPLAY_P3_PASSTHROUGH_EXT,
                    EGL10.EGL_NONE
                )
                val p3Surface = egl.eglCreateWindowSurface(display, config, nativeWindow, p3Attribs)
                if (p3Surface != null && p3Surface != EGL10.EGL_NO_SURFACE) {
                    onWideGamutNegotiated(true)
                    return p3Surface
                }
            }
        }
        onWideGamutNegotiated(false)
        return egl.eglCreateWindowSurface(display, config, nativeWindow, null)
    }

    override fun destroySurface(egl: EGL10, display: EGLDisplay, surface: EGLSurface) {
        egl.eglDestroySurface(display, surface)
    }

    private companion object {
        const val EGL_EXTENSIONS = 0x3055
        const val EGL_GL_COLORSPACE_KHR = 0x309D
        const val EGL_GL_COLORSPACE_DISPLAY_P3_PASSTHROUGH_EXT = 0x3490
    }
}

private class GlCanvasSyncTracker {
    var lastBg: Color = Color.Unspecified
    var lastShowTelemetry: Boolean = false
    var lastInteracting: Boolean = false
    var lastGraph: EditGraph? = null
    var lastShowBefore: Boolean = false
    var lastApplyCrop: Boolean = true
    var lastMaskNodeId: EditNodeId? = null
    var lastMaskLayerId: String? = null
    var lastShowMaskOverlay: Boolean = false
    var lastScale: Float = Float.NaN
    var lastOffset: Offset = Offset.Unspecified
}
