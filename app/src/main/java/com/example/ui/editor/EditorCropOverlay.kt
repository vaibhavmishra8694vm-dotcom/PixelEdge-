package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.CropDragHandle
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.NormalizedCropRect
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Interactive non-destructive on-canvas crop overlay rendered directly over the oriented,
 * straightened, perspective-corrected studio frame.
 *
 * Uses dedicated 48dp handle touch targets on the 4 corners, 4 edges, and (when cropped) center
 * move grip so dragging anywhere else on the photo continues driving Snapseed vertical/horizontal
 * swipe gestures (Straighten, Perspective, Lens Distortion) and 2-finger pinch-zoom seamlessly.
 */
@Composable
fun EditorCropOverlay(
    params: GeometryTransformParams,
    sourceFullWidth: Int,
    sourceFullHeight: Int,
    viewport: CanvasViewportState,
    onCropRectChanged: (NormalizedCropRect) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current
    val photoScrim = studioColors.photoScrim
    val photoOnScrim = studioColors.photoOnScrim
    val photoBorder = studioColors.photoBorder

    val (orientedW, orientedH) = GeometryTransformEngine.computeOrientedDimensions(
        inputWidth = sourceFullWidth,
        inputHeight = sourceFullHeight,
        rotationQuarterTurns = params.rotationQuarterTurns
    )
    val orientedAspect = orientedW.toFloat() / orientedH.coerceAtLeast(1).toFloat()

    var activeHandle by remember { mutableStateOf<CropDragHandle?>(null) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("editor_crop_overlay")
    ) {
        val canvasW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val canvasH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val viewportAspect = canvasW / canvasH

        // Exact aspect-fit math matching DISPLAY_VIEWPORT_VERTEX_SHADER
        val fitScaleX = if (orientedAspect > viewportAspect) 1f else (orientedAspect / viewportAspect)
        val fitScaleY = if (orientedAspect > viewportAspect) (viewportAspect / orientedAspect) else 1f
        val imgW = (canvasW * fitScaleX * viewport.scale).coerceAtLeast(24f)
        val imgH = (canvasH * fitScaleY * viewport.scale).coerceAtLeast(24f)
        val imgLeft = (canvasW - imgW) * 0.5f + viewport.panX
        val imgTop = (canvasH - imgH) * 0.5f + viewport.panY

        val crop = params.cropRect.sanitized()
        val cropLeftPx = imgLeft + crop.left * imgW
        val cropTopPx = imgTop + crop.top * imgH
        val cropRightPx = imgLeft + crop.right * imgW
        val cropBottomPx = imgTop + crop.bottom * imgH
        val cropWidthPx = (cropRightPx - cropLeftPx).coerceAtLeast(16f)
        val cropHeightPx = (cropBottomPx - cropTopPx).coerceAtLeast(16f)

        val latestParams = rememberUpdatedState(params)
        val latestOnCropChanged = rememberUpdatedState(onCropRectChanged)
        val latestImgSize = rememberUpdatedState(Size(imgW, imgH))
        val latestOrientedAspect = rememberUpdatedState(orientedAspect)

        // Dimmed outside scrim + rule-of-thirds grid + L-bracket corner & edge handles
        Canvas(modifier = Modifier.fillMaxSize()) {
            val scrim = photoScrim
            // 4 scrim bands around the crop rect
            if (cropTopPx > 0f) {
                drawRect(scrim, Offset(0f, 0f), Size(size.width, cropTopPx.coerceAtLeast(0f)))
            }
            if (cropBottomPx < size.height) {
                drawRect(
                    scrim,
                    Offset(0f, cropBottomPx),
                    Size(size.width, (size.height - cropBottomPx).coerceAtLeast(0f))
                )
            }
            if (cropLeftPx > 0f) {
                drawRect(
                    scrim,
                    Offset(0f, cropTopPx),
                    Size(cropLeftPx.coerceAtLeast(0f), cropHeightPx)
                )
            }
            if (cropRightPx < size.width) {
                drawRect(
                    scrim,
                    Offset(cropRightPx, cropTopPx),
                    Size((size.width - cropRightPx).coerceAtLeast(0f), cropHeightPx)
                )
            }

            // Crisp border
            val borderColor = if (activeHandle != null) accent else photoOnScrim
            drawRect(
                color = borderColor,
                topLeft = Offset(cropLeftPx, cropTopPx),
                size = Size(cropWidthPx, cropHeightPx),
                style = Stroke(width = with(density) { 1.25.dp.toPx() })
            )

            // Rule-of-thirds grid inside crop frame
            val gridAlpha = if (activeHandle != null) 0.42f else 0.22f
            val gridColor = photoOnScrim.copy(alpha = gridAlpha)
            val gridStroke = with(density) { 0.85.dp.toPx() }
            for (i in 1..2) {
                val gx = cropLeftPx + cropWidthPx * (i / 3f)
                val gy = cropTopPx + cropHeightPx * (i / 3f)
                drawLine(gridColor, Offset(gx, cropTopPx), Offset(gx, cropBottomPx), strokeWidth = gridStroke)
                drawLine(gridColor, Offset(cropLeftPx, gy), Offset(cropRightPx, gy), strokeWidth = gridStroke)
            }

            // Precision L-bracket corner handles
            val arm = with(density) { 20.dp.toPx() }.coerceAtMost(minOf(cropWidthPx, cropHeightPx) * 0.35f)
            val bracketStroke = with(density) { 3.dp.toPx() }
            val bracketColor = if (activeHandle != null) accent else photoOnScrim

            // Top-Left
            drawLine(bracketColor, Offset(cropLeftPx, cropTopPx), Offset(cropLeftPx + arm, cropTopPx), bracketStroke, StrokeCap.Square)
            drawLine(bracketColor, Offset(cropLeftPx, cropTopPx), Offset(cropLeftPx, cropTopPx + arm), bracketStroke, StrokeCap.Square)
            // Top-Right
            drawLine(bracketColor, Offset(cropRightPx, cropTopPx), Offset(cropRightPx - arm, cropTopPx), bracketStroke, StrokeCap.Square)
            drawLine(bracketColor, Offset(cropRightPx, cropTopPx), Offset(cropRightPx, cropTopPx + arm), bracketStroke, StrokeCap.Square)
            // Bottom-Left
            drawLine(bracketColor, Offset(cropLeftPx, cropBottomPx), Offset(cropLeftPx + arm, cropBottomPx), bracketStroke, StrokeCap.Square)
            drawLine(bracketColor, Offset(cropLeftPx, cropBottomPx), Offset(cropLeftPx, cropBottomPx - arm), bracketStroke, StrokeCap.Square)
            // Bottom-Right
            drawLine(bracketColor, Offset(cropRightPx, cropBottomPx), Offset(cropRightPx - arm, cropBottomPx), bracketStroke, StrokeCap.Square)
            drawLine(bracketColor, Offset(cropRightPx, cropBottomPx), Offset(cropRightPx, cropBottomPx - arm), bracketStroke, StrokeCap.Square)

            // Mid-edge grip ticks
            val midArm = with(density) { 12.dp.toPx() }.coerceAtMost(minOf(cropWidthPx, cropHeightPx) * 0.2f)
            val cx = (cropLeftPx + cropRightPx) * 0.5f
            val cy = (cropTopPx + cropBottomPx) * 0.5f
            drawLine(bracketColor, Offset(cx - midArm, cropTopPx), Offset(cx + midArm, cropTopPx), bracketStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(cx - midArm, cropBottomPx), Offset(cx + midArm, cropBottomPx), bracketStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(cropLeftPx, cy - midArm), Offset(cropLeftPx, cy + midArm), bracketStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(cropRightPx, cy - midArm), Offset(cropRightPx, cy + midArm), bracketStroke, StrokeCap.Round)
        }

        // Compact live dimension & aspect pill anchored cleanly to the crop box
        val cropPxW = (orientedW * crop.width).roundToInt().coerceAtLeast(1)
        val cropPxH = (orientedH * crop.height).roundToInt().coerceAtLeast(1)
        val badgeText = "${params.aspectRatio.label(params.aspectSwapped)} • ${cropPxW}×${cropPxH}px"
        val badgeY = (cropTopPx + with(density) { 10.dp.toPx() }).roundToInt()
            .coerceIn(0, (canvasH - with(density) { 32.dp.toPx() }).roundToInt().coerceAtLeast(0))
        val badgeCenterX = ((cropLeftPx + cropRightPx) * 0.5f).roundToInt()

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = photoScrim.copy(alpha = 0.82f),
            border = BorderStroke(1.dp, if (activeHandle != null) accent else photoBorder),
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = (badgeCenterX - with(density) { 78.dp.toPx() }.roundToInt())
                            .coerceIn(8, (canvasW - with(density) { 164.dp.toPx() }).roundToInt().coerceAtLeast(8)),
                        y = badgeY
                    )
                }
                .testTag("editor_crop_dimensions_badge")
        ) {
            Text(
                text = badgeText,
                style = MonoBadgeStyle,
                color = photoOnScrim,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }

        // 48dp accessible hit targets for the 4 corners and 4 edges
        val handleHalfPx = with(density) { 24.dp.toPx() }
        val handlePositions = listOf(
            CropDragHandle.TOP_LEFT to Offset(cropLeftPx, cropTopPx),
            CropDragHandle.TOP_RIGHT to Offset(cropRightPx, cropTopPx),
            CropDragHandle.BOTTOM_LEFT to Offset(cropLeftPx, cropBottomPx),
            CropDragHandle.BOTTOM_RIGHT to Offset(cropRightPx, cropBottomPx),
            CropDragHandle.TOP to Offset((cropLeftPx + cropRightPx) * 0.5f, cropTopPx),
            CropDragHandle.BOTTOM to Offset((cropLeftPx + cropRightPx) * 0.5f, cropBottomPx),
            CropDragHandle.LEFT to Offset(cropLeftPx, (cropTopPx + cropBottomPx) * 0.5f),
            CropDragHandle.RIGHT to Offset(cropRightPx, (cropTopPx + cropBottomPx) * 0.5f)
        )

        handlePositions.forEach { (handle, pos) ->
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            x = (pos.x - handleHalfPx).roundToInt(),
                            y = (pos.y - handleHalfPx).roundToInt()
                        )
                    }
                    .size(48.dp)
                    .pointerInput(handle) {
                        var startRect = NormalizedCropRect.FULL
                        var totalDx = 0f
                        var totalDy = 0f
                        detectDragGestures(
                            onDragStart = {
                                activeHandle = handle
                                startRect = latestParams.value.cropRect.sanitized()
                                totalDx = 0f
                                totalDy = 0f
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                            onDragEnd = { activeHandle = null },
                            onDragCancel = { activeHandle = null },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                totalDx += dragAmount.x
                                totalDy += dragAmount.y
                                val sz = latestImgSize.value
                                val updated = GeometryTransformEngine.applyCropHandleDrag(
                                    startRect = startRect,
                                    handle = handle,
                                    deltaNormX = totalDx / sz.width.coerceAtLeast(1f),
                                    deltaNormY = totalDy / sz.height.coerceAtLeast(1f),
                                    aspectRatio = latestParams.value.aspectRatio,
                                    swapped = latestParams.value.aspectSwapped,
                                    orientedAspect = latestOrientedAspect.value
                                )
                                latestOnCropChanged.value(updated)
                            }
                        )
                    }
                    .testTag("crop_handle_${handle.name.lowercase(Locale.US)}")
            )
        }

        // Center crop-move grip shown ONLY when the frame is cropped smaller than full-frame
        if (!crop.isFullFrame()) {
            val centerX = (cropLeftPx + cropRightPx) * 0.5f
            val centerY = (cropTopPx + cropBottomPx) * 0.5f
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .offset {
                        IntOffset(
                            x = (centerX - handleHalfPx).roundToInt(),
                            y = (centerY - handleHalfPx).roundToInt()
                        )
                    }
                    .size(48.dp)
                    .pointerInput(CropDragHandle.MOVE_CENTER) {
                        var startRect = NormalizedCropRect.FULL
                        var totalDx = 0f
                        var totalDy = 0f
                        detectDragGestures(
                            onDragStart = {
                                activeHandle = CropDragHandle.MOVE_CENTER
                                startRect = latestParams.value.cropRect.sanitized()
                                totalDx = 0f
                                totalDy = 0f
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                            onDragEnd = { activeHandle = null },
                            onDragCancel = { activeHandle = null },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                totalDx += dragAmount.x
                                totalDy += dragAmount.y
                                val sz = latestImgSize.value
                                val updated = GeometryTransformEngine.applyCropHandleDrag(
                                    startRect = startRect,
                                    handle = CropDragHandle.MOVE_CENTER,
                                    deltaNormX = totalDx / sz.width.coerceAtLeast(1f),
                                    deltaNormY = totalDy / sz.height.coerceAtLeast(1f),
                                    aspectRatio = latestParams.value.aspectRatio,
                                    swapped = latestParams.value.aspectSwapped,
                                    orientedAspect = latestOrientedAspect.value
                                )
                                latestOnCropChanged.value(updated)
                            }
                        )
                    }
                    .testTag("crop_handle_move_center")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .background(photoScrim.copy(alpha = 0.75f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenWith,
                        contentDescription = stringResource(R.string.editor_crop_move_frame),
                        tint = if (activeHandle == CropDragHandle.MOVE_CENTER) accent else photoOnScrim,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}
