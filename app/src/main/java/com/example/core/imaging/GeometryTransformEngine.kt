package com.example.core.imaging

import android.graphics.Bitmap
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Supported non-destructive crop aspect ratios (portrait/landscape orientation toggleable via swap).
 */
enum class CropAspectRatio(
    val displayName: String,
    val baseRatio: Float? // width / height when unswapped; null for FREE / ORIGINAL
) {
    FREE("Free", null),
    ORIGINAL("Original", null),
    SQUARE_1_1("1:1", 1f),
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_3_2("3:2", 3f / 2f),
    RATIO_16_9("16:9", 16f / 9f),
    RATIO_5_4("5:4", 5f / 4f);

    fun effectiveRatio(orientedImageAspect: Float, swapped: Boolean): Float? {
        val safeAspect = if (orientedImageAspect.isFinite() && orientedImageAspect > 0.05f) {
            orientedImageAspect
        } else {
            1f
        }
        val raw = when (this) {
            FREE -> return null
            ORIGINAL -> safeAspect
            else -> baseRatio ?: return null
        }
        return if (swapped && this != SQUARE_1_1) (1f / raw) else raw
    }

    fun label(swapped: Boolean): String = when {
        !swapped -> displayName
        this == RATIO_4_3 -> "3:4"
        this == RATIO_3_2 -> "2:3"
        this == RATIO_16_9 -> "9:16"
        this == RATIO_5_4 -> "4:5"
        this == ORIGINAL -> "Orig ↕"
        else -> displayName
    }

    companion object {
        fun fromStoredName(raw: String?): CropAspectRatio =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: FREE
    }
}

/**
 * Interactive crop handle identifier for on-canvas drag resizing or translation.
 */
enum class CropDragHandle {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    TOP,
    BOTTOM,
    LEFT,
    RIGHT,
    MOVE_CENTER
}

/**
 * Normalized crop rectangle in `[0..1]` coordinates of the oriented image frame
 * (`(0,0)` top-left, `(1,1)` bottom-right).
 */
data class NormalizedCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f
) {
    val width: Float get() = (right - left).coerceAtLeast(MIN_CROP_EXTENT)
    val height: Float get() = (bottom - top).coerceAtLeast(MIN_CROP_EXTENT)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun isFullFrame(): Boolean =
        left <= 0.001f && top <= 0.001f && right >= 0.999f && bottom >= 0.999f

    fun sanitized(): NormalizedCropRect {
        val rawL = if (left.isFinite()) left.coerceIn(0f, 1f) else 0f
        val rawT = if (top.isFinite()) top.coerceIn(0f, 1f) else 0f
        val rawR = if (right.isFinite()) right.coerceIn(0f, 1f) else 1f
        val rawB = if (bottom.isFinite()) bottom.coerceIn(0f, 1f) else 1f

        var l = min(rawL, rawR)
        var r = max(rawL, rawR)
        var t = min(rawT, rawB)
        var b = max(rawT, rawB)

        if (r - l < MIN_CROP_EXTENT) {
            val mid = ((l + r) * 0.5f).coerceIn(MIN_CROP_EXTENT * 0.5f, 1f - MIN_CROP_EXTENT * 0.5f)
            l = (mid - MIN_CROP_EXTENT * 0.5f).coerceIn(0f, 1f - MIN_CROP_EXTENT)
            r = (l + MIN_CROP_EXTENT).coerceIn(MIN_CROP_EXTENT, 1f)
        }
        if (b - t < MIN_CROP_EXTENT) {
            val mid = ((t + b) * 0.5f).coerceIn(MIN_CROP_EXTENT * 0.5f, 1f - MIN_CROP_EXTENT * 0.5f)
            t = (mid - MIN_CROP_EXTENT * 0.5f).coerceIn(0f, 1f - MIN_CROP_EXTENT)
            b = (t + MIN_CROP_EXTENT).coerceIn(MIN_CROP_EXTENT, 1f)
        }
        return NormalizedCropRect(
            left = l.coerceIn(0f, 1f - MIN_CROP_EXTENT),
            top = t.coerceIn(0f, 1f - MIN_CROP_EXTENT),
            right = r.coerceIn(MIN_CROP_EXTENT, 1f),
            bottom = b.coerceIn(MIN_CROP_EXTENT, 1f)
        )
    }

    companion object {
        const val MIN_CROP_EXTENT = 0.08f
        val FULL = NormalizedCropRect(0f, 0f, 1f, 1f)
    }
}

/**
 * Sanitized geometric transform parameters for non-destructive Crop, Rotate, Flip,
 * Straighten, Vertical/Horizontal Perspective, and Radial Lens Distortion correction.
 */
