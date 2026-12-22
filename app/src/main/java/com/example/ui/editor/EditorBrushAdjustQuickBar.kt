package com.example.ui.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.InvertColors
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.BrushAdjustEngine
import com.example.core.imaging.BrushAdjustMode
import com.example.core.imaging.BrushAdjustParams

/**
 * Compact Snapseed-style controls for the Brush adjustment tool: mode chips,
 * -10/-5/+5/+10 strength steppers, overlay toggle, invert, undo stroke, and size/softness/flow.
 */
@Composable
internal fun EditorBrushAdjustQuickBar(
    params: BrushAdjustParams,
    onUpdateParams: (BrushAdjustParams) -> Unit,
    onUndoStroke: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("brush_adjust_quick_bar")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BrushAdjustMode.entries.forEach { mode ->
                    FilterChip(
                        selected = params.activeMode == mode,
                        onClick = { onUpdateParams(params.copy(activeMode = mode)) },
                        label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("brush_mode_${mode.id}")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    BrushAdjustEngine.STRENGTH_STEPS.forEach { step ->
                        val label = if (step > 0) "+$step" else "$step"
                        FilterChip(
                            selected = params.strengthStep == step,
                            onClick = { onUpdateParams(params.copy(strengthStep = step)) },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("brush_strength_$step")
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onUpdateParams(params.copy(showOverlay = !params.showOverlay)) },
                        modifier = Modifier.testTag("brush_overlay_toggle")
                    ) {
                        Icon(
                            imageVector = if (params.showOverlay) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                            contentDescription = stringResource(R.string.editor_brush_overlay),
                            tint = if (params.showOverlay) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { onUpdateParams(params.copy(inverted = !params.inverted)) },
                        modifier = Modifier.testTag("brush_invert_toggle")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.InvertColors,
                            contentDescription = stringResource(R.string.editor_brush_invert),
                            tint = if (params.inverted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onUndoStroke,
                        enabled = params.strokes.isNotEmpty(),
                        modifier = Modifier.testTag("brush_undo_stroke")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = stringResource(R.string.editor_brush_undo_stroke),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.editor_brush_size_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = params.radius,
                    onValueChange = { onUpdateParams(params.copy(radius = it)) },
                    valueRange = 0.01f..0.25f,
                    modifier = Modifier.weight(1f).testTag("brush_size_slider")
                )
                Text(
                    text = stringResource(R.string.editor_brush_softness_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = params.softness,
                    onValueChange = { onUpdateParams(params.copy(softness = it)) },
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f).testTag("brush_softness_slider")
                )
            }
        }
    }
}
