package com.example.core.gpu

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reusable single-entry GPU texture cache for secondary Double Exposure photos.
 * Uploads at most one active overlay bitmap with mipmaps (`GL_LINEAR_MIPMAP_LINEAR`) on
 * `GL_TEXTURE3`, and gracefully falls back to a 1x1 white placeholder texture when the
 * overlay asset is absent or missing on disk.
 */
internal class GlOverlayTexture {

    private var textureId: Int = 0
    private var fallbackTextureId: Int = 0
    private var cachedAssetId: String? = null
    private var missingAssetId: String? = null
    private var scratchByteBuffer: ByteBuffer? = null

    /**
     * Binds the overlay texture for [assetId] on [textureUnit].
     * Returns `true` if a real overlay bitmap is bound (`uHasOverlayTex = 1`),
     * or `false` if the fallback texture is bound (`uHasOverlayTex = 0`).
     */
    fun bindAndSync(
        assetId: String?,
        textureUnit: Int,
        bitmapProvider: ((String) -> Bitmap?)?
    ): Boolean {
        GLES30.glActiveTexture(textureUnit)
        val cleanId = assetId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanId == null || bitmapProvider == null) {
            bindFallback()
            return false
        }

        if (cleanId == cachedAssetId && textureId != 0) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            return true
        }

        if (cleanId == missingAssetId) {
            bindFallback()
            return false
        }

        val bitmap = runCatching { bitmapProvider(cleanId) }.getOrNull()
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            missingAssetId = cleanId
            bindFallback()
            return false
        }

        var tempCopy: Bitmap? = null
        return try {
            val uploadBmp = if (bitmap.config == Bitmap.Config.ARGB_8888) {
                bitmap
            } else {
                val converted = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                tempCopy = converted
                converted
            }
            if (uploadBmp == null || uploadBmp.isRecycled) {
                missingAssetId = cleanId
                bindFallback()
                return false
            }

            if (textureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                textureId = ids[0]
            }
            if (textureId == 0) {
                bindFallback()
                return false
            }

            val needsPremultiply = uploadBmp.hasAlpha() && !uploadBmp.isPremultiplied
            val premulBuffer = if (needsPremultiply) {
                val rgba = ByteArray(uploadBmp.byteCount)
                uploadBmp.copyPixelsToBuffer(ByteBuffer.wrap(rgba))
                premultiplyRgbaInPlace(rgba)
                ByteBuffer.allocateDirect(rgba.size).order(ByteOrder.nativeOrder()).apply {
                    put(rgba)
                    flip()
                }
            } else {
                null
            }
            fun uploadOverlayLevel0() {
                if (premulBuffer != null) {
                    premulBuffer.position(0)
                    GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
                    GLES30.glTexImage2D(
                        GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, uploadBmp.width, uploadBmp.height, 0,
                        GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, premulBuffer
                    )
                } else {
                    GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, uploadBmp, 0)
                }
            }

            while (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
                // drain stale GL errors
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            uploadOverlayLevel0()
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

            if (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
                // Fallback without mipmaps if driver rejects NPOT mipmap generation
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                uploadOverlayLevel0()
            }
            cachedAssetId = cleanId
            missingAssetId = null
            true
        } catch (_: Throwable) {
            missingAssetId = cleanId
            bindFallback()
            false
        } finally {
            if (tempCopy != null && !tempCopy.isRecycled) {
                tempCopy.recycle()
            }
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    /**
     * Uploads a non-premultiplied 4-channel RGBA mask texture on [textureUnit] without
     * Android `GLUtils` alpha premultiplication so all 4 mask channels stay independent.
     */
    fun bindAndSyncRgbaBytes(
        cacheKey: String?,
        width: Int,
        height: Int,
        textureUnit: Int,
        rgbaBytesProvider: () -> ByteArray?
    ): Boolean {
        GLES30.glActiveTexture(textureUnit)
        val cleanId = cacheKey?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanId == null || width <= 0 || height <= 0) {
            bindFallback()
            return false
        }
        if (cleanId == cachedAssetId && textureId != 0) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            return true
        }
        if (cleanId == missingAssetId) {
            bindFallback()
            return false
        }
        val bytes = runCatching { rgbaBytesProvider() }.getOrNull()
        val expected = width * height * 4
        if (bytes == null || bytes.size != expected) {
            missingAssetId = cleanId
            bindFallback()
            return false
        }
        return try {
            if (textureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                textureId = ids[0]
            }
            if (textureId == 0) {
                bindFallback()
                return false
            }
            val buf = acquireScratchByteBuffer(expected).apply {
                clear()
                put(bytes)
                flip()
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            try {
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
                )
            } finally {
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            }
            cachedAssetId = cleanId
            missingAssetId = null
            true
        } catch (_: Throwable) {
            missingAssetId = cleanId
            bindFallback()
            false
        }
    }

    private fun acquireScratchByteBuffer(minCapacity: Int): ByteBuffer {
        val existing = scratchByteBuffer
        if (existing != null && existing.capacity() >= minCapacity) {
            return existing
        }
        return ByteBuffer.allocateDirect(minCapacity).order(ByteOrder.nativeOrder()).also {
            scratchByteBuffer = it
        }
    }

    fun clearMissingCache() {
        missingAssetId = null
    }

    /**
     * Forgets cached overlay and fallback texture IDs after EGL context loss without calling
     * `glDeleteTextures`.
     */
    fun invalidate() {
        textureId = 0
        fallbackTextureId = 0
        cachedAssetId = null
        missingAssetId = null
        scratchByteBuffer = null
    }

    internal val currentTextureIdForTest: Int
        get() = textureId

    internal val currentFallbackTextureIdForTest: Int
        get() = fallbackTextureId

    fun release() {
        if (textureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
        if (fallbackTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(fallbackTextureId), 0)
            fallbackTextureId = 0
        }
        cachedAssetId = null
        missingAssetId = null
        scratchByteBuffer = null
    }

    private fun bindFallback() {
        if (fallbackTextureId == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            fallbackTextureId = ids[0]
            if (fallbackTextureId == 0) return
            val white = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).apply {
                put(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
                flip()
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fallbackTextureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, white
            )
        } else {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fallbackTextureId)
        }
    }

    internal companion object {
        /**
         * Premultiplies straight RGBA8888 bytes in-place so uploaded overlay textures share a
         * single premultiplied contract with Android `GLUtils.texImage2D` and mipmap filtering.
         */
        internal fun premultiplyRgbaInPlace(rgba: ByteArray) {
            var i = 0
            while (i + 3 < rgba.size) {
                val a = rgba[i + 3].toInt() and 0xFF
                if (a == 0) {
                    rgba[i] = 0
                    rgba[i + 1] = 0
                    rgba[i + 2] = 0
                } else if (a < 255) {
                    rgba[i] = (((rgba[i].toInt() and 0xFF) * a + 127) / 255).toByte()
                    rgba[i + 1] = (((rgba[i + 1].toInt() and 0xFF) * a + 127) / 255).toByte()
                    rgba[i + 2] = (((rgba[i + 2].toInt() and 0xFF) * a + 127) / 255).toByte()
                }
                i += 4
            }
        }
    }
}
