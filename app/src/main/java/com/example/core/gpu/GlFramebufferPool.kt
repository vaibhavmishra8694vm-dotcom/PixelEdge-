package com.example.core.gpu

import android.opengl.GLES30
import android.util.Log

enum class RenderTargetPrecision(val label: String) {
    RGBA16F_LINEAR("16-bit FP16 Linear"),
    RGBA8_FALLBACK("8-bit RGBA8 Fallback"),
    R8_MASK("8-bit R8 Mask")
}

data class GlFramebufferTarget(
    val fboId: Int,
    val textureId: Int,
    val width: Int,
    val height: Int,
    val precision: RenderTargetPrecision
) {
    val estimatedBytes: Long
        get() {
            val bytesPerPixel = when (precision) {
                RenderTargetPrecision.RGBA16F_LINEAR -> 8L
                RenderTargetPrecision.RGBA8_FALLBACK -> 4L
                RenderTargetPrecision.R8_MASK -> 1L
            }
            return width.toLong().coerceAtLeast(1L) * height.toLong().coerceAtLeast(1L) * bytesPerPixel
        }
}

/**
 * Bounded pool of GL_RGBA16F (with automatic GL_RGBA8 fallback) offscreen render targets.
 * Guarantees deterministic GPU memory caps (both entry count and VRAM byte budget) and complete handle cleanup.
 */
