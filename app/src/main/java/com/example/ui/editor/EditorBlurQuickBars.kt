package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.BokehApertureShape
import com.example.core.imaging.LensBlurMode
import com.example.core.imaging.LensBlurParams
import com.example.core.imaging.MotionBlurMode
import com.example.core.imaging.MotionBlurParams
import com.example.ui.theme.MonoSpecStyle
import kotlin.math.roundToInt

/**
 * Compact docked quick-bar for the 16-bit linear GPU Lens Blur node.
 */
@Composable
fun EditorLensBlurQuickBar(
    params: LensBlurParams,
    onUpdateParams: (LensBlurParams) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = colorScheme.primary

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colorScheme.surfaceContainerLow.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_lens_blur_quick_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.editor_lens_blur_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface
                )
                IconButton(
                    onClick = onReset,
                    modifier = Modifier.testTag("lens_blur_reset_button")
                ) {
                    Icon(
                        Icons.Rounded.RestartAlt,
                        contentDescription = stringResource(R.string.editor_lens_blur_reset),
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Mode & Bokeh shape chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LensBlurMode.entries.forEach { mode ->
                    FilterChip(
                        selected = params.mode == mode,
                        onClick = { onUpdateParams(params.copy(mode = mode)) },
                        label = { Text(mode.displayName, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent.copy(alpha = 0.18f),
                            selectedLabelColor = accent
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("lens_blur_mode_${mode.name.lowercase()}")
                    )
                }
                BokehApertureShape.entries.forEach { shape ->
                    FilterChip(
                        selected = params.shape == shape,
                        onClick = { onUpdateParams(params.copy(shape = shape)) },
                        label = { Text(shape.displayName, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent.copy(alpha = 0.18f),
                            selectedLabelColor = accent
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("lens_blur_shape_${shape.name.lowercase()}")
                    )
                }
            }

            BlurSliderRow(
                label = stringResource(R.string.editor_blur_amount),
                valueText = "${(params.amount * 100f).roundToInt()}%",
                value = params.amount,
                valueRange = 0f..1f,
                onValueChange = { onUpdateParams(params.copy(amount = it)) }
            )
            if (params.mode != LensBlurMode.MASK) {
                BlurSliderRow(
                    label = stringResource(R.string.editor_blur_radius),
                    valueText = "${(params.radius * 100f).roundToInt()}%",
                    value = params.radius,
                    valueRange = 0.05f..0.85f,
                    onValueChange = { onUpdateParams(params.copy(radius = it)) }
                )
                BlurSliderRow(
                    label = stringResource(R.string.editor_blur_transition),
                    valueText = "${(params.transition * 100f).roundToInt()}%",
                    value = params.transition,
                    valueRange = 0.02f..0.80f,
                    onValueChange = { onUpdateParams(params.copy(transition = it)) }
                )
            }
            if (params.mode == LensBlurMode.LINEAR) {
                BlurSliderRow(
                    label = stringResource(R.string.editor_blur_angle),
                    valueText = "${params.angleDeg.roundToInt()}°",
                    value = params.angleDeg,
                    valueRange = 0f..360f,
                    onValueChange = { onUpdateParams(params.copy(angleDeg = it)) }
                )
            }
            BlurSliderRow(
                label = stringResource(R.string.editor_blur_bokeh),
                valueText = "${(params.bokehBrightness * 100f).roundToInt()}%",
                value = params.bokehBrightness,
                valueRange = 0f..1f,
                onValueChange = { onUpdateParams(params.copy(bokehBrightness = it)) }
            )
        }
    }
}

/**
 * Compact docked quick-bar for the 16-bit linear GPU Motion Blur node.
 */
@Composable
fun EditorMotionBlurQuickBar(
    params: MotionBlurParams,
    onUpdateParams: (MotionBlurParams) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = colorScheme.primary

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colorScheme.surfaceContainerLow.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_motion_blur_quick_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.editor_motion_blur_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface
                )
                IconButton(
                    onClick = onReset,
                    modifier = Modifier.testTag("motion_blur_reset_button")
                ) {
                    Icon(
                        Icons.Rounded.RestartAlt,
                        contentDescription = stringResource(R.string.editor_motion_blur_reset),
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MotionBlurMode.entries.forEach { mode ->
                    FilterChip(
                        selected = params.mode == mode,
                        onClick = { onUpdateParams(params.copy(mode = mode)) },
                        label = { Text(mode.displayName, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent.copy(alpha = 0.18f),
                            selectedLabelColor = accent
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("motion_blur_mode_${mode.name.lowercase()}")
                    )
                }
            }

            BlurSliderRow(
                label = stringResource(R.string.editor_blur_strength),
                valueText = "${(params.strength * 100f).roundToInt()}%",
                value = params.strength,
                valueRange = 0f..1f,
                onValueChange = { onUpdateParams(params.copy(strength = it)) }
            )
            BlurSliderRow(
                label = stringResource(R.string.editor_blur_distance),
                valueText = "${(params.distancePct * 100f).roundToInt()}%",
                value = params.distancePct,
                valueRange = 0f..0.12f,
                onValueChange = { onUpdateParams(params.copy(distancePct = it)) }
            )
            if (params.mode == MotionBlurMode.LINEAR) {
                BlurSliderRow(
                    label = stringResource(R.string.editor_blur_angle),
                    valueText = "${params.angleDeg.roundToInt()}°",
                    value = params.angleDeg,
                    valueRange = 0f..360f,
                    onValueChange = { onUpdateParams(params.copy(angleDeg = it)) }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.editor_blur_keep_subject),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
                Switch(
                    checked = params.keepSubject,
                    onCheckedChange = { onUpdateParams(params.copy(keepSubject = it)) },
                    modifier = Modifier.testTag("motion_blur_keep_subject_switch")
                )
            }
        }
    }
}

@Composable
private fun BlurSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.width(66.dp)
        )
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = colorScheme.primary,
                activeTrackColor = colorScheme.primary
            ),
            modifier = Modifier.weight(1f)
        )
        Text(
            text = valueText,
            style = MonoSpecStyle,
            color = colorScheme.primary,
            modifier = Modifier.width(40.dp),
            textAlign = TextAlign.End
        )
    }
}
