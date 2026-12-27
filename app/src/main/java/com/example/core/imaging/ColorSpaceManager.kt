package com.example.core.imaging

import android.content.Context
import android.graphics.ColorSpace
import android.os.Build
import com.example.domain.model.ImageFormat
import kotlin.math.abs
import kotlin.math.pow

enum class InputColorProfile(
    val displayName: String,
    val shaderTransferId: Int,
    val isWideGamut: Boolean
) {
    SRGB("sRGB", shaderTransferId = 0, isWideGamut = false),
    DISPLAY_P3("Display P3", shaderTransferId = 0, isWideGamut = true),
    ADOBE_RGB("Adobe RGB", shaderTransferId = 1, isWideGamut = true),
    BT2020("Rec.2020", shaderTransferId = 0, isWideGamut = true),
    LINEAR_SRGB("Linear sRGB", shaderTransferId = 2, isWideGamut = false),
    RAW_LINEAR("Linear RAW", shaderTransferId = 2, isWideGamut = true)
}

enum class WorkingColorSpace(val displayName: String) {
    LINEAR_SCENE_REFERRED_SRGB("Linear Scene-Referred (FP16)")
}

enum class DisplayColorTarget(
    val displayName: String,
    val shaderTransferId: Int,
    val isWideGamut: Boolean
) {
    SRGB_DISPLAY("sRGB Display", shaderTransferId = 0, isWideGamut = false),
    DISPLAY_P3_WIDE("Display P3 Wide-Gamut", shaderTransferId = 0, isWideGamut = true)
}

data class ColorPipelineTransform(
    val inputProfile: InputColorProfile,
    val workingSpace: WorkingColorSpace,
    val outputTarget: DisplayColorTarget,
    val inputToWorkingMatrix3x3: FloatArray,
    val workingToOutputMatrix3x3: FloatArray,
    val enableSceneToneMapping: Boolean
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ColorPipelineTransform) return false
        return inputProfile == other.inputProfile &&
            workingSpace == other.workingSpace &&
            outputTarget == other.outputTarget &&
            inputToWorkingMatrix3x3.contentEquals(other.inputToWorkingMatrix3x3) &&
            workingToOutputMatrix3x3.contentEquals(other.workingToOutputMatrix3x3) &&
            enableSceneToneMapping == other.enableSceneToneMapping
    }

    override fun hashCode(): Int {
        var result = inputProfile.hashCode()
        result = 31 * result + workingSpace.hashCode()
        result = 31 * result + outputTarget.hashCode()
        result = 31 * result + inputToWorkingMatrix3x3.contentHashCode()
        result = 31 * result + workingToOutputMatrix3x3.contentHashCode()
        result = 31 * result + enableSceneToneMapping.hashCode()
        return result
    }
}

/**
 * Color science & color-space management engine for PixelEdge's 16-bit scene-referred pipeline.
 * All 3x3 matrices are column-major to match OpenGL ES GLSL `mat3` uniform layout directly.
 */
object ColorSpaceManager {

    /** RAW buffers are decoded into linear sRGB so display conversion runs exactly once in buildTransform(). */
    val RAW_WORKING_TARGET: DisplayColorTarget = DisplayColorTarget.SRGB_DISPLAY