data class GeometryTransformParams(
    val cropRect: NormalizedCropRect = NormalizedCropRect.FULL,
    val aspectRatio: CropAspectRatio = CropAspectRatio.FREE,
    val aspectSwapped: Boolean = false,
    val rotationQuarterTurns: Int = 0,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val straightenDegrees: Float = 0f,
    val perspectiveVertical: Float = 0f,
    val perspectiveHorizontal: Float = 0f,
    val perspectiveScale: Float = 1f,
    val lensDistortion: Float = 0f,
    val autoCropFraming: Boolean = true
) {
    fun sanitized(): GeometryTransformParams = GeometryTransformParams(
        cropRect = cropRect.sanitized(),
        aspectRatio = aspectRatio,
        aspectSwapped = aspectSwapped,
        rotationQuarterTurns = ((rotationQuarterTurns % 4) + 4) % 4,
        flipHorizontal = flipHorizontal,
        flipVertical = flipVertical,
        straightenDegrees = if (straightenDegrees.isFinite()) {
            straightenDegrees.coerceIn(MIN_STRAIGHTEN_DEG, MAX_STRAIGHTEN_DEG)
        } else {
            0f
        },
        perspectiveVertical = sanitizeUnitSigned(perspectiveVertical),
        perspectiveHorizontal = sanitizeUnitSigned(perspectiveHorizontal),
        perspectiveScale = if (perspectiveScale.isFinite()) {
            perspectiveScale.coerceIn(MIN_PERSPECTIVE_SCALE, MAX_PERSPECTIVE_SCALE)
        } else {
            1f
        },
        lensDistortion = sanitizeUnitSigned(lensDistortion),
        autoCropFraming = autoCropFraming
    )

    fun isNeutral(ignoreCropWindow: Boolean = false): Boolean {
        val cropNeutral = ignoreCropWindow || cropRect.isFullFrame()
        return cropNeutral &&
            rotationQuarterTurns == 0 &&
            !flipHorizontal &&
            !flipVertical &&
            abs(straightenDegrees) < 0.01f &&
            abs(perspectiveVertical) < 0.0005f &&
            abs(perspectiveHorizontal) < 0.0005f &&
            abs(perspectiveScale - 1f) < 0.001f &&
            abs(lensDistortion) < 0.0005f
    }

    fun toNodeParameters(): Map<String, NodeParamValue> {
        val s = sanitized()
        return mapOf(
            EditGraph.PARAM_CROP_LEFT to NodeParamValue.FloatValue(s.cropRect.left),
            EditGraph.PARAM_CROP_TOP to NodeParamValue.FloatValue(s.cropRect.top),
            EditGraph.PARAM_CROP_RIGHT to NodeParamValue.FloatValue(s.cropRect.right),
            EditGraph.PARAM_CROP_BOTTOM to NodeParamValue.FloatValue(s.cropRect.bottom),
            EditGraph.PARAM_CROP_ASPECT_RATIO to NodeParamValue.StringValue(s.aspectRatio.name),
            EditGraph.PARAM_CROP_ASPECT_SWAPPED to NodeParamValue.BoolValue(s.aspectSwapped),
            EditGraph.PARAM_ROTATION_TURNS to NodeParamValue.IntValue(s.rotationQuarterTurns),
            EditGraph.PARAM_FLIP_HORIZONTAL to NodeParamValue.BoolValue(s.flipHorizontal),
            EditGraph.PARAM_FLIP_VERTICAL to NodeParamValue.BoolValue(s.flipVertical),
            EditGraph.PARAM_STRAIGHTEN_DEG to NodeParamValue.FloatValue(s.straightenDegrees),
            EditGraph.PARAM_PERSPECTIVE_V to NodeParamValue.FloatValue(s.perspectiveVertical),
            EditGraph.PARAM_PERSPECTIVE_H to NodeParamValue.FloatValue(s.perspectiveHorizontal),
            EditGraph.PARAM_PERSPECTIVE_SCALE to NodeParamValue.FloatValue(s.perspectiveScale),
            EditGraph.PARAM_LENS_DISTORTION to NodeParamValue.FloatValue(s.lensDistortion),
            EditGraph.PARAM_AUTO_CROP_FRAMING to NodeParamValue.BoolValue(s.autoCropFraming)
        )
    }

    companion object {
        const val MIN_STRAIGHTEN_DEG = -45f
        const val MAX_STRAIGHTEN_DEG = 45f
        const val MIN_PERSPECTIVE_SCALE = 0.5f
        const val MAX_PERSPECTIVE_SCALE = 2.0f
        const val PERSPECTIVE_STRENGTH = 0.40f
        const val LENS_K1_STRENGTH = 0.34f
        const val MAX_AUTO_INSCRIBE_SCALE = 2.6f

        fun fromNode(node: EditNode): GeometryTransformParams = GeometryTransformParams(
            cropRect = NormalizedCropRect(
                left = node.floatParam(EditGraph.PARAM_CROP_LEFT, 0f),
                top = node.floatParam(EditGraph.PARAM_CROP_TOP, 0f),
                right = node.floatParam(EditGraph.PARAM_CROP_RIGHT, 1f),
                bottom = node.floatParam(EditGraph.PARAM_CROP_BOTTOM, 1f)
            ),
            aspectRatio = CropAspectRatio.fromStoredName(
                node.stringParam(EditGraph.PARAM_CROP_ASPECT_RATIO, CropAspectRatio.FREE.name)
            ),
            aspectSwapped = node.boolParam(EditGraph.PARAM_CROP_ASPECT_SWAPPED, false),
            rotationQuarterTurns = node.intParam(EditGraph.PARAM_ROTATION_TURNS, 0),
            flipHorizontal = node.boolParam(EditGraph.PARAM_FLIP_HORIZONTAL, false),
            flipVertical = node.boolParam(EditGraph.PARAM_FLIP_VERTICAL, false),
            straightenDegrees = node.floatParam(EditGraph.PARAM_STRAIGHTEN_DEG, 0f),
            perspectiveVertical = node.floatParam(EditGraph.PARAM_PERSPECTIVE_V, 0f),
            perspectiveHorizontal = node.floatParam(EditGraph.PARAM_PERSPECTIVE_H, 0f),
            perspectiveScale = node.floatParam(EditGraph.PARAM_PERSPECTIVE_SCALE, 1f),
            lensDistortion = node.floatParam(EditGraph.PARAM_LENS_DISTORTION, 0f),
            autoCropFraming = node.boolParam(EditGraph.PARAM_AUTO_CROP_FRAMING, true)
        ).sanitized()
    }
}

