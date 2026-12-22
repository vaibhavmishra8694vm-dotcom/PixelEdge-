package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.CropAspectRatio
import com.example.core.imaging.GeometryTransformParams
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale

/**
 * Compact 2-tier translucent geometry quick strip floated cleanly above the bottom bar
 * ONLY when [com.example.core.graph.EditNodeKind.CROP_TRANSFORM] is selected.
 * Keeps Straighten, Vertical/Horizontal Perspective, and Lens Distortion on Snapseed canvas swipes
 * while exposing 1-tap Rotate 90°, Flip H/V, Aspect Ratio presets, Swap Orientation, Auto-Fit,
 * and Live Crop Preview without bulky slider stacks.
 */
@Composable
fun EditorGeometryQuickBar(
    params: GeometryTransformParams,
    showCropFrameOverlay: Boolean,
    isPerspectiveMode: Boolean = false,
    onRotate90: () -> Unit,
    onToggleFlipH: () -> Unit,
    onToggleFlipV: () -> Unit,
    onSelectAspectRatio: (CropAspectRatio) -> Unit,
    onSwapAspectOrientation: () -> Unit,
    onToggleAutoCropFraming: () -> Unit,
    onToggleCropFrameOverlay: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current

    Column(
        modifier = modifier
            .widthIn(max = 560.dp)
            .testTag("editor_geometry_quick_bar"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (isPerspectiveMode) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = studioColors.overlaySurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.editor_perspective_hint),
                        style = MonoBadgeStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    GeometryActionChip(
                        icon = Icons.Rounded.CropFree,
                        label = stringResource(R.string.editor_geom_auto_fit),
                        contentDesc = stringResource(R.string.editor_geom_auto_fit_desc),
                        active = params.autoCropFraming,
                        onClick = onToggleAutoCropFraming,
                        tag = "geom_auto_fit_button"
                    )
                }
            }
            return@Column
        }

        // Row 1: Rotate 90°, Flip H, Flip V, Swap Aspect, Auto-Fit, Preview/Edit Frame
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = studioColors.overlaySurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GeometryActionChip(
                    icon = Icons.AutoMirrored.Rounded.RotateRight,
                    label = "${params.rotationQuarterTurns * 90}°",
                    contentDesc = stringResource(R.string.editor_geom_rotate_90),
                    active = params.rotationQuarterTurns != 0,
                    onClick = onRotate90,
                    tag = "geom_rotate_90_button"
                )
                GeometryActionChip(
                    icon = Icons.Rounded.Flip,
                    label = stringResource(R.string.editor_geom_flip_h),
                    contentDesc = stringResource(R.string.editor_geom_flip_h_desc),
                    active = params.flipHorizontal,
                    onClick = onToggleFlipH,
                    tag = "geom_flip_h_button"
                )
                GeometryActionChip(
                    icon = Icons.Rounded.Flip,
                    label = stringResource(R.string.editor_geom_flip_v),
                    contentDesc = stringResource(R.string.editor_geom_flip_v_desc),
                    active = params.flipVertical,
                    iconRotation = 90f,
                    onClick = onToggleFlipV,
                    tag = "geom_flip_v_button"
                )
                if (params.aspectRatio != CropAspectRatio.FREE &&
                    params.aspectRatio != CropAspectRatio.SQUARE_1_1
                ) {
                    GeometryActionChip(
                        icon = Icons.Rounded.SwapHoriz,
                        label = stringResource(R.string.editor_geom_swap_aspect),
                        contentDesc = stringResource(R.string.editor_geom_swap_aspect_desc),
                        active = params.aspectSwapped,
                        onClick = onSwapAspectOrientation,
                        tag = "geom_swap_aspect_button"
                    )
                }
                GeometryActionChip(
                    icon = Icons.Rounded.CropFree,
                    label = stringResource(R.string.editor_geom_auto_fit),
                    contentDesc = stringResource(R.string.editor_geom_auto_fit_desc),
                    active = params.autoCropFraming,
                    onClick = onToggleAutoCropFraming,
                    tag = "geom_auto_fit_button"
                )
                GeometryActionChip(
                    icon = if (showCropFrameOverlay) Icons.Rounded.Visibility else Icons.Rounded.Crop,
                    label = if (showCropFrameOverlay) {
                        stringResource(R.string.editor_geom_preview_crop)
                    } else {
                        stringResource(R.string.editor_geom_edit_frame)
                    },
                    contentDesc = stringResource(R.string.editor_geom_toggle_frame_desc),
                    active = !showCropFrameOverlay,
                    onClick = onToggleCropFrameOverlay,
                    tag = "geom_toggle_crop_preview_button"
                )
            }
        }

        // Row 2: Aspect ratio chips (Free, Original, 1:1, 4:3, 3:2, 16:9, 5:4)
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = studioColors.overlaySurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CropAspectRatio.entries.forEach { ratio ->
                    val active = ratio == params.aspectRatio
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (active) accent.copy(alpha = 0.28f) else Color.Transparent,
                        border = BorderStroke(1.dp, if (active) accent else Color.Transparent),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onSelectAspectRatio(ratio) }
                            .testTag("geom_aspect_${ratio.name.lowercase(Locale.US)}")
                    ) {
                        Text(
                            text = ratio.label(params.aspectSwapped),
                            style = MonoBadgeStyle,
                            color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GeometryActionChip(
    icon: ImageVector,
    label: String,
    contentDesc: String,
    active: Boolean,
    onClick: () -> Unit,
    tag: String,
    iconRotation: Float = 0f
) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (active) accent.copy(alpha = 0.24f) else Color.Transparent,
        border = BorderStroke(1.dp, if (active) accent.copy(alpha = 0.8f) else Color.Transparent),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .testTag(tag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDesc,
                tint = if (active) accent else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .size(15.dp)
                    .rotate(iconRotation)
            )
            Text(
                text = label,
                style = MonoBadgeStyle,
                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
