package com.example.core.gpu

import android.opengl.GLES30
import com.example.core.imaging.ToneCurveEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder

import java.nio.FloatBuffer

/**
 * Reusable 256x1 GPU LUT texture (`GL_RGBA16F` when half-float linear filtering is supported,
 * with automatic `GL_RGBA8` fallback) storing Master + R/G/B Spline Curve and Levels transfers.
 * Reuses pre-allocated direct scratch buffers to eliminate per-gesture native allocation churn.
 */
internal class GlCurveLutTexture {

    private var textureId: Int = 0
    private var lastFingerprint: Long = Long.MIN_VALUE
    private var uploadedHalfFloat: Boolean = false

    private var scratchFloatBuffer: FloatBuffer? = null
    private var scratchByteBuffer: ByteBuffer? = null
    private var scratchBytes: ByteArray? = null

    fun bindAndSync(payload: CurveLutPayload?, preferHalfFloat: Boolean, textureUnit: Int): Int {
        // Always select the target texture unit FIRST so creating/uploading the 256x1 identity
        // gradient never overwrites GL_TEXTURE0 (uInputTex / uSceneTex).
        GLES30.glActiveTexture(textureUnit)

        if (textureId == 0 || !GLES30.glIsTexture(textureId)) {
            textureId = 0
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            textureId = ids[0]
            if (textureId == 0) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                return 0
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            uploadBytes(IDENTITY_LUT_BYTES)
            uploadedHalfFloat = false
            lastFingerprint = Long.MIN_VALUE
        } else {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        }

        if (payload != null && payload.fingerprint != lastFingerprint) {
            if (preferHalfFloat) {
                if (!tryUploadFloat16(payload.rgba256)) {
                    uploadFloatAsRgba8(payload.rgba256)
                    uploadedHalfFloat = false
                } else {
                    uploadedHalfFloat = true
                }
            } else {
                uploadFloatAsRgba8(payload.rgba256)
                uploadedHalfFloat = false
            }
            lastFingerprint = payload.fingerprint
        }
        return textureId
    }

    /**
     * Forgets the cached LUT texture ID and fingerprint after EGL context loss without calling
     * `glDeleteTextures`.
     */
    fun invalidate() {
        textureId = 0
        lastFingerprint = Long.MIN_VALUE
        uploadedHalfFloat = false
        scratchFloatBuffer = null
        scratchByteBuffer = null
        scratchBytes = null
    }

    internal val currentTextureIdForTest: Int
        get() = textureId

    internal val lastFingerprintForTest: Long
        get() = lastFingerprint

    fun release() {
        if (textureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
        lastFingerprint = Long.MIN_VALUE
        uploadedHalfFloat = false
        scratchFloatBuffer = null
        scratchByteBuffer = null
        scratchBytes = null
    }

    private fun tryUploadFloat16(rgba256: FloatArray): Boolean {
        val fb = acquireFloatBuffer(rgba256.size).apply {
            clear()
            put(rgba256)
            flip()
        }
        while (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
            // drain stale errors before probing half-float LUT upload
        }
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA16F,
            ToneCurveEngine.LUT_SIZE,
            1,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_FLOAT,
            fb
        )
        return GLES30.glGetError() == GLES30.GL_NO_ERROR
    }

    private fun uploadFloatAsRgba8(rgba256: FloatArray) {
        val bytes = acquireByteArray(rgba256.size)
        for (i in rgba256.indices) {
            val v = rgba256[i]
            val clamped = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
            bytes[i] = ((clamped * 255f + 0.5f).toInt().coerceIn(0, 255)).toByte()
        }
        uploadBytes(bytes)
    }

    private fun uploadBytes(bytes: ByteArray) {
        val bb = acquireByteBuffer(bytes.size).apply {
            clear()
            put(bytes)
            flip()
        }
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA8,
            ToneCurveEngine.LUT_SIZE,
            1,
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
        val existing = scratchBytes
        if (existing != null && existing.size >= size) {
            return existing
        }
        return ByteArray(size).also { scratchBytes = it }
    }

    private companion object {
        val IDENTITY_LUT_BYTES: ByteArray = ByteArray(ToneCurveEngine.LUT_SIZE * 4).apply {
            for (i in 0 until ToneCurveEngine.LUT_SIZE) {
                val b = i.toByte()
                val base = i * 4
                this[base] = b
                this[base + 1] = b
                this[base + 2] = b
                this[base + 3] = b
            }
        }
    }
}
