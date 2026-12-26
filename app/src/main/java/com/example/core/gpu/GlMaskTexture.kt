package com.example.core.gpu

import android.opengl.GLES30
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.SelectionMaskEngine
import com.example.core.imaging.SubjectSegmentationEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Bounded LRU GPU texture cache for anti-aliased freehand brush/eraser and smart segmentation
 * mask layers (`GL_R16F` when half-float linear filtering is supported, falling back cleanly to `GL_RGBA8`).
 * Also owns a persistent 1x1 white fallback texture so mask samplers are always safely bound, and
 * reuses scratch upload buffers to avoid per-stroke / per-tile native allocation churn.
 */
internal class GlMaskTextureCache(
    private var maxEntries: Int = 6
) {
    private data class BrushTexEntry(
        val textureId: Int,
        val width: Int,
        val height: Int
    )

    private var fallbackWhiteTexId: Int = 0
    private var scratchFloatBuffer: FloatBuffer? = null
    private var scratchByteBuffer: ByteBuffer? = null
    private var scratchRgbaBytes: ByteArray? = null

    private val lru = object : LinkedHashMap<Long, BrushTexEntry>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, BrushTexEntry>?): Boolean {
            if (size > maxEntries && eldest != null) {
                if (eldest.value.textureId != 0) {
                    GLES30.glDeleteTextures(1, intArrayOf(eldest.value.textureId), 0)
                }
                return true
            }
            return false
        }
    }

    fun updateMaxEntries(newMax: Int) {
        maxEntries = newMax.coerceAtLeast(1)
        trimToMaxEntries(maxEntries)
    }

    fun trimToMaxEntries(targetMax: Int, clearScratch: Boolean = false) {
        val safeMax = targetMax.coerceAtLeast(0)
        val iterator = lru.entries.iterator()
        while (lru.size > safeMax && iterator.hasNext()) {
            val eldest = iterator.next()
            if (eldest.value.textureId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(eldest.value.textureId), 0)
            }
            iterator.remove()
        }
        if (clearScratch) {
            releaseScratchBuffers()
        }
    }

    fun releaseScratchBuffers() {
        scratchFloatBuffer = null
        scratchByteBuffer = null
        scratchRgbaBytes = null
    }

    fun getFallbackWhiteTextureId(): Int {
        if (fallbackWhiteTexId == 0 || !GLES30.glIsTexture(fallbackWhiteTexId)) {
            fallbackWhiteTexId = 0
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            fallbackWhiteTexId = ids[0]
            if (fallbackWhiteTexId == 0) return 0
            // Upload on a dedicated scratch texture unit so active sampler units 0..2 are untouched.
            GLES30.glActiveTexture(SCRATCH_UPLOAD_UNIT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fallbackWhiteTexId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            val white = acquireByteBuffer(4).apply {
                clear()
                put(0xFF.toByte())
                put(0xFF.toByte())
                put(0xFF.toByte())
                put(0xFF.toByte())
                flip()
            }
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 1, 1, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, white
            )
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        return fallbackWhiteTexId
    }

    fun acquireBrushTexture(
        strokes: List<MaskBrushStroke>,
        width: Int,
        height: Int,
        fullImageAspect: Float,
        preferHalfFloat: Boolean,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): Int {
        val w = width.coerceIn(32, 1024)
        val h = height.coerceIn(32, 1024)
        val key = computeKey(strokes, w, h, fullImageAspect, uvLeft, uvTop, uvWidth, uvHeight)
        lru[key]?.let { entry ->
            if (entry.textureId != 0 && GLES30.glIsTexture(entry.textureId)) {
                return entry.textureId
            }
            lru.remove(key)
        }

        val alphaFloats = MaskEngine.rasterizeBrushLayer(
            strokes = strokes,
            width = w,
            height = h,
            fullImageAspect = fullImageAspect,
            uvLeft = uvLeft,
            uvTop = uvTop,
            uvWidth = uvWidth,
            uvHeight = uvHeight
        )

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val texId = ids[0]
        if (texId == 0) return getFallbackWhiteTextureId()
        GLES30.glActiveTexture(SCRATCH_UPLOAD_UNIT)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        val uploadedHalfFloat = preferHalfFloat && tryUploadR16F(alphaFloats, w, h)
        if (!uploadedHalfFloat) {
            uploadAsRgba8(alphaFloats, w, h)
        }
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        lru[key] = BrushTexEntry(texId, w, h)
        return texId
    }

    fun acquireSubjectMaskTexture(
        component: MaskComponent.SubjectSegmentation,
        width: Int,
        height: Int,
        preferHalfFloat: Boolean,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): Int {
        val clean = component.sanitized()
        val w = width.coerceIn(32, 512)
        val h = height.coerceIn(32, 512)
        val key = computeSubjectKey(clean, w, h, uvLeft, uvTop, uvWidth, uvHeight)
        lru[key]?.let { entry ->
            if (entry.textureId != 0 && GLES30.glIsTexture(entry.textureId)) {
                return entry.textureId
            }
            lru.remove(key)
        }

        val sourceGrid = clean.decodedAlphaOrFallback()
        val alphaFloats = SubjectSegmentationEngine.sampleTileAlphaGrid(
            alphaGrid = sourceGrid,
            gridWidth = clean.maskWidth,
            gridHeight = clean.maskHeight,
            targetWidth = w,
            targetHeight = h,
            uvLeft = uvLeft,
            uvTop = uvTop,
            uvWidth = uvWidth,
            uvHeight = uvHeight
        )

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val texId = ids[0]
        if (texId == 0) return getFallbackWhiteTextureId()
        GLES30.glActiveTexture(SCRATCH_UPLOAD_UNIT)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        val uploadedHalfFloat = preferHalfFloat && tryUploadR16F(alphaFloats, w, h)
        if (!uploadedHalfFloat) {
            uploadAsRgba8(alphaFloats, w, h)
        }
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        lru[key] = BrushTexEntry(texId, w, h)
        return texId
    }

    fun acquireLassoMaskTexture(
        component: MaskComponent.Lasso,
        width: Int,
        height: Int,
        fullImageAspect: Float,
        preferHalfFloat: Boolean,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): Int {
        val clean = component.sanitized()
        if (clean.points.size < SelectionMaskEngine.MIN_LASSO_POINTS) return getFallbackWhiteTextureId()
        val w = width.coerceIn(32, 1024)
        val h = height.coerceIn(32, 1024)
        var key = MaskEngine.computeLassoFingerprint(clean)
        key = key * 31L + w.toLong()
        key = key * 31L + h.toLong()
        key = key * 31L + fullImageAspect.toBits().toLong()
        key = key * 31L + uvLeft.toBits().toLong()
        key = key * 31L + uvTop.toBits().toLong()
        key = key * 31L + uvWidth.toBits().toLong()
        key = key * 31L + uvHeight.toBits().toLong()
        lru[key]?.let { entry ->
            if (entry.textureId != 0 && GLES30.glIsTexture(entry.textureId)) return entry.textureId
            lru.remove(key)
        }
        val alpha = SelectionMaskEngine.rasterizeLassoMask(
            comp = clean,
            width = w,
            height = h,
            fullImageAspect = fullImageAspect,
            uvLeft = uvLeft,
            uvTop = uvTop,
            uvWidth = uvWidth,
            uvHeight = uvHeight
        )
        return uploadAndCacheAlpha(key, alpha, w, h, preferHalfFloat)
    }

    fun acquireShapeMaskTexture(
        component: MaskComponent.Shape,
        width: Int,
        height: Int,
        fullImageAspect: Float,
        preferHalfFloat: Boolean,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): Int {
        val clean = component.sanitized()
        val w = width.coerceIn(32, 1024)
        val h = height.coerceIn(32, 1024)
        var key = MaskEngine.computeShapeFingerprint(clean)
        key = key * 31L + w.toLong()
        key = key * 31L + h.toLong()
        key = key * 31L + fullImageAspect.toBits().toLong()
        key = key * 31L + uvLeft.toBits().toLong()
        key = key * 31L + uvTop.toBits().toLong()
        key = key * 31L + uvWidth.toBits().toLong()
        key = key * 31L + uvHeight.toBits().toLong()
        lru[key]?.let { entry ->
            if (entry.textureId != 0 && GLES30.glIsTexture(entry.textureId)) return entry.textureId
            lru.remove(key)
        }
        val alpha = SelectionMaskEngine.rasterizeShapeMask(
            comp = clean,
            width = w,
            height = h,
            fullImageAspect = fullImageAspect,
            uvLeft = uvLeft,
            uvTop = uvTop,
            uvWidth = uvWidth,
            uvHeight = uvHeight
        )
        return uploadAndCacheAlpha(key, alpha, w, h, preferHalfFloat)
    }

    fun acquireMagicWandMaskTexture(
        component: MaskComponent.MagicWand,
        width: Int,
        height: Int,
        preferHalfFloat: Boolean,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): Int {
        val clean = component.sanitized()
        val sourceGrid = clean.decodedAlphaOrNull() ?: return getFallbackWhiteTextureId()
        val w = width.coerceIn(32, 512)
        val h = height.coerceIn(32, 512)
        var key = 0x57414E444D41534BL
        key = key * 31L + clean.alphaB64.hashCode().toLong()
        key = key * 31L + clean.maskWidth.toLong()
        key = key * 31L + clean.maskHeight.toLong()
        key = key * 31L + w.toLong()
        key = key * 31L + h.toLong()
        key = key * 31L + uvLeft.toBits().toLong()
        key = key * 31L + uvTop.toBits().toLong()
        key = key * 31L + uvWidth.toBits().toLong()
        key = key * 31L + uvHeight.toBits().toLong()
        lru[key]?.let { entry ->
            if (entry.textureId != 0 && GLES30.glIsTexture(entry.textureId)) return entry.textureId
            lru.remove(key)
        }
        val alpha = SubjectSegmentationEngine.sampleTileAlphaGrid(
            alphaGrid = sourceGrid,
            gridWidth = clean.maskWidth,
            gridHeight = clean.maskHeight,
            targetWidth = w,
            targetHeight = h,
            uvLeft = uvLeft,
            uvTop = uvTop,
            uvWidth = uvWidth,
            uvHeight = uvHeight
        )
        return uploadAndCacheAlpha(key, alpha, w, h, preferHalfFloat)
    }

    private fun uploadAndCacheAlpha(
        key: Long,
        alphaFloats: FloatArray,
        w: Int,
        h: Int,
        preferHalfFloat: Boolean
    ): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val texId = ids[0]
        if (texId == 0) return getFallbackWhiteTextureId()
        GLES30.glActiveTexture(SCRATCH_UPLOAD_UNIT)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        val uploadedHalfFloat = preferHalfFloat && tryUploadR16F(alphaFloats, w, h)
        if (!uploadedHalfFloat) {
            uploadAsRgba8(alphaFloats, w, h)
        }
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        lru[key] = BrushTexEntry(texId, w, h)
        return texId
    }

    /**
     * Forgets all cached mask texture handles and the fallback white texture ID after EGL context
     * loss without calling `glDeleteTextures`. (`LinkedHashMap.clear()` does not invoke
     * `removeEldestEntry`, so no GL delete calls occur.)
     */
    fun invalidateAll() {
        lru.clear()
        fallbackWhiteTexId = 0
        releaseScratchBuffers()
    }

    fun releaseAll() {
        for (entry in lru.values) {
            if (entry.textureId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(entry.textureId), 0)
            }
        }
        lru.clear()
        if (fallbackWhiteTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(fallbackWhiteTexId), 0)
            fallbackWhiteTexId = 0
        }
        releaseScratchBuffers()
    }

    private fun tryUploadR16F(floats: FloatArray, width: Int, height: Int): Boolean {
        val fb = acquireFloatBuffer(floats.size).apply {
            clear()
            put(floats)
            flip()
        }
        while (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
            // drain stale GL errors before probing GL_R16F upload
        }
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_R16F,
            width,
            height,
            0,
            GLES30.GL_RED,
            GLES30.GL_FLOAT,
            fb
        )
        return GLES30.glGetError() == GLES30.GL_NO_ERROR
    }

    private fun uploadAsRgba8(floats: FloatArray, width: Int, height: Int) {
        val requiredBytes = floats.size * 4
        val bytes = acquireByteArray(requiredBytes)
        for (i in floats.indices) {
            val v = floats[i]
            val b = if (v.isFinite()) ((v.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)).toByte() else 0
            val o = i * 4
            bytes[o] = b
            bytes[o + 1] = b
            bytes[o + 2] = b
            bytes[o + 3] = 0xFF.toByte()
        }
        val bb = acquireByteBuffer(requiredBytes).apply {
            clear()
            put(bytes, 0, requiredBytes)
            flip()
        }
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA8,
            width,
            height,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            bb
        )
    }

    private fun acquireFloatBuffer(floatCount: Int): FloatBuffer {
        val existing = scratchFloatBuffer
        if (existing != null && existing.capacity() >= floatCount) {
            return existing
        }
        return ByteBuffer.allocateDirect(floatCount * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .also { scratchFloatBuffer = it }
    }

    private fun acquireByteBuffer(byteCount: Int): ByteBuffer {
        val existing = scratchByteBuffer
        if (existing != null && existing.capacity() >= byteCount) {
            return existing
        }
        return ByteBuffer.allocateDirect(byteCount)
            .order(ByteOrder.nativeOrder())
            .also { scratchByteBuffer = it }
    }

    private fun acquireByteArray(size: Int): ByteArray {
        val existing = scratchRgbaBytes
        if (existing != null && existing.size >= size) {
            return existing
        }
        return ByteArray(size).also { scratchRgbaBytes = it }
    }

    private fun computeKey(
        strokes: List<MaskBrushStroke>,
        width: Int,
        height: Int,
        aspect: Float,
        uvLeft: Float,
        uvTop: Float,
        uvWidth: Float,
        uvHeight: Float
    ): Long {
        var h = MaskEngine.computeBrushLayerFingerprint(strokes)
        h = h * 31L + width.toLong()
        h = h * 31L + height.toLong()
        h = h * 31L + aspect.toBits().toLong()
        h = h * 31L + uvLeft.toBits().toLong()
        h = h * 31L + uvTop.toBits().toLong()
        h = h * 31L + uvWidth.toBits().toLong()
        h = h * 31L + uvHeight.toBits().toLong()
        return h
    }

    private fun computeSubjectKey(
        comp: MaskComponent.SubjectSegmentation,
        width: Int,
        height: Int,
        uvLeft: Float,
        uvTop: Float,
        uvWidth: Float,
        uvHeight: Float
    ): Long {
        var h = 0x5355424A4D41534BL
        h = h * 31L + comp.alphaB64.hashCode().toLong()
        h = h * 31L + comp.maskWidth.toLong()
        h = h * 31L + comp.maskHeight.toLong()
        h = h * 31L + width.toLong()
        h = h * 31L + height.toLong()
        h = h * 31L + uvLeft.toBits().toLong()
        h = h * 31L + uvTop.toBits().toLong()
        h = h * 31L + uvWidth.toBits().toLong()
        h = h * 31L + uvHeight.toBits().toLong()
        return h
    }

    private companion object {
        const val SCRATCH_UPLOAD_UNIT = GLES30.GL_TEXTURE3
    }
}