    // Column-major identity 3x3
    val MATRIX_IDENTITY: FloatArray = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    )

    // Linear Display P3 (D65) -> Linear sRGB/Rec.709 (D65), column-major
    val MATRIX_DISPLAY_P3_TO_LINEAR_SRGB: FloatArray = floatArrayOf(
        1.2249401f, -0.0420569f, -0.0196376f,
        -0.2249402f, 1.0420570f, -0.0786360f,
        0.0000000f, 0.0000000f, 1.0982736f
    )

    // Linear sRGB/Rec.709 (D65) -> Linear Display P3 (D65), column-major
    val MATRIX_LINEAR_SRGB_TO_DISPLAY_P3: FloatArray = floatArrayOf(
        0.8224621f, 0.0331942f, 0.0170826f,
        0.1775380f, 0.9668058f, 0.0723974f,
        0.0000000f, 0.0000000f, 0.9105199f
    )

    // Linear Adobe RGB 1998 (D65) -> Linear sRGB/Rec.709 (D65), column-major
    val MATRIX_ADOBE_RGB_TO_LINEAR_SRGB: FloatArray = floatArrayOf(
        1.3983556f, 0.0000000f, 0.0000000f,
        -0.3983556f, 1.0000000f, -0.0429290f,
        0.0000000f, 0.0000000f, 1.0429290f
    )

    // Linear Rec.2020 (D65) -> Linear sRGB/Rec.709 (D65), column-major
    val MATRIX_BT2020_TO_LINEAR_SRGB: FloatArray = floatArrayOf(
        1.6604910f, -0.1245505f, -0.0181508f,
        -0.5876411f, 1.1328999f, -0.1005789f,
        -0.0728499f, -0.0083494f, 1.1187297f
    )

    fun resolveInputProfile(
        androidColorSpace: ColorSpace?,
        format: ImageFormat
    ): InputColorProfile {
        if (androidColorSpace != null) {
            return when (androidColorSpace.id) {
                ColorSpace.Named.DISPLAY_P3.ordinal -> InputColorProfile.DISPLAY_P3
                ColorSpace.Named.ADOBE_RGB.ordinal -> InputColorProfile.ADOBE_RGB
                ColorSpace.Named.BT2020.ordinal -> InputColorProfile.BT2020
                ColorSpace.Named.LINEAR_SRGB.ordinal -> InputColorProfile.LINEAR_SRGB
                ColorSpace.Named.SRGB.ordinal -> InputColorProfile.SRGB
                else -> when {
                    androidColorSpace.name.contains("P3", ignoreCase = true) -> InputColorProfile.DISPLAY_P3
                    androidColorSpace.name.contains("Adobe", ignoreCase = true) -> InputColorProfile.ADOBE_RGB
                    androidColorSpace.name.contains("2020", ignoreCase = true) -> InputColorProfile.BT2020
                    androidColorSpace.name.contains("Linear", ignoreCase = true) -> InputColorProfile.LINEAR_SRGB
                    else -> InputColorProfile.SRGB
                }
            }
        }
        return when {
            format.isRaw -> InputColorProfile.SRGB // Android ImageDecoder demosaics DNG preview into sRGB/P3
            else -> InputColorProfile.SRGB
        }
    }

    fun detectDisplayTarget(context: Context): DisplayColorTarget {
        val wideGamut = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.resources.configuration.isScreenWideColorGamut
        } else {
            false
        }
        return if (wideGamut) DisplayColorTarget.DISPLAY_P3_WIDE else DisplayColorTarget.SRGB_DISPLAY
    }

    fun buildTransform(
        inputProfile: InputColorProfile,
        outputTarget: DisplayColorTarget,
        enableSceneToneMapping: Boolean = true
    ): ColorPipelineTransform {
        val inToWork = when (inputProfile) {
            InputColorProfile.SRGB, InputColorProfile.LINEAR_SRGB, InputColorProfile.RAW_LINEAR ->
                MATRIX_IDENTITY
            InputColorProfile.DISPLAY_P3 -> MATRIX_DISPLAY_P3_TO_LINEAR_SRGB
            InputColorProfile.ADOBE_RGB -> MATRIX_ADOBE_RGB_TO_LINEAR_SRGB
            InputColorProfile.BT2020 -> MATRIX_BT2020_TO_LINEAR_SRGB
        }

        val workToOut = when (outputTarget) {
            DisplayColorTarget.SRGB_DISPLAY -> MATRIX_IDENTITY
            DisplayColorTarget.DISPLAY_P3_WIDE -> MATRIX_LINEAR_SRGB_TO_DISPLAY_P3
        }

        return ColorPipelineTransform(
            inputProfile = inputProfile,
            workingSpace = WorkingColorSpace.LINEAR_SCENE_REFERRED_SRGB,
            outputTarget = outputTarget,
            inputToWorkingMatrix3x3 = inToWork.copyOf(),
            workingToOutputMatrix3x3 = workToOut.copyOf(),
            enableSceneToneMapping = enableSceneToneMapping
        )
    }

    // --- CPU reference math matching GLSL shaders for unit testing & verification ---

    fun srgbToLinear(c: Float): Float {
        val x = c.coerceAtLeast(0f)
        return if (x <= 0.04045f) {
            x / 12.92f
        } else {
            ((x + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
        }
    }

    fun linearToSrgb(c: Float): Float {
        val x = c.coerceIn(0f, 1f)
        return if (x <= 0.0031308f) {
            x * 12.92f
        } else {
            (1.055 * x.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
        }
    }

    fun adobeRgbToLinear(c: Float): Float {
        val x = c.coerceAtLeast(0f)
        return x.toDouble().pow(563.0 / 256.0).toFloat()
    }

    fun linearToAdobeRgb(c: Float): Float {
        val x = c.coerceIn(0f, 1f)
        return x.toDouble().pow(256.0 / 563.0).toFloat()
    }

    /**
     * Smooth scene-referred highlight compression (shoulder roll-off) that leaves
     * standard SDR values [0, 0.85] untouched for color fidelity while gracefully
     * compressing scene-referred highlights > 1.0 without hard clipping.
     */
    fun softShoulderToneMap(linearChannel: Float): Float {
        if (linearChannel <= 0f) return 0f
        val knee = 0.85f
        if (linearChannel <= knee) return linearChannel
        val excess = linearChannel - knee
        val headroom = 1f - knee
        return knee + headroom * (excess / (excess + headroom))
    }

    /**
     * Multiplies a column-major 3x3 matrix by RGB vector [r, g, b].
     */
    fun multiplyMat3Vec3(m: FloatArray, rgb: FloatArray): FloatArray {
        require(m.size == 9 && rgb.size == 3)
        val r = rgb[0]
        val g = rgb[1]
        val b = rgb[2]
        return floatArrayOf(
            m[0] * r + m[3] * g + m[6] * b,
            m[1] * r + m[4] * g + m[7] * b,
            m[2] * r + m[5] * g + m[8] * b
        )
    }

    fun transformRgbCpu(
        rgb: FloatArray,
        transform: ColorPipelineTransform
    ): FloatArray {
        val linearIn = FloatArray(3) { i ->
            when (transform.inputProfile.shaderTransferId) {
                0 -> srgbToLinear(rgb[i])
                1 -> adobeRgbToLinear(rgb[i])
                else -> rgb[i].coerceAtLeast(0f)
            }
        }
        val working = multiplyMat3Vec3(transform.inputToWorkingMatrix3x3, linearIn)
        val mapped = if (transform.enableSceneToneMapping) {
            floatArrayOf(
                softShoulderToneMap(working[0]),
                softShoulderToneMap(working[1]),
                softShoulderToneMap(working[2])
            )
        } else {
            working
        }
        val linearOut = multiplyMat3Vec3(transform.workingToOutputMatrix3x3, mapped)
        return FloatArray(3) { i ->
            linearToSrgb(linearOut[i].coerceIn(0f, 1f))
        }
    }

    fun isNearNeutralWhite(rgb: FloatArray, tolerance: Float = 0.01f): Boolean =
        rgb.size == 3 &&
            abs(rgb[0] - rgb[1]) <= tolerance &&
            abs(rgb[1] - rgb[2]) <= tolerance
}
