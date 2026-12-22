package com.example.ui.editor

import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.core.imaging.DoubleExposureParams
import kotlin.math.min

/**
 * Interactive transform overlay for Double Exposure:
 * - 1-finger drag moves the second photo
 * - 2-finger pinch scales and rotates the second photo
 */
@Composable
internal fun EditorDoubleExposureOverlay(
    params: DoubleExposureParams,
    displayedImageAspect: Float,
    onUpdateParams: (DoubleExposureParams) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestParams by rememberUpdatedState(params)
    val latestCallback by rememberUpdatedState(onUpdateParams)
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .testTag("double_exposure_transform_overlay")
            .pointerInput(params.hasAsset, displayedImageAspect) {
                if (!params.hasAsset) return@pointerInput
                detectTransformGestures { _, pan, zoom, rotation ->
                    val w = boxSize.width.toFloat().coerceAtLeast(1f)
                    val h = boxSize.height.toFloat().coerceAtLeast(1f)
                    val boxAspect = w / h
                    val imgAspect = displayedImageAspect.coerceIn(0.05f, 20f)
                    val (dispW, dispH) = if (imgAspect >= boxAspect) {
                        w to (w / imgAspect)
                    } else {
                        (h * imgAspect) to h
                    }
                    val cur = latestParams
                    val nextCenterX = (cur.centerX + pan.x / dispW.coerceAtLeast(1f)).coerceIn(-1.5f, 2.5f)
                    val nextCenterY = (cur.centerY + pan.y / dispH.coerceAtLeast(1f)).coerceIn(-1.5f, 2.5f)
                    val nextScale = (cur.scale * zoom).coerceIn(0.1f, 8.0f)
                    val nextRot = (((cur.rotationDeg + rotation) % 360f) + 540f) % 360f - 180f
                    val changed = nextCenterX != cur.centerX ||
                        nextCenterY != cur.centerY ||
                        nextScale != cur.scale ||
                        nextRot != cur.rotationDeg
                    if (changed && min(dispW, dispH) > 1f) {
                        latestCallback(
                            cur.copy(
                                centerX = nextCenterX,
                                centerY = nextCenterY,
                                scale = nextScale,
                                rotationDeg = nextRot
                            )
                        )
                    }
                }
            }
    )
}
