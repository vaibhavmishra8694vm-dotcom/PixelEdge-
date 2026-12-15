package com.example.core.gpu

import android.opengl.GLES30
import android.util.Log

enum class RenderTargetPrecision(val label: String) {
    RGBA16F_LINEAR("16-bit FP16 Linear"),
    RGBA8_FALLBACK("8-bit RGBA8 Fallback")
}

data class GlFramebufferTarget(
    val fboId: Int,
    val textureId: Int,
    val width: Int,
    val height: Int,
    val precision: RenderTargetPrecision
)

/**
 * Bounded pool of GL_RGBA16F (with automatic GL_RGBA8 fallback) offscreen render targets.
 * Guarantees deterministic GPU memory caps and complete handle cleanup.
 */
class GlFramebufferPool(
    private var maxCapacity: Int = 4
) {
    private val pool = LinkedHashMap<String, GlFramebufferTarget>(8, 0.75f, true)

    fun updateMaxCapacity(newMax: Int) {
        maxCapacity = newMax.coerceAtLeast(1)
        trimToCapacity()
    }

    fun peekValid(key: String, width: Int, height: Int): GlFramebufferTarget? {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        val existing = pool[key]
        return if (existing != null && existing.width == safeW && existing.height == safeH) {
            existing
        } else {
            null
        }
    }

    fun acquireOrCreate(
        key: String,
        width: Int,
        height: Int,
        preferHalfFloat16Bit: Boolean,
        protectedKeys: Set<String> = emptySet()
    ): GlFramebufferTarget? {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)

        val existing = pool[key]
        if (existing != null && existing.width == safeW && existing.height == safeH) {
            return existing
        }
        if (existing != null) {
            pool.remove(key)
            deleteTarget(existing)
        }

        trimToCapacity(reserveSlot = true, protectedKeys = protectedKeys)

        val created = if (preferHalfFloat16Bit) {
            createTarget(safeW, safeH, RenderTargetPrecision.RGBA16F_LINEAR)
                ?: createTarget(safeW, safeH, RenderTargetPrecision.RGBA8_FALLBACK)
        } else {
            createTarget(safeW, safeH, RenderTargetPrecision.RGBA8_FALLBACK)
        }

        if (created != null) {
            pool[key] = created
        }
        return created
    }

    fun releaseAll() {
        val snapshot = pool.values.toList()
        pool.clear()
        snapshot.forEach { deleteTarget(it) }
    }

    fun activeCount(): Int = pool.size

    private fun trimToCapacity(
        reserveSlot: Boolean = false,
        protectedKeys: Set<String> = emptySet()
    ) {
        val targetMax = if (reserveSlot) (maxCapacity - 1).coerceAtLeast(0) else maxCapacity
        val iterator = pool.entries.iterator()
        while (pool.size > targetMax && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key in protectedKeys) continue
            iterator.remove()
            deleteTarget(entry.value)
        }
    }

    private fun createTarget(
        width: Int,
        height: Int,
        precision: RenderTargetPrecision
    ): GlFramebufferTarget? {
        val texIds = IntArray(1)
        val fboIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        GLES30.glGenFramebuffers(1, fboIds, 0)

        val texId = texIds[0]
        val fboId = fboIds[0]
        if (texId == 0 || fboId == 0) {
            if (texId != 0) GLES30.glDeleteTextures(1, texIds, 0)
            if (fboId != 0) GLES30.glDeleteFramebuffers(1, fboIds, 0)
            return null
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val internalFormat = if (precision == RenderTargetPrecision.RGBA16F_LINEAR) {
            GLES30.GL_RGBA16F
        } else {
            GLES30.GL_RGBA8
        }
        val pixelType = if (precision == RenderTargetPrecision.RGBA16F_LINEAR) {
            GLES30.GL_HALF_FLOAT
        } else {
            GLES30.GL_UNSIGNED_BYTE
        }

        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            internalFormat,
            width,
            height,
            0,
            GLES30.GL_RGBA,
            pixelType,
            null
        )

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            texId,
            0
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.w(TAG, "FBO incomplete for $precision (${width}x$height), status=0x${status.toString(16)}")
            GLES30.glDeleteFramebuffers(1, fboIds, 0)
            GLES30.glDeleteTextures(1, texIds, 0)
            return null
        }

        return GlFramebufferTarget(
            fboId = fboId,
            textureId = texId,
            width = width,
            height = height,
            precision = precision
        )
    }

    private fun deleteTarget(target: GlFramebufferTarget) {
        GLES30.glDeleteFramebuffers(1, intArrayOf(target.fboId), 0)
        GLES30.glDeleteTextures(1, intArrayOf(target.textureId), 0)
    }

    private companion object {
        const val TAG = "PixelEdgeFBO"
    }
}