/**
 * Compiled GPU-ready inverse geometric mapping payload (column-major 3x3 homography + lens/crop).
 */
class CompiledGeometryPayload(
    val inverseHomographyColMajor3x3: FloatArray,
    val cropLeft: Float,
    val cropTop: Float,
    val cropWidth: Float,
    val cropHeight: Float,
    val lensK1: Float,
    val sourceAspect: Float,
    val autoInscribeScale: Float,
    val outputWidth: Int,
    val outputHeight: Int
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is CompiledGeometryPayload &&
                inverseHomographyColMajor3x3.contentEquals(other.inverseHomographyColMajor3x3) &&
                cropLeft == other.cropLeft &&
                cropTop == other.cropTop &&
                cropWidth == other.cropWidth &&
                cropHeight == other.cropHeight &&
                lensK1 == other.lensK1 &&
                sourceAspect == other.sourceAspect &&
                autoInscribeScale == other.autoInscribeScale &&
                outputWidth == other.outputWidth &&
                outputHeight == other.outputHeight
            )

    override fun hashCode(): Int {
        var r = inverseHomographyColMajor3x3.contentHashCode()
        r = 31 * r + cropLeft.hashCode()
        r = 31 * r + cropTop.hashCode()
        r = 31 * r + cropWidth.hashCode()
        r = 31 * r + cropHeight.hashCode()
        r = 31 * r + lensK1.hashCode()
        r = 31 * r + outputWidth
        r = 31 * r + outputHeight
        return r
    }
}

/**
 * Pure-Kotlin geometric math engine for non-destructive Crop, Aspect Ratios, Rotation, Flip,
 * Straighten, Perspective Keystone, Radial Lens Distortion, and Auto-Straighten estimation.
 * Produces exact 3x3 column-major inverse homographies shared directly with the 16-bit GPU shader.
 */
object GeometryTransformEngine {

