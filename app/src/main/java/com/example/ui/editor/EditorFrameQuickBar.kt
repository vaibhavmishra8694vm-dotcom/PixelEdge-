package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.imaging.FrameAspectRatio
import com.example.core.imaging.FrameBorderParams
import com.example.core.imaging.FrameStyle
import com.example.ui.theme.MonoSpecStyle
import kotlin.math.roundToInt

private data class FrameColorChoice(
    val label: String,
    val primaryArgb: Long,
    val secondaryArgb: Long
)

private val frameColorChoices = listOf(
    FrameColorChoice("White", 0xFFFFFFFFL, 0xFFE0E0E0L),
    FrameColorChoice("Cream", 0xFFF4EDE0L, 0xFFC8BCA6L),
    FrameColorChoice("Stone", 0xFFE0DDD5L, 0xFF9E988CL),
    FrameColorChoice("Charcoal", 0xFF222226L, 0xFF707078L),
    FrameColorChoice("Black", 0xFF0A0A0CL, 0xFFD8D8DCL),
    FrameColorChoice("Espresso", 0xFF231814L, 0xFFE2BE94L),
    FrameColorChoice("Terracotta", 0xFFB85A42L, 0xFFF0D7C8L),
    FrameColorChoice("Slate", 0xFF2B3A4AL, 0xFFC2CFDCL)
)

/**
 * Compact docked quick-bar for configuring global procedural Frames & Borders.
 */
@Composable
fun EditorFrameQuickBar(
    params: FrameBorderParams,
    onUpdateParams: (FrameBorderParams) -> Unit,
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
            .testTag("editor_frame_quick_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Header row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.editor_frame_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (params.enabled) params.style.displayName else stringResource(R.string.editor_frame_off),
                        style = MonoSpecStyle,
                        color = if (params.enabled) accent else colorScheme.onSurfaceVariant
                    )
                    IconButton(
                        onClick = onReset,
                        modifier = Modifier.testTag("frame_reset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RestartAlt,
                            contentDescription = stringResource(R.string.editor_frame_reset),
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // Procedural style strip (22 styles)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FrameStyle.entries.forEach { style ->
                    val selected = params.enabled && params.style == style
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) accent.copy(alpha = 0.16f) else colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, if (selected) accent else colorScheme.outlineVariant),
                        modifier = Modifier
                            .width(74.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                onUpdateParams(
                                    params.copy(
                                        enabled = true,
                                        style = style,
                                        borderSizePct = style.defaultBorderPct,
                                        cornerRadiusPct = style.defaultCornerPct,
                                        primaryColorArgb = style.defaultPrimaryArgb,
                                        secondaryColorArgb = style.defaultSecondaryArgb
                                    )
                                )
                            }
                            .testTag("frame_style_${style.name.lowercase()}")
                    ) {
                        Column(
                            modifier = Modifier.padding(5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(if (style.defaultCornerPct > 0.02f) 8.dp else 3.dp))
                                    .background(
                                        if (style.isGradient) {
                                            Brush.linearGradient(
                                                listOf(Color(style.defaultPrimaryArgb), Color(style.defaultSecondaryArgb))
                                            )
                                        } else {
                                            Brush.linearGradient(
                                                listOf(Color(style.defaultPrimaryArgb), Color(style.defaultPrimaryArgb))
                                            )
                                        }
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = Color(style.defaultSecondaryArgb),
                                        shape = RoundedCornerShape(if (style.defaultCornerPct > 0.02f) 8.dp else 3.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(
                                            width = 20.dp,
                                            height = if (style.bottomExtraRatio > 0f) 16.dp else 20.dp
                                        )
                                        .padding(bottom = if (style.bottomExtraRatio > 0f) 3.dp else 0.dp)
                                        .clip(RoundedCornerShape(if (style.defaultCornerPct > 0.02f) 4.dp else 1.dp))
                                        .background(colorScheme.surfaceContainerHighest)
                                )
                            }
                            Text(
                                text = style.displayName,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    lineHeight = 11.sp
                                ),
                                color = if (selected) accent else colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                                maxLines = 2
                            )
                        }
                    }
                }
            }

            // Aspect ratio presets
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.editor_frame_ratio),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
                FrameAspectRatio.entries.forEach { ratio ->
                    val selected = params.aspectRatio == ratio
                    FilterChip(
                        selected = selected,
                        onClick = { onUpdateParams(params.copy(enabled = true, aspectRatio = ratio)) },
                        label = {
                            Text(ratio.displayName, style = MaterialTheme.typography.labelSmall)
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent.copy(alpha = 0.18f),
                            selectedLabelColor = colorScheme.onSurface
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("frame_ratio_${ratio.name.lowercase()}")
                    )
                }
            }

            // Border size, padding, corner radius sliders
            FrameSliderRow(
                label = stringResource(R.string.editor_frame_size),
                valueText = "${(params.borderSizePct * 100f).roundToInt()}%",
                value = params.borderSizePct,
                valueRange = 0f..FrameBorderParams.MAX_BORDER_PCT,
                testTag = "frame_size_slider",
                onValueChange = { onUpdateParams(params.copy(enabled = true, borderSizePct = it)) }
            )
            FrameSliderRow(
                label = stringResource(R.string.editor_frame_padding),
                valueText = "${(params.paddingPct * 100f).roundToInt()}%",
                value = params.paddingPct,
                valueRange = 0f..FrameBorderParams.MAX_PADDING_PCT,
                testTag = "frame_padding_slider",
                onValueChange = { onUpdateParams(params.copy(enabled = true, paddingPct = it)) }
            )
            FrameSliderRow(
                label = stringResource(R.string.editor_frame_corners),
                valueText = "${(params.cornerRadiusPct * 100f).roundToInt()}%",
                value = params.cornerRadiusPct,
                valueRange = 0f..FrameBorderParams.MAX_CORNER_PCT,
                testTag = "frame_corners_slider",
                onValueChange = { onUpdateParams(params.copy(enabled = true, cornerRadiusPct = it)) }
            )

            // Color swatches
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.editor_frame_color),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
                frameColorChoices.forEach { choice ->
                    val isSelected = params.primaryColorArgb == choice.primaryArgb
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable {
                                onUpdateParams(
                                    params.copy(
                                        enabled = true,
                                        primaryColorArgb = choice.primaryArgb,
                                        secondaryColorArgb = choice.secondaryArgb
                                    )
                                )
                            }
                            .testTag("frame_color_${choice.label.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(choice.primaryArgb))
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) accent else colorScheme.outline,
                                    shape = CircleShape
                                )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FrameSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    testTag: String,
    onValueChange: (Float) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.width(62.dp)
        )
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = colorScheme.primary,
                activeTrackColor = colorScheme.primary,
                inactiveTrackColor = colorScheme.surfaceContainerHighest
            ),
            modifier = Modifier
                .weight(1f)
                .testTag(testTag)
        )
        Text(
            text = valueText,
            style = MonoSpecStyle,
            color = colorScheme.primary,
            modifier = Modifier.width(38.dp),
            textAlign = TextAlign.End
        )
    }
}
