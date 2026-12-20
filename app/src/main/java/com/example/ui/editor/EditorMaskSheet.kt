package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.imaging.StudioMaskPreset
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale
import kotlin.math.abs

private fun iconForMaskPreset(preset: StudioMaskPreset): ImageVector = when (preset) {
    StudioMaskPreset.NONE -> Icons.Rounded.SelectAll
    StudioMaskPreset.RADIAL_CENTER -> Icons.Rounded.RadioButtonChecked
    StudioMaskPreset.LINEAR_TOP -> Icons.Rounded.Gradient
    StudioMaskPreset.LUMA_HIGHLIGHTS -> Icons.Rounded.LightMode
    StudioMaskPreset.LUMA_SHADOWS -> Icons.Rounded.DarkMode
}

private val FEATHER_PRESETS = listOf(
    "Tight" to 0.25f,
    "Medium" to 0.50f,
    "Soft" to 0.80f
)

/**
 * Docked panel for selecting GPU-evaluated non-destructive masks on the active node.
 */
@Composable
fun EditorMaskSheet(
    visible: Boolean,
    selectedNode: EditNode?,
    onUpdateMask: (EditNodeId, StudioMaskPreset, Boolean, Float) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible || selectedNode == null) return

    val currentPreset = StudioMaskPreset.fromMaskReference(selectedNode.maskRef)
    val isInverted = selectedNode.maskRef?.inverted ?: false
    val currentFeather = selectedNode.maskRef?.featherPx ?: 0.5f

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("editor_mask_sheet"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.editor_mask_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.editor_mask_subtitle, selectedNode.label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (currentPreset != StudioMaskPreset.NONE) {
                    TextButton(
                        onClick = {
                            onUpdateMask(selectedNode.id, StudioMaskPreset.NONE, false, 0.5f)
                        },
                        modifier = Modifier.testTag("editor_mask_clear_button")
                    ) {
                        Text(stringResource(R.string.editor_mask_clear))
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("mask_sheet_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioMaskPreset.entries.forEach { preset ->
                    val isSelected = currentPreset == preset
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                onUpdateMask(selectedNode.id, preset, isInverted, currentFeather)
                            }
                            .testTag("mask_preset_${preset.name.lowercase(Locale.US)}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = iconForMaskPreset(preset),
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = preset.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = preset.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (currentPreset != StudioMaskPreset.NONE) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.editor_mask_invert),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Switch(
                        checked = isInverted,
                        onCheckedChange = { inv ->
                            onUpdateMask(selectedNode.id, currentPreset, inv, currentFeather)
                        },
                        modifier = Modifier.testTag("editor_mask_invert_switch")
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.editor_mask_feather),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FEATHER_PRESETS.forEach { (label, value) ->
                            FilterChip(
                                selected = abs(currentFeather - value) < 0.08f,
                                onClick = {
                                    onUpdateMask(selectedNode.id, currentPreset, isInverted, value)
                                },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("mask_feather_${label.lowercase(Locale.US)}")
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
    }
}
