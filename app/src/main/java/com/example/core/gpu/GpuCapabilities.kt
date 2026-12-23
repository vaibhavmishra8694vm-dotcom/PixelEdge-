package com.example.core.gpu

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import com.example.core.common.AppConstants
import com.example.core.common.DispatcherProvider
import kotlinx.coroutines.withContext

data class VulkanSupportInfo(
    val isSupported: Boolean,
    val hardwareLevel: Int,
    val versionMajor: Int,
    val versionMinor: Int
) {
    val formattedVersion: String
        get() = if (isSupported) "Vulkan $versionMajor.$versionMinor (L$hardwareLevel)" else "Not reported"
}

data class GpuCapabilityProfile(
    val glEsVersionString: String,
    val glEsMajorVersion: Int,
    val glEsMinorVersion: Int,
    val supportsGlEs32: Boolean,
    val maxTextureSize: Int,
    val supportsTextureFloat: Boolean,
    val supportsColorBufferHalfFloat: Boolean,
    val supportsColorBufferFloat: Boolean,
    val glRenderer: String,
    val glVendor: String,
    val vulkan: VulkanSupportInfo
) {
    val supports16BitPipeline: Boolean
        get() = supportsGlEs32 && (supportsColorBufferHalfFloat || supportsColorBufferFloat)
}

interface GpuContextLifecycleContract {
    val isContextActive: Boolean
    fun acquireContext(): Boolean
    fun releaseContext()
}

class GpuCapabilityDetector(
    private val context: Context,
    private val dispatchers: DispatcherProvider
) {

    suspend fun probe(): GpuCapabilityProfile = withContext(dispatchers.default) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val reqGlEsVersion = am?.deviceConfigurationInfo?.reqGlEsVersion ?: 0x00020000
        val major = (reqGlEsVersion and 0xffff0000.toInt()) ushr 16
        val minor = reqGlEsVersion and 0x0000ffff

        val eglProbe = probeEglOffscreen(major >= 3)
        val vulkanInfo = probeVulkan(context.packageManager)

        GpuCapabilityProfile(
            glEsVersionString = eglProbe.versionString.ifBlank { "OpenGL ES $major.$minor" },
            glEsMajorVersion = major,
            glEsMinorVersion = minor,
            supportsGlEs32 = major > 3 || (major == 3 && minor >= 2),
            maxTextureSize = eglProbe.maxTextureSize.takeIf { it > 0 }
                ?: AppConstants.DEFAULT_SAFE_MAX_TEXTURE_SIZE,
            supportsTextureFloat = eglProbe.supportsTextureFloat,
            supportsColorBufferHalfFloat = eglProbe.supportsHalfFloatRender,
            supportsColorBufferFloat = eglProbe.supportsFloatRender,
            glRenderer = eglProbe.renderer.ifBlank { "System GPU" },
            glVendor = eglProbe.vendor.ifBlank { "Android EGL" },
            vulkan = vulkanInfo
        )
    }

    private data class EglProbeResult(
        val versionString: String = "",
        val maxTextureSize: Int = AppConstants.DEFAULT_SAFE_MAX_TEXTURE_SIZE,
        val supportsTextureFloat: Boolean = false,
        val supportsHalfFloatRender: Boolean = false,
        val supportsFloatRender: Boolean = false,
        val renderer: String = "",
        val vendor: String = ""
    )

    private fun probeEglOffscreen(tryEs3: Boolean): EglProbeResult {
        var display: EGLDisplay? = null
        var eglContext: EGLContext? = null
        var surface: EGLSurface? = null
        return try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == null || display == EGL14.EGL_NO_DISPLAY) return EglProbeResult()

            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return EglProbeResult()

            val renderableType = if (tryEs3) 0x0040 else EGL14.EGL_OPENGL_ES2_BIT
            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, renderableType,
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
                return EglProbeResult()
            }

            val contextClientVersion = if (tryEs3) 3 else 2
            val contextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, contextClientVersion,
                EGL14.EGL_NONE
            )
            eglContext = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            if (eglContext == null || eglContext == EGL14.EGL_NO_CONTEXT) return EglProbeResult()

            val surfaceAttribs = intArrayOf(
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
            )
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfaceAttribs, 0)
            if (surface == null || surface == EGL14.EGL_NO_SURFACE) return EglProbeResult()

            if (!EGL14.eglMakeCurrent(display, surface, surface, eglContext)) return EglProbeResult()

            val maxTex = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
            val glVersion = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER).orEmpty()
            val vendor = GLES20.glGetString(GLES20.GL_VENDOR).orEmpty()

            val hasTextureFloat = extensions.contains("GL_OES_texture_float") ||
                extensions.contains("GL_OES_texture_half_float") ||
                glVersion.contains("OpenGL ES 3.")
            val hasHalfFloatRender = extensions.contains("GL_EXT_color_buffer_half_float") ||
                extensions.contains("GL_EXT_color_buffer_float")
            val hasFloatRender = extensions.contains("GL_EXT_color_buffer_float")

            EglProbeResult(
                versionString = glVersion,
                maxTextureSize = maxTex[0].takeIf { it > 0 } ?: AppConstants.DEFAULT_SAFE_MAX_TEXTURE_SIZE,
                supportsTextureFloat = hasTextureFloat,
                supportsHalfFloatRender = hasHalfFloatRender,
                supportsFloatRender = hasFloatRender,
                renderer = renderer,
                vendor = vendor
            )
        } catch (_: Throwable) {
            EglProbeResult()
        } finally {
            runCatching {
                if (display != null && display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(
                        display,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT
                    )
                    if (surface != null && surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                    if (eglContext != null && eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                    EGL14.eglTerminate(display)
                }
            }
        }
    }

    private fun probeVulkan(pm: PackageManager): VulkanSupportInfo {
        val features = runCatching { pm.systemAvailableFeatures }.getOrNull().orEmpty()
        val level = features
            .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL }
            ?.version ?: -1
        val versionRaw = features
            .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
            ?.version ?: 0

        val supported = level >= 0 && versionRaw > 0
        val major = (versionRaw ushr 22) and 0x3FF
        val minor = (versionRaw ushr 12) and 0x3FF
        return VulkanSupportInfo(
            isSupported = supported,
            hardwareLevel = level.coerceAtLeast(0),
            versionMajor = major,
            versionMinor = minor
        )
    }
}
