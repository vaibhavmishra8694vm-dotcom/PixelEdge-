package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.CanvasExpandEngine
import com.example.core.imaging.ExpandAspectPreset
import com.example.core.imaging.ExpandFillMode
import com.example.core.imaging.ExpandParams

private val EXPAND_COLOR_SWATCHES = listOf(
    0xFFFFFFFF.toInt(),
    0xFF141418.toInt(),
    0xFF2B2D36.toInt(),
    0xFFEAE5DC.toInt(),
    0xFF1D3557.toInt(),
    0xFF5C4033.toInt()
)

/**
 * Compact Canvas Expand control bar with aspect ratio chips, 4 fill mode boxes
 * (Smart fill, Mirror, Blur edge, Color), average-border color toggle + swatches,
 * honest Smart fill hint, progress/cancel pill, and Apply action.
 */
@Composable
internal fun EditorExpandBar(
    params: ExpandParams,
    sourceWidth: Int,
    sourceHeight: Int,
    isComputingSmartFill: Boolean,
    smartFillProgress: Float,
    onUpdateParams: (ExpandParams) -> Unit,
    onCancelSmartFill: () -> Unit,
    onReset: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier
) {
    val layout = CanvasExpandEngine.computeExpandedSize(sourceWidth, sourceHeight, params)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("expand_tool_bar")
    ) {
        Column(
            modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            R.string.editor_expand_size_readout,
                            layout.newW,
                            layout.newH
                        ) + if (layout.wasClamped) " • " + stringResource(R.string.editor_expand_clamped) else "",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (params.fillMode == ExpandFillMode.SMART) {
                        Text(
                            text = stringResource(R.string.editor_expand_smart_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (isComputingSmartFill) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        CircularProgressIndicator(
                            progress = { smartFillProgress.coerceIn(0.05f, 1f) },
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        TextButton(
                            onClick = onCancelSmartFill,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("expand_cancel_button")
                        ) {
                            Text(stringResource(R.string.editor_expand_cancel))
                        }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = onReset,
                            enabled = !params.isNeutral,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("expand_reset_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.editor_expand_reset),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Button(
                            onClick = onApply,
                            enabled = !params.isNeutral,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("expand_apply_button")
                        ) {
                            Text(stringResource(R.string.editor_expand_apply), maxLines = 1)
                        }
                    }
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.testTag("expand_aspect_strip")
            ) {
                items(ExpandAspectPreset.entries, key = { it.name }) { preset ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            val next = if (preset.ratio == null) {
                                params.copy(leftPct = 0f, topPct = 0f, rightPct = 0f, bottomPct = 0f)
                            } else {
                                ExpandParams.forAspectPreset(sourceWidth, sourceHeight, preset.ratio, params)
                            }
                            onUpdateParams(next)
                        },
                        label = { Text(preset.label, maxLines = 1) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("expand_aspect_${preset.name.lowercase()}")
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ExpandFillMode.entries.forEach { mode ->
                    val selected = params.fillMode == mode
                    val icon = when (mode) {
                        ExpandFillMode.SMART -> Icons.Rounded.AutoAwesome
                        ExpandFillMode.MIRROR -> Icons.Rounded.Flip
                        ExpandFillMode.EDGE_BLUR -> Icons.Rounded.BlurOn
                        ExpandFillMode.SOLID_COLOR -> Icons.Rounded.ColorLens
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .clickable { onUpdateParams(params.copy(fillMode = mode)) }
                            .testTag("expand_fill_${mode.key}")
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = fillModeLabel(mode),
                                tint = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = fillModeLabel(mode),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (params.fillMode == ExpandFillMode.SOLID_COLOR) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.editor_expand_avg_color),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Switch(
                        checked = params.useAverageColor,
                        onCheckedChange = { onUpdateParams(params.copy(useAverageColor = it)) },
                        modifier = Modifier.testTag("expand_avg_color_switch")
                    )
                    Spacer(Modifier.width(4.dp))
                    if (!params.useAverageColor) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            EXPAND_COLOR_SWATCHES.forEach { argb ->
                                val isSel = params.solidColorArgb == argb
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(Color(argb))
                                        .border(
                                            width = if (isSel) 2.dp else 1.dp,
                                            color = if (isSel) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.outlineVariant
                                            },
                                            shape = CircleShape
                                        )
                                        .clickable { onUpdateParams(params.copy(solidColorArgb = argb)) }
                                        .testTag("expand_swatch_${argb.toUInt().toString(16)}")
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun fillModeLabel(mode: ExpandFillMode): String = when (mode) {
    ExpandFillMode.SMART -> stringResource(R.string.editor_expand_fill_smart)
    ExpandFillMode.MIRROR -> stringResource(R.string.editor_expand_fill_mirror)
    ExpandFillMode.EDGE_BLUR -> stringResource(R.string.editor_expand_fill_blur)
    ExpandFillMode.SOLID_COLOR -> stringResource(R.string.editor_expand_fill_color)
}