    val MATRIX_IDENTITY_3X3 = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    )

    fun computeOrientedDimensions(
        inputWidth: Int,
        inputHeight: Int,
        rotationQuarterTurns: Int
    ): Pair<Int, Int> {
        val safeW = inputWidth.coerceAtLeast(1)
        val safeH = inputHeight.coerceAtLeast(1)
        val turns = ((rotationQuarterTurns % 4) + 4) % 4
        return if (turns % 2 == 1) safeH to safeW else safeW to safeH
    }

    fun computeOrientedAspect(
        inputWidth: Int,
        inputHeight: Int,
        rotationQuarterTurns: Int
    ): Float {
        val (w, h) = computeOrientedDimensions(inputWidth, inputHeight, rotationQuarterTurns)
        return w.toFloat() / h.coerceAtLeast(1).toFloat()
    }

    fun computeOutputDimensions(
        inputWidth: Int,
        inputHeight: Int,
        params: GeometryTransformParams,
        applyCropWindow: Boolean
    ): Pair<Int, Int> {
        val s = params.sanitized()
        val (orientedW, orientedH) = computeOrientedDimensions(inputWidth, inputHeight, s.rotationQuarterTurns)
        if (!applyCropWindow || s.cropRect.isFullFrame()) {
            return orientedW to orientedH
        }
        val outW = (orientedW * s.cropRect.width).roundToInt().coerceIn(16, orientedW.coerceAtLeast(16))
        val outH = (orientedH * s.cropRect.height).roundToInt().coerceIn(16, orientedH.coerceAtLeast(16))
        return outW to outH
    }

    /**
     * Fits the largest centered crop rectangle inside `[0..1]²` matching the requested [aspectRatio]
     * (in pixel-space aspect on an image of [orientedAspect] = width / height).
     */
    fun fitCropToAspectRatio(
        current: NormalizedCropRect,
        aspectRatio: CropAspectRatio,
        swapped: Boolean,
        orientedAspect: Float
    ): NormalizedCropRect {
        val safe = current.sanitized()
        val targetPixelAspect = aspectRatio.effectiveRatio(orientedAspect, swapped) ?: return safe
        val safeOriented = if (orientedAspect.isFinite() && orientedAspect > 0.05f) orientedAspect else 1f
        // In normalized [0..1] coords: (normW * orientedAspect) / normH == targetPixelAspect
        val normRatio = (targetPixelAspect / safeOriented).coerceIn(0.05f, 20f)

        val maxW = if (normRatio >= 1f) 1f else normRatio
        val maxH = if (normRatio >= 1f) (1f / normRatio) else 1f

        val cx = safe.centerX
        val cy = safe.centerY
        val minW = min(NormalizedCropRect.MIN_CROP_EXTENT, maxW)
        val minH = min(NormalizedCropRect.MIN_CROP_EXTENT, maxH)
        val maxArea = maxW * maxH
        val desiredArea = (safe.width * safe.height).coerceIn(min(0.04f, maxArea), maxArea)
        var w = sqrt(desiredArea * normRatio).coerceIn(minW, maxW)
        var h = (w / normRatio).coerceIn(minH, maxH)
        w = (h * normRatio).coerceIn(0f, maxW)

        val halfW = (w * 0.5f).coerceIn(0f, 0.5f)
        val halfH = (h * 0.5f).coerceIn(0f, 0.5f)
        val clampedCx = cx.coerceIn(halfW, 1f - halfW)
        val clampedCy = cy.coerceIn(halfH, 1f - halfH)

        return NormalizedCropRect(
            left = clampedCx - halfW,
            top = clampedCy - halfH,
            right = clampedCx + halfW,
            bottom = clampedCy + halfH
        ).sanitized()
    }

    /**
     * Applies an interactive handle drag delta `(deltaNormX, deltaNormY)` to [startRect],
     * enforcing [aspectRatio] lock when non-FREE and strictly clamping inside `[0..1]²`.
     */
    fun applyCropHandleDrag(
        startRect: NormalizedCropRect,
        handle: CropDragHandle,
        deltaNormX: Float,
        deltaNormY: Float,
        aspectRatio: CropAspectRatio,
        swapped: Boolean,
        orientedAspect: Float
    ): NormalizedCropRect {
        val s = startRect.sanitized()
        val dx = if (deltaNormX.isFinite()) deltaNormX else 0f
        val dy = if (deltaNormY.isFinite()) deltaNormY else 0f
        val minExt = NormalizedCropRect.MIN_CROP_EXTENT

        if (handle == CropDragHandle.MOVE_CENTER) {
            val w = s.width
            val h = s.height
            val newLeft = (s.left + dx).coerceIn(0f, 1f - w)
            val newTop = (s.top + dy).coerceIn(0f, 1f - h)
            return NormalizedCropRect(newLeft, newTop, newLeft + w, newTop + h).sanitized()
        }

        val targetPixelAspect = aspectRatio.effectiveRatio(orientedAspect, swapped)
        if (targetPixelAspect == null) {
            // Freeform drag
            var l = s.left
            var t = s.top
            var r = s.right
            var b = s.bottom
            when (handle) {
                CropDragHandle.TOP_LEFT -> {
                    l = (l + dx).coerceIn(0f, r - minExt)
                    t = (t + dy).coerceIn(0f, b - minExt)
                }
                CropDragHandle.TOP_RIGHT -> {
                    r = (r + dx).coerceIn(l + minExt, 1f)
                    t = (t + dy).coerceIn(0f, b - minExt)
                }
                CropDragHandle.BOTTOM_LEFT -> {
                    l = (l + dx).coerceIn(0f, r - minExt)
                    b = (b + dy).coerceIn(t + minExt, 1f)
                }
                CropDragHandle.BOTTOM_RIGHT -> {
                    r = (r + dx).coerceIn(l + minExt, 1f)
                    b = (b + dy).coerceIn(t + minExt, 1f)
                }
                CropDragHandle.TOP -> t = (t + dy).coerceIn(0f, b - minExt)
                CropDragHandle.BOTTOM -> b = (b + dy).coerceIn(t + minExt, 1f)
                CropDragHandle.LEFT -> l = (l + dx).coerceIn(0f, r - minExt)
                CropDragHandle.RIGHT -> r = (r + dx).coerceIn(l + minExt, 1f)
                CropDragHandle.MOVE_CENTER -> Unit
            }
            return NormalizedCropRect(l, t, r, b).sanitized()
        }

        // Aspect-locked drag anchored at opposite corner/edge
        val safeOriented = if (orientedAspect.isFinite() && orientedAspect > 0.05f) orientedAspect else 1f
        val normRatio = (targetPixelAspect / safeOriented).coerceIn(0.05f, 20f)
        val absMaxW = if (normRatio >= 1f) 1f else normRatio
        val absMaxH = if (normRatio >= 1f) (1f / normRatio) else 1f
        val minW = max(minExt, minExt * normRatio).coerceAtMost(absMaxW)
        val minH = max(minExt, minExt / normRatio).coerceAtMost(absMaxH)

        fun solveCornerWidth(maxWByX: Float, maxHByY: Float, rawW: Float, rawH: Float): Pair<Float, Float> {
            val maxW = min(maxWByX.coerceAtLeast(0f), maxHByY.coerceAtLeast(0f) * normRatio).coerceIn(0f, absMaxW)
            val safeMinW = min(minW, maxW)
            val maxH = (maxW / normRatio).coerceAtLeast(0f)
            val safeMinH = min(minH, maxH)
            val candW = rawW.coerceIn(safeMinW, maxW)
            val candHFromY = rawH.coerceIn(safeMinH, maxH)
            val w = (if (abs(dx) >= abs(dy)) candW else (candHFromY * normRatio)).coerceIn(safeMinW, maxW)
            val h = (w / normRatio).coerceIn(0f, 1f)
            return w to h
        }

        return when (handle) {
            CropDragHandle.TOP_LEFT -> {
                val anchorX = s.right
                val anchorY = s.bottom
                val (w, h) = solveCornerWidth(anchorX, anchorY, anchorX - (s.left + dx), anchorY - (s.top + dy))
                NormalizedCropRect(anchorX - w, anchorY - h, anchorX, anchorY)
            }
            CropDragHandle.TOP_RIGHT -> {
                val anchorX = s.left
                val anchorY = s.bottom
                val (w, h) = solveCornerWidth(1f - anchorX, anchorY, (s.right + dx) - anchorX, anchorY - (s.top + dy))
                NormalizedCropRect(anchorX, anchorY - h, anchorX + w, anchorY)
            }
            CropDragHandle.BOTTOM_LEFT -> {
                val anchorX = s.right
                val anchorY = s.top
                val (w, h) = solveCornerWidth(anchorX, 1f - anchorY, anchorX - (s.left + dx), (s.bottom + dy) - anchorY)
                NormalizedCropRect(anchorX - w, anchorY, anchorX, anchorY + h)
            }
            CropDragHandle.BOTTOM_RIGHT -> {
                val anchorX = s.left
                val anchorY = s.top
                val (w, h) = solveCornerWidth(1f - anchorX, 1f - anchorY, (s.right + dx) - anchorX, (s.bottom + dy) - anchorY)
                NormalizedCropRect(anchorX, anchorY, anchorX + w, anchorY + h)
            }
            CropDragHandle.LEFT, CropDragHandle.RIGHT -> {
                val anchorX = if (handle == CropDragHandle.LEFT) s.right else s.left
                val maxWByX = (if (handle == CropDragHandle.LEFT) anchorX else (1f - anchorX)).coerceAtLeast(0f)
                val maxHByY = (min(s.centerY, 1f - s.centerY) * 2f).coerceAtLeast(0f)
                val maxW = min(maxWByX, maxHByY * normRatio).coerceIn(0f, absMaxW)
                val safeMinW = min(minW, maxW)
                val rawW = if (handle == CropDragHandle.LEFT) (anchorX - (s.left + dx)) else ((s.right + dx) - anchorX)
                val w = rawW.coerceIn(safeMinW, maxW)
                val h = (w / normRatio).coerceIn(0f, 1f)
                val left = if (handle == CropDragHandle.LEFT) anchorX - w else anchorX
                val right = if (handle == CropDragHandle.LEFT) anchorX else anchorX + w
                val top = (s.centerY - h * 0.5f).coerceIn(0f, (1f - h).coerceAtLeast(0f))
                NormalizedCropRect(left, top, right, top + h)
            }
            CropDragHandle.TOP, CropDragHandle.BOTTOM -> {
                val anchorY = if (handle == CropDragHandle.TOP) s.bottom else s.top
                val maxHByY = (if (handle == CropDragHandle.TOP) anchorY else (1f - anchorY)).coerceAtLeast(0f)
                val maxWByX = (min(s.centerX, 1f - s.centerX) * 2f).coerceAtLeast(0f)
                val maxH = min(maxHByY, maxWByX / normRatio).coerceIn(0f, absMaxH)
                val safeMinH = min(minH, maxH)
                val rawH = if (handle == CropDragHandle.TOP) (anchorY - (s.top + dy)) else ((s.bottom + dy) - anchorY)
                val h = rawH.coerceIn(safeMinH, maxH)
                val w = (h * normRatio).coerceIn(0f, 1f)
                val top = if (handle == CropDragHandle.TOP) anchorY - h else anchorY
                val bottom = if (handle == CropDragHandle.TOP) anchorY else anchorY + h
                val left = (s.centerX - w * 0.5f).coerceIn(0f, (1f - w).coerceAtLeast(0f))
                NormalizedCropRect(left, top, left + w, bottom)
            }
            CropDragHandle.MOVE_CENTER -> s
        }.sanitized()
    }

    /**
     * Builds the complete GPU-ready [CompiledGeometryPayload] including the exact 3x3 column-major
     * inverse homography (`Q_inv * F_inv * R_metric_inv * P_inv * S_inv`) and edge-safe auto-crop scale.
     */
    fun compileForGpu(
        params: GeometryTransformParams,
        inputWidth: Int,
        inputHeight: Int,
        applyCropWindow: Boolean
    ): CompiledGeometryPayload {
        val s = params.sanitized()
        val safeInW = inputWidth.coerceAtLeast(1)
        val safeInH = inputHeight.coerceAtLeast(1)
        val sourceAspect = safeInW.toFloat() / safeInH.toFloat()
        val orientedAspect = computeOrientedAspect(safeInW, safeInH, s.rotationQuarterTurns)
        val (outW, outH) = computeOutputDimensions(safeInW, safeInH, s, applyCropWindow)

        val autoScale = if (s.autoCropFraming) {
            computeSafeInscribeScale(s, sourceAspect, orientedAspect)
        } else {
            1f
        }
        val inverseH = buildInverseHomographyColMajor(
            params = s,
            orientedAspect = orientedAspect,
            autoScale = autoScale
        )
        val crop = if (applyCropWindow) s.cropRect else NormalizedCropRect.FULL
        return CompiledGeometryPayload(
            inverseHomographyColMajor3x3 = inverseH,
            cropLeft = crop.left,
            cropTop = crop.top,
            cropWidth = crop.width,
            cropHeight = crop.height,
            lensK1 = s.lensDistortion * GeometryTransformParams.LENS_K1_STRENGTH,
            sourceAspect = sourceAspect,
            autoInscribeScale = autoScale,
            outputWidth = outW,
            outputHeight = outH
        )
    }

    /**
     * Exact Kotlin mirror of the GPU fragment shader UV mapping for JVM verification and tile math.
     * Returns `null` if the mapped coordinate falls outside the input texture `[0..1]²` bounds.
     */
    fun mapOutputUvToInputUv(
        uOut: Float,
        vOut: Float,
        payload: CompiledGeometryPayload
    ): Pair<Float, Float>? {
        val uFrame = payload.cropLeft + uOut * payload.cropWidth
        val vFrame = payload.cropTop + vOut * payload.cropHeight
        val x = uFrame * 2f - 1f
        val y = vFrame * 2f - 1f

        val m = payload.inverseHomographyColMajor3x3
        val hx = m[0] * x + m[3] * y + m[6]
        val hy = m[1] * x + m[4] * y + m[7]
        val hw = m[2] * x + m[5] * y + m[8]
        if (!hw.isFinite() || abs(hw) < 0.05f) return null

        val nx = hx / hw
        val ny = hy / hw

        val (sx, sy) = applyRadialLensDistortion(nx, ny, payload.lensK1, payload.sourceAspect)
        val uIn = sx * 0.5f + 0.5f
        val vIn = sy * 0.5f + 0.5f
        if (!uIn.isFinite() || !vIn.isFinite() || uIn < 0f || uIn > 1f || vIn < 0f || vIn > 1f) {
            return null
        }
        return uIn to vIn
    }

    /**
     * Exact Kotlin mirror of shader UV mapping returning even slightly out-of-bounds projections
     * so source ROI bounding boxes remain tight around clipped/straightened tile edges.
     */
    fun mapOutputUvToInputUvRaw(
        uOut: Float,
        vOut: Float,
        payload: CompiledGeometryPayload
    ): Pair<Float, Float>? {
        val uFrame = payload.cropLeft + uOut * payload.cropWidth
        val vFrame = payload.cropTop + vOut * payload.cropHeight
        val x = uFrame * 2f - 1f
        val y = vFrame * 2f - 1f

        val m = payload.inverseHomographyColMajor3x3
        val hx = m[0] * x + m[3] * y + m[6]
        val hy = m[1] * x + m[4] * y + m[7]
        val hw = m[2] * x + m[5] * y + m[8]
        if (!hw.isFinite() || abs(hw) < 0.05f) return null

        val nx = hx / hw
        val ny = hy / hw
        val (sx, sy) = applyRadialLensDistortion(nx, ny, payload.lensK1, payload.sourceAspect)
        val uIn = sx * 0.5f + 0.5f
        val vIn = sy * 0.5f + 0.5f
        if (!uIn.isFinite() || !vIn.isFinite()) return null
        return uIn to vIn
    }

    /**
     * Computes the normalized `[0..1]²` bounding box in input sensor space required to render
     * a single padded output tile covering `[outUvLeft..outUvLeft+outUvWidth] x [outUvTop..outUvTop+outUvHeight]`.
     * Returns `null` only if the entire tile maps completely outside `[0..1]²`.
     */
    fun computeSourceBoundingUvForOutputTile(
        payload: CompiledGeometryPayload,
        outUvLeft: Float,
        outUvTop: Float,
        outUvWidth: Float,
        outUvHeight: Float,
        marginUvX: Float = 0.005f,
        marginUvY: Float = 0.005f,
        gridSamples: Int = 9
    ): NormalizedCropRect? {
        val steps = gridSamples.coerceAtLeast(3)
        var minU = Float.POSITIVE_INFINITY
        var maxU = Float.NEGATIVE_INFINITY
        var minV = Float.POSITIVE_INFINITY
        var maxV = Float.NEGATIVE_INFINITY
        var anyValid = false

        for (iy in 0..steps) {
            val ty = iy.toFloat() / steps.toFloat()
            val vOut = outUvTop + ty * outUvHeight
            for (ix in 0..steps) {
                val tx = ix.toFloat() / steps.toFloat()
                val uOut = outUvLeft + tx * outUvWidth
                val mapped = mapOutputUvToInputUvRaw(uOut, vOut, payload) ?: continue
                anyValid = true
                if (mapped.first < minU) minU = mapped.first
                if (mapped.first > maxU) maxU = mapped.first
                if (mapped.second < minV) minV = mapped.second
                if (mapped.second > maxV) maxV = mapped.second
            }
        }
        if (!anyValid || maxU < 0f || minU > 1f || maxV < 0f || minV > 1f) {
            return null
        }
        val safeMarginX = marginUvX.coerceAtLeast(0f)
        val safeMarginY = marginUvY.coerceAtLeast(0f)
        val l = (minU - safeMarginX).coerceIn(0f, 0.999f)
        val t = (minV - safeMarginY).coerceIn(0f, 0.999f)
        val r = (maxU + safeMarginX).coerceIn((l + 0.001f).coerceAtMost(1f), 1f)
        val b = (maxV + safeMarginY).coerceIn((t + 0.001f).coerceAtMost(1f), 1f)
        return NormalizedCropRect(left = l, top = t, right = r, bottom = b)
    }

    /**
     * Deterministic binary search finding the minimal uniform scale factor `s ∈ [1..2.6]` so all
     * perimeter points of the oriented frame remain strictly inside input sensor bounds `[-1..+1]²`.
     */
    fun computeSafeInscribeScale(
        params: GeometryTransformParams,
        sourceAspect: Float,
        orientedAspect: Float
    ): Float {
        val s = params.sanitized()
        val hasWarp = abs(s.straightenDegrees) >= 0.01f ||
            abs(s.perspectiveVertical) >= 0.0005f ||
            abs(s.perspectiveHorizontal) >= 0.0005f ||
            abs(s.lensDistortion) >= 0.0005f
        if (!hasWarp) return 1f

        val lensK1 = s.lensDistortion * GeometryTransformParams.LENS_K1_STRENGTH
        if (allBoundaryPointsInside(s, orientedAspect, sourceAspect, lensK1, 1f)) {
            return 1f
        }
        var lo = 1f
        var hi = GeometryTransformParams.MAX_AUTO_INSCRIBE_SCALE
        repeat(18) {
            val mid = (lo + hi) * 0.5f
            if (allBoundaryPointsInside(s, orientedAspect, sourceAspect, lensK1, mid)) {
                hi = mid
            } else {
                lo = mid
            }
        }
        return hi.coerceIn(1f, GeometryTransformParams.MAX_AUTO_INSCRIBE_SCALE)
    }

    /**
     * Builds the column-major 3x3 inverse homography `Q_inv * F_inv * R_metric_inv * P_inv * S_inv`.
     */
    fun buildInverseHomographyColMajor(
        params: GeometryTransformParams,
        orientedAspect: Float,
        autoScale: Float
    ): FloatArray {
        val s = params.sanitized()
        val safeAspect = if (orientedAspect.isFinite() && orientedAspect > 0.05f) orientedAspect else 1f
        val combinedScale = (autoScale.coerceAtLeast(1f) * s.perspectiveScale).coerceAtLeast(0.25f)
        val invScale = 1f / combinedScale

        // 1) S_inv: scale centered frame by 1/(autoScale * perspectiveScale)
        val sInv = colMajor(
            invScale, 0f, 0f,
            0f, invScale, 0f,
            0f, 0f, 1f
        )

        // 2) P_inv: projective perspective keystone (denom = 1 - ph*x - pv*y)
        val pv = s.perspectiveVertical * GeometryTransformParams.PERSPECTIVE_STRENGTH
        val ph = s.perspectiveHorizontal * GeometryTransformParams.PERSPECTIVE_STRENGTH
        val pInv = colMajor(
            1f, 0f, 0f,
            0f, 1f, 0f,
            -ph, -pv, 1f
        )

        // 3) R_metric_inv: rotate by -straightenDegrees in metric aspect space so rectangles never shear
        val theta = Math.toRadians((-s.straightenDegrees).toDouble())
        val c = cos(theta).toFloat()
        val sn = sin(theta).toFloat()
        val rInv = colMajor(
            c, -sn / safeAspect, 0f,
            sn * safeAspect, c, 0f,
            0f, 0f, 1f
        )

        // 4) F_inv: horizontal / vertical mirror flip
        val fx = if (s.flipHorizontal) -1f else 1f
        val fy = if (s.flipVertical) -1f else 1f
        val fInv = colMajor(
            fx, 0f, 0f,
            0f, fy, 0f,
            0f, 0f, 1f
        )

        // 5) Q_inv: inverse of 90° clockwise quarter turns in (x right, y down) space
        val qInv = when (s.rotationQuarterTurns) {
            1 -> colMajor(0f, 1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f)  // inv 90° CW: (x_in, y_in) = (y, -x)
            2 -> colMajor(-1f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 1f) // inv 180°
            3 -> colMajor(0f, -1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)  // inv 270° CW: (x_in, y_in) = (-y, x)
            else -> MATRIX_IDENTITY_3X3
        }

        val m1 = mul3x3(pInv, sInv)
        val m2 = mul3x3(rInv, m1)
        val m3 = mul3x3(fInv, m2)
        return mul3x3(qInv, m3)
    }

    /**
     * Fast, 100% deterministic on-device horizon/vertical tilt estimator using Sobel gradient
     * orientation histograms across a coarse grid of [bitmap]. Suggests a subtle straighten angle
     * within `[-10°..+10°]` when strong structural edges exist, or `0°` if already level.
     */
    fun estimateAutoStraightenDegrees(bitmap: Bitmap): Float {
        if (bitmap.isRecycled || bitmap.width < 16 || bitmap.height < 16) return 0f
        val w = bitmap.width
        val h = bitmap.height
        val step = max(2, min(w, h) / 64)
        val bins = FloatArray(41) // -10.0° .. +10.0° in 0.5° increments
        var totalWeight = 0f

        var y = step
        while (y < h - step) {
            var x = step
            while (x < w - step) {
                val lL = pixelLuma(bitmap.getPixel(x - step, y))
                val lR = pixelLuma(bitmap.getPixel(x + step, y))
                val lT = pixelLuma(bitmap.getPixel(x, y - step))
                val lB = pixelLuma(bitmap.getPixel(x, y + step))
                val gx = lR - lL
                val gy = lB - lT
                val mag = sqrt(gx * gx + gy * gy)
                if (mag > 0.08f) {
                    // Edge tangent angle relative to nearest horizontal or vertical axis
                    var deg = Math.toDegrees(atan2(gy.toDouble(), gx.toDouble())).toFloat()
                    // Wrap to [-45..+45] (distance from nearest 90° cardinal axis)
                    while (deg > 45f) deg -= 90f
                    while (deg < -45f) deg += 90f
                    if (abs(deg) <= 10f) {
                        val bin = ((deg + 10f) * 2f).roundToInt().coerceIn(0, 40)
                        bins[bin] += mag
                        totalWeight += mag
                    }
                }
                x += step
            }
            y += step
        }

        if (totalWeight < 1.5f) return 0f
        var bestBin = 20
        var bestScore = -1f
        for (i in 1..39) {
            val smoothed = bins[i - 1] * 0.25f + bins[i] * 0.5f + bins[i + 1] * 0.25f
            if (smoothed > bestScore) {
                bestScore = smoothed
                bestBin = i
            }
        }
        val dominantEdgeDeg = (bestBin * 0.5f) - 10f
        // Only suggest correction if meaningfully tilted (> 0.6°) and well-supported
        if (abs(dominantEdgeDeg) < 0.6f || bestScore < totalWeight * 0.045f) return 0f
        return (-dominantEdgeDeg).coerceIn(-10f, 10f)
    }

    private fun allBoundaryPointsInside(
        params: GeometryTransformParams,
        orientedAspect: Float,
        sourceAspect: Float,
        lensK1: Float,
        scale: Float
    ): Boolean {
        val m = buildInverseHomographyColMajor(params.copy(perspectiveScale = 1f), orientedAspect, scale)
        val steps = 8
        for (i in 0..steps) {
            val t = -1f + (2f * i / steps.toFloat())
            if (!isPointInside(t, -1f, m, lensK1, sourceAspect)) return false
            if (!isPointInside(t, 1f, m, lensK1, sourceAspect)) return false
            if (!isPointInside(-1f, t, m, lensK1, sourceAspect)) return false
            if (!isPointInside(1f, t, m, lensK1, sourceAspect)) return false
        }
        return true
    }

    private fun isPointInside(
        x: Float,
        y: Float,
        m: FloatArray,
        lensK1: Float,
        sourceAspect: Float
    ): Boolean {
        val hx = m[0] * x + m[3] * y + m[6]
        val hy = m[1] * x + m[4] * y + m[7]
        val hw = m[2] * x + m[5] * y + m[8]
        if (!hw.isFinite() || hw <= 0.08f) return false
        val nx = hx / hw
        val ny = hy / hw
        val (sx, sy) = applyRadialLensDistortion(nx, ny, lensK1, sourceAspect)
        return sx.isFinite() && sy.isFinite() && abs(sx) <= 0.999f && abs(sy) <= 0.999f
    }

    private fun applyRadialLensDistortion(
        nx: Float,
        ny: Float,
        lensK1: Float,
        sourceAspect: Float
    ): Pair<Float, Float> {
        if (abs(lensK1) < 0.0001f) return nx to ny
        val safeAsp = if (sourceAspect.isFinite() && sourceAspect > 0.05f) sourceAspect else 1f
        val mx = if (safeAsp >= 1f) nx else (nx * safeAsp)
        val my = if (safeAsp >= 1f) (ny / safeAsp) else ny
        val r2 = (mx * mx + my * my).coerceAtMost(4f)
        val radialScale = (1f + lensK1 * r2).coerceAtLeast(0.25f)
        return (nx * radialScale) to (ny * radialScale)
    }

    private fun colMajor(
        r0c0: Float, r0c1: Float, r0c2: Float,
        r1c0: Float, r1c1: Float, r1c2: Float,
        r2c0: Float, r2c1: Float, r2c2: Float
    ): FloatArray = floatArrayOf(
        r0c0, r1c0, r2c0,
        r0c1, r1c1, r2c1,
        r0c2, r1c2, r2c2
    )

    private fun mul3x3(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (col in 0..2) {
            for (row in 0..2) {
                out[col * 3 + row] =
                    a[0 * 3 + row] * b[col * 3 + 0] +
                    a[1 * 3 + row] * b[col * 3 + 1] +
                    a[2 * 3 + row] * b[col * 3 + 2]
            }
        }
        return out
    }

    private fun pixelLuma(argb: Int): Float {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }
}

private fun sanitizeUnitSigned(value: Float): Float =
    if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
