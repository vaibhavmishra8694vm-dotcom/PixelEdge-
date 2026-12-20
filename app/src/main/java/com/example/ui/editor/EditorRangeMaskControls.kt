package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Compact darkroom controls rendered inside [EditorMaskFloatingBar] when editing a
 * dual-ramp [MaskComponent.LuminanceRange] or perceptual OKLab [MaskComponent.ColorRange] mask.
 */
@Composable
fun LuminanceRangeMaskControls(
    component: MaskComponent.LuminanceRange?,
    onApplyPreset: (MaskComponent.LuminanceRange) -> Unit,
    onUpdateRange: ((MaskComponent.LuminanceRange) -> MaskComponent.LuminanceRange) -> Unit
) {
    val c = (component ?: MaskComponent.LuminanceRange.highlightsPreset()).sanitized()
    val accent = MaterialTheme.colorScheme.primary
    val activeBand = when {
        c.minLuminance <= 0.05f && c.maxLuminance <= 0.45f -> 0
        c.minLuminance >= 0.20f && c.maxLuminance <= 0.80f -> 1
        c.minLuminance >= 0.50f && c.maxLuminance >= 0.95f -> 2
        else -> -1
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.testTag("mask_luma_range_controls")
    ) {
        RangePresetPill(
            label = stringResource(R.string.editor_mask_luma_shadows),
            selected = activeBand == 0,
            accentColor = accent,
            onClick = { onApplyPreset(MaskComponent.LuminanceRange.shadowsPreset()) },
            modifier = Modifier.testTag("mask_luma_preset_shadows")
        )
        RangePresetPill(
            label = stringResource(R.string.editor_mask_luma_midtones),
            selected = activeBand == 1,
            accentColor = accent,
            onClick = { onApplyPreset(MaskComponent.LuminanceRange.midtonesPreset()) },
            modifier = Modifier.testTag("mask_luma_preset_midtones")
        )
        RangePresetPill(
            label = stringResource(R.string.editor_mask_luma_highlights),
            selected = activeBand == 2,
            accentColor = accent,
            onClick = { onApplyPreset(MaskComponent.LuminanceRange.highlightsPreset()) },
            modifier = Modifier.testTag("mask_luma_preset_highlights")
        )

        // Compact tonal zone visualizer pill
        TonalWindowPreviewBar(
            comp = c,
            accentColor = accent,
            modifier = Modifier
                .width(74.dp)
                .height(22.dp)
                .testTag("mask_luma_window_bar")
        )

        RangeValueStepper(
            label = stringResource(R.string.editor_mask_luma_min),
            valueText = "${(c.minLuminance * 100f).roundToInt()}%",
            onDecrement = {
                onUpdateRange { cur ->
                    val nextMin = (cur.minLuminance - 0.08f).coerceIn(0f, (cur.maxLuminance - 0.04f).coerceAtLeast(0f))
                    val nextLow = if (nextMin <= 0.01f) 0f else cur.lowFeather.coerceAtLeast(0.10f)
                    cur.copy(minLuminance = nextMin, lowFeather = nextLow)
                }
            },
            onIncrement = {
                onUpdateRange { cur ->
                    val nextMin = (cur.minLuminance + 0.08f).coerceIn(0f, (cur.maxLuminance - 0.04f).coerceAtLeast(0f))
                    cur.copy(minLuminance = nextMin, lowFeather = cur.lowFeather.coerceAtLeast(0.10f))
                }
            },
            tagPrefix = "mask_luma_min"
        )

        RangeValueStepper(
            label = stringResource(R.string.editor_mask_luma_max),
            valueText = "${(c.maxLuminance * 100f).roundToInt()}%",
            onDecrement = {
                onUpdateRange { cur ->
                    val nextMax = (cur.maxLuminance - 0.08f).coerceIn((cur.minLuminance + 0.04f).coerceAtMost(1f), 1f)
                    cur.copy(maxLuminance = nextMax, highFeather = cur.highFeather.coerceAtLeast(0.10f))
                }
            },
            onIncrement = {
                onUpdateRange { cur ->
                    val nextMax = (cur.maxLuminance + 0.08f).coerceIn((cur.minLuminance + 0.04f).coerceAtMost(1f), 1f)
                    val nextHigh = if (nextMax >= 0.99f) 0f else cur.highFeather.coerceAtLeast(0.10f)
                    cur.copy(maxLuminance = nextMax, highFeather = nextHigh)
                }
            },
            tagPrefix = "mask_luma_max"
        )

        val avgFeather = ((c.lowFeather + c.highFeather) * 0.5f).takeIf { it > 0.001f } ?: c.feather
        RangeValueStepper(
            label = stringResource(R.string.editor_mask_feather),
            valueText = "${(avgFeather * 100f).roundToInt()}%",
            onDecrement = {
                onUpdateRange { cur ->
                    val nextLow = if (cur.minLuminance > 0.01f || cur.lowFeather > 0.01f) {
                        (cur.lowFeather - 0.06f).coerceIn(0.02f, 0.65f)
                    } else 0f
                    val nextHigh = if (cur.maxLuminance < 0.99f || cur.highFeather > 0.01f) {
                        (cur.highFeather - 0.06f).coerceIn(0.02f, 0.65f)
                    } else 0f
                    cur.copy(
                        feather = (cur.feather - 0.08f).coerceIn(MaskComponent.MIN_FEATHER, 1f),
                        lowFeather = nextLow,
                        highFeather = nextHigh
                    )
                }
            },
            onIncrement = {
                onUpdateRange { cur ->
                    val nextLow = if (cur.minLuminance > 0.01f || cur.lowFeather > 0.01f) {
                        (cur.lowFeather + 0.06f).coerceIn(0.02f, 0.65f)
                    } else 0f
                    val nextHigh = if (cur.maxLuminance < 0.99f || cur.highFeather > 0.01f) {
                        (cur.highFeather + 0.06f).coerceIn(0.02f, 0.65f)
                    } else 0f
                    cur.copy(
                        feather = (cur.feather + 0.08f).coerceIn(MaskComponent.MIN_FEATHER, 1f),
                        lowFeather = nextLow,
                        highFeather = nextHigh
                    )
                }
            },
            tagPrefix = "mask_luma_feather"
        )
    }
}

