package com.example.core.gpu

import android.opengl.GLES30
import android.util.Log

/**
 * Clean OpenGL ES 3.x shader compilation, linking, uniform caching, and teardown helper.
 */
class GlShaderProgram private constructor(
    val programId: Int,
    private val label: String
) {
    private val uniformLocations = HashMap<String, Int>(16)
    private var released = false

    fun use() {
        check(!released) { "GlShaderProgram($label) already released." }
        GLES30.glUseProgram(programId)
    }

    fun getUniformLocation(name: String): Int {
        if (released) return -1
        return uniformLocations.getOrPut(name) {
            GLES30.glGetUniformLocation(programId, name)
        }
    }

    fun setInt(name: String, value: Int) {
        val loc = getUniformLocation(name)
        if (loc >= 0) GLES30.glUniform1i(loc, value)
    }

    fun setFloat(name: String, value: Float) {
        val loc = getUniformLocation(name)
        if (loc >= 0) GLES30.glUniform1f(loc, value)
    }

    fun setVec2(name: String, x: Float, y: Float) {
        val loc = getUniformLocation(name)
        if (loc >= 0) GLES30.glUniform2f(loc, x, y)
    }

    fun setVec4(name: String, x: Float, y: Float, z: Float, w: Float) {
        val loc = getUniformLocation(name)
        if (loc >= 0) GLES30.glUniform4f(loc, x, y, z, w)
    }

    fun setIntArray(name: String, values: IntArray, count: Int) {
        if (count <= 0) return
        val loc = getUniformLocation(name)
        if (loc >= 0) GLES30.glUniform1iv(loc, count, values, 0)
    }

    fun setFloatArray(name: String, values: FloatArray, count: Int) {
        if (count <= 0) return
        val loc = getUniformLocation(name)
        if (loc >= 0) GLES30.glUniform1fv(loc, count, values, 0)
    }

    fun setVec4Array(name: String, values: FloatArray, vec4Count: Int) {
        if (vec4Count <= 0) return
        val loc = getUniformLocation(name)
        if (loc >= 0) GLES30.glUniform4fv(loc, vec4Count, values, 0)
    }

    fun setMat3(name: String, columnMajor3x3: FloatArray) {
        require(columnMajor3x3.size == 9) { "Expected 9 floats for mat3 uniform $name." }
        val loc = getUniformLocation(name)
        if (loc >= 0) GLES30.glUniformMatrix3fv(loc, 1, false, columnMajor3x3, 0)
    }

    internal val isReleased: Boolean
        get() = released

    /**
     * Drops the cached uniform locations and marks this wrapper unusable after EGL context loss
     * without calling `glDeleteProgram`, because the old program ID may already belong to a new
     * program in the recreated context.
     */
    fun invalidate() {
        released = true
        uniformLocations.clear()
    }

    fun release() {
        if (released) return
        released = true
        uniformLocations.clear()
        if (programId != 0) {
            GLES30.glDeleteProgram(programId)
        }
    }

    companion object {
        private const val TAG = "PixelEdgeGL"

        fun compileAndLink(
            label: String,
            vertexSource: String,
            fragmentSource: String
        ): Result<GlShaderProgram> {
            val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource, "$label.vert")
                .getOrElse { return Result.failure(it) }
            val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource, "$label.frag")
                .getOrElse {
                    GLES30.glDeleteShader(vertexShader)
                    return Result.failure(it)
                }

            val program = GLES30.glCreateProgram()
            if (program == 0) {
                GLES30.glDeleteShader(vertexShader)
                GLES30.glDeleteShader(fragmentShader)
                return Result.failure(IllegalStateException("glCreateProgram returned 0 for $label"))
            }

            GLES30.glAttachShader(program, vertexShader)
            GLES30.glAttachShader(program, fragmentShader)
            GLES30.glLinkProgram(program)

            val linkStatus = IntArray(1)
            GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)

            // Detach and delete shader objects once linked
            GLES30.glDetachShader(program, vertexShader)
            GLES30.glDetachShader(program, fragmentShader)
            GLES30.glDeleteShader(vertexShader)
            GLES30.glDeleteShader(fragmentShader)

            if (linkStatus[0] == 0) {
                val log = GLES30.glGetProgramInfoLog(program)
                GLES30.glDeleteProgram(program)
                Log.e(TAG, "Program link error [$label]: $log")
                return Result.failure(IllegalStateException("Program link failed ($label): $log"))
            }

            return Result.success(GlShaderProgram(program, label))
        }

        private fun compileShader(type: Int, source: String, label: String): Result<Int> {
            val shader = GLES30.glCreateShader(type)
            if (shader == 0) {
                return Result.failure(IllegalStateException("glCreateShader returned 0 for $label"))
            }
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)

            val compiled = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] == 0) {
                val log = GLES30.glGetShaderInfoLog(shader)
                GLES30.glDeleteShader(shader)
                Log.e(TAG, "Shader compile error [$label]: $log")
                return Result.failure(IllegalStateException("Shader compile failed ($label): $log"))
            }
            return Result.success(shader)
        }
    }
}