class GlFramebufferPool(
    private var maxCapacity: Int = 4,
    private var maxMemoryBytes: Long = 96L * 1024L * 1024L
) {
    private val pool = LinkedHashMap<String, GlFramebufferTarget>(8, 0.75f, true)

    fun updateMaxCapacity(newMax: Int) {
        maxCapacity = newMax.coerceAtLeast(1)
        trimToCapacity()
    }

    fun updateBudgets(newMaxCapacity: Int, newMaxMemoryBytes: Long) {
        maxCapacity = newMaxCapacity.coerceAtLeast(1)
        maxMemoryBytes = newMaxMemoryBytes.coerceAtLeast(4L * 1024L * 1024L)
        trimToCapacity()
    }

    fun totalPooledBytes(): Long = pool.values.sumOf { it.estimatedBytes }

    fun trimToMemoryBudget(
        targetMaxEntries: Int = maxCapacity,
        targetMaxBytes: Long = maxMemoryBytes,
        protectedKeys: Set<String> = emptySet()
    ) {
        trimInternal(
            reservedSlots = 0,
            incomingBytes = 0L,
            maxEntries = targetMaxEntries.coerceAtLeast(0),
            maxBytes = targetMaxBytes.coerceAtLeast(0L),
            protectedKeys = protectedKeys
        )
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

    fun containsTarget(target: GlFramebufferTarget): Boolean =
        pool.values.any { it.fboId == target.fboId && it.textureId == target.textureId }

    fun acquireOrCreate(
        key: String,
        width: Int,
        height: Int,
        preferHalfFloat16Bit: Boolean,
        protectedKeys: Set<String> = emptySet(),
        preferredPrecision: RenderTargetPrecision? = null
    ): GlFramebufferTarget? {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)

        val incomingPrecision = preferredPrecision ?: if (preferHalfFloat16Bit) {
            RenderTargetPrecision.RGBA16F_LINEAR
        } else {
            RenderTargetPrecision.RGBA8_FALLBACK
        }
        val existing = pool[key]
        if (existing != null &&
            existing.width == safeW &&
            existing.height == safeH &&
            (preferredPrecision == null || existing.precision == incomingPrecision || existing.precision == RenderTargetPrecision.RGBA8_FALLBACK)
        ) {
            return existing
        }
        if (existing != null) {
            pool.remove(key)
            deleteTarget(existing)
        }

        val bpp = when (incomingPrecision) {
            RenderTargetPrecision.RGBA16F_LINEAR -> 8L
            RenderTargetPrecision.RGBA8_FALLBACK -> 4L
            RenderTargetPrecision.R8_MASK -> 1L
        }
        val incomingBytes = safeW.toLong() * safeH.toLong() * bpp

        val recycled = trimToCapacity(
            reserveSlot = true,
            incomingBytes = incomingBytes,
            protectedKeys = protectedKeys,
            recycleWidth = safeW,
            recycleHeight = safeH,
            recyclePrecision = incomingPrecision
        )

        val created = recycled ?: when (incomingPrecision) {
            RenderTargetPrecision.R8_MASK ->
                createTarget(safeW, safeH, RenderTargetPrecision.R8_MASK)
                    ?: createTarget(safeW, safeH, RenderTargetPrecision.RGBA8_FALLBACK)
            RenderTargetPrecision.RGBA16F_LINEAR ->
                createTarget(safeW, safeH, RenderTargetPrecision.RGBA16F_LINEAR)
                    ?: createTarget(safeW, safeH, RenderTargetPrecision.RGBA8_FALLBACK)
            RenderTargetPrecision.RGBA8_FALLBACK ->
                createTarget(safeW, safeH, RenderTargetPrecision.RGBA8_FALLBACK)
        }

        if (created != null) {
            pool[key] = created
        }
        return created
    }

    /**
     * Forgets all pooled framebuffer and texture handles after EGL context loss without calling
     * `glDeleteFramebuffers` or `glDeleteTextures`, because stale numeric IDs can collide with
     * newly created objects in the recreated context.
     */
    fun invalidateAll() {
        pool.clear()
    }

    fun releaseAll() {
        val snapshot = pool.values.toList()
        pool.clear()
        snapshot.forEach { deleteTarget(it) }
    }

    internal fun seedForTest(key: String, target: GlFramebufferTarget) {
        pool[key] = target
    }

    fun activeCount(): Int = pool.size

    private fun trimToCapacity(
        reserveSlot: Boolean = false,
        incomingBytes: Long = 0L,
        protectedKeys: Set<String> = emptySet(),
        recycleWidth: Int = -1,
        recycleHeight: Int = -1,
        recyclePrecision: RenderTargetPrecision? = null
    ): GlFramebufferTarget? = trimInternal(
        reservedSlots = if (reserveSlot) 1 else 0,
        incomingBytes = incomingBytes,
        maxEntries = maxCapacity,
        maxBytes = maxMemoryBytes,
        protectedKeys = protectedKeys,
        recycleWidth = recycleWidth,
        recycleHeight = recycleHeight,
        recyclePrecision = recyclePrecision
    )

    private fun trimInternal(
        reservedSlots: Int,
        incomingBytes: Long,
        maxEntries: Int,
        maxBytes: Long,
        protectedKeys: Set<String>,
        recycleWidth: Int = -1,
        recycleHeight: Int = -1,
        recyclePrecision: RenderTargetPrecision? = null
    ): GlFramebufferTarget? {
        if (pool.isEmpty()) return null
        val footprints = pool.entries.map { (k, v) ->
            CachedGpuResourceFootprint(key = k, estimatedBytes = v.estimatedBytes)
        }
        val evictKeys = TilePyramidScheduler.selectKeysToEvict(
            lruEntriesOldestFirst = footprints,
            reservedSlots = reservedSlots,
            incomingBytes = incomingBytes,
            maxEntries = maxEntries,
            maxBytes = maxBytes,
            protectedKeys = protectedKeys
        )
        var recycled: GlFramebufferTarget? = null
        for (evictKey in evictKeys) {
            val evicted = pool.remove(evictKey) ?: continue
            if (recycled == null &&
                recyclePrecision != null &&
                evicted.width == recycleWidth &&
                evicted.height == recycleHeight &&
                evicted.precision == recyclePrecision
            ) {
                recycled = evicted
            } else {
                deleteTarget(evicted)
            }
        }
        return recycled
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

        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val internalFormat = when (precision) {
            RenderTargetPrecision.RGBA16F_LINEAR -> GLES30.GL_RGBA16F
            RenderTargetPrecision.RGBA8_FALLBACK -> GLES30.GL_RGBA8
            RenderTargetPrecision.R8_MASK -> GLES30.GL_R8
        }
        val uploadFormat = when (precision) {
            RenderTargetPrecision.R8_MASK -> GLES30.GL_RED
            else -> GLES30.GL_RGBA
        }
        val pixelType = when (precision) {
            RenderTargetPrecision.RGBA16F_LINEAR -> GLES30.GL_HALF_FLOAT
            else -> GLES30.GL_UNSIGNED_BYTE
        }

        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            internalFormat,
            width,
            height,
            0,
            uploadFormat,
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