@Composable
fun ColorRangeMaskControls(
    component: MaskComponent.ColorRange?,
    onUpdateRange: ((MaskComponent.ColorRange) -> MaskComponent.ColorRange) -> Unit
) {
    val c = (component ?: MaskComponent.ColorRange()).sanitized()
    val swatchColor = Color(
        red = MaskEngine.linearChannelToSrgb(c.targetR).coerceIn(0f, 1f),
        green = MaskEngine.linearChannelToSrgb(c.targetG).coerceIn(0f, 1f),
        blue = MaskEngine.linearChannelToSrgb(c.targetB).coerceIn(0f, 1f),
        alpha = 1f
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.testTag("mask_color_range_controls")
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(swatchColor)
                )
                Icon(
                    imageVector = Icons.Rounded.Colorize,
                    contentDescription = stringResource(R.string.editor_mask_color_sample),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        RangeValueStepper(
            label = stringResource(R.string.editor_mask_color_tolerance),
            valueText = "${(c.colorTolerance * 100f).roundToInt()}%",
            onDecrement = {
                onUpdateRange { cur -> cur.copy(colorTolerance = cur.colorTolerance - 0.04f) }
            },
            onIncrement = {
                onUpdateRange { cur -> cur.copy(colorTolerance = cur.colorTolerance + 0.04f) }
            },
            tagPrefix = "mask_color_tol"
        )

        RangeValueStepper(
            label = stringResource(R.string.editor_mask_color_smooth),
            valueText = "${(c.smoothness * 100f).roundToInt()}%",
            onDecrement = {
                onUpdateRange { cur -> cur.copy(smoothness = cur.smoothness - 0.10f) }
            },
            onIncrement = {
                onUpdateRange { cur -> cur.copy(smoothness = cur.smoothness + 0.10f) }
            },
            tagPrefix = "mask_color_smooth"
        )

        RangeValueStepper(
            label = stringResource(R.string.editor_mask_color_luma_link),
            valueText = "${(c.lumaWeight * 100f).roundToInt()}%",
            onDecrement = {
                onUpdateRange { cur -> cur.copy(lumaWeight = cur.lumaWeight - 0.10f) }
            },
            onIncrement = {
                onUpdateRange { cur -> cur.copy(lumaWeight = cur.lumaWeight + 0.10f) }
            },
            tagPrefix = "mask_color_luma"
        )
    }
}

@Composable
private fun TonalWindowPreviewBar(
    comp: MaskComponent.LuminanceRange,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val studioColors = LocalStudioColors.current
    val midTone = studioColors.swatchBlack.copy(alpha = 0.5f)
    Surface(
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
    ) {
        Canvas(modifier = Modifier) {
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(studioColors.swatchBlack, midTone, studioColors.swatchWhite)
                )
            )
            val loStart = (comp.minLuminance - comp.lowFeather).coerceIn(0f, 1f) * size.width
            val loEnd = comp.minLuminance.coerceIn(0f, 1f) * size.width
            val hiStart = comp.maxLuminance.coerceIn(0f, 1f) * size.width
            val hiEnd = (comp.maxLuminance + comp.highFeather).coerceIn(0f, 1f) * size.width

            if (hiStart > loEnd) {
                drawRect(
                    color = accentColor.copy(alpha = 0.58f),
                    topLeft = Offset(loEnd, 0f),
                    size = Size((hiStart - loEnd).coerceAtLeast(2f), size.height)
                )
            }
            if (loEnd > loStart) {
                drawRect(
                    color = accentColor.copy(alpha = 0.28f),
                    topLeft = Offset(loStart, 0f),
                    size = Size(abs(loEnd - loStart), size.height)
                )
            }
            if (hiEnd > hiStart) {
                drawRect(
                    color = accentColor.copy(alpha = 0.28f),
                    topLeft = Offset(hiStart, 0f),
                    size = Size(abs(hiEnd - hiStart), size.height)
                )
            }
        }
    }
}

@Composable
private fun RangePresetPill(
    label: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) accentColor.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, if (selected) accentColor else MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.minimumInteractiveComponentSize()
    ) {
        Text(
            text = label,
            style = MonoBadgeStyle,
            color = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun RangeValueStepper(
    label: String,
    valueText: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    tagPrefix: String
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onDecrement)
                .testTag("${tagPrefix}_dec"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Remove,
                contentDescription = stringResource(R.string.action_decrease_param, label),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(14.dp)
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 2.dp)
        ) {
            Text(
                text = label,
                style = MonoBadgeStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = valueText,
                style = MonoBadgeStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onIncrement)
                .testTag("${tagPrefix}_inc"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = stringResource(R.string.action_increase_param, label),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
