package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LensBlur
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.imaging.raw.DngLensProfile
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import kotlin.math.roundToInt

/**
 * Compact docked Optics panel styled after Lightroom's Optics section.
 * Respects both Light and Dark themes, enforces 48dp minimum touch targets, keeps numeric
 * readouts in monospace, and keeps all user-facing strings in strings.xml.
 */
enum class OpticsPanelMode {
    COMBINED,
    CA_ONLY,
    OPTICS_ONLY
}

@Composable
fun EditorOpticsQuickBar(
    opticsNode: EditNode,
    lensDistortion: Float,
    vignetteAmount: Float,
    lensProfile: DngLensProfile?,
    isAnalyzingCa: Boolean,
    mode: OpticsPanelMode = OpticsPanelMode.COMBINED,
    onToggleAutoCa: (Boolean) -> Unit,
    onCaParamChange: (key: String, value: Float) -> Unit,
    onToggleLensProfile: (Boolean) -> Unit,
    onDistortionChange: (Float) -> Unit,
    onVignetteChange: (Float) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val autoCaEnabled = opticsNode.boolParam(EditGraph.PARAM_CA_AUTO_ENABLED, false)
    val redCyan = opticsNode.floatParam(EditGraph.PARAM_CA_RED_CYAN, 0f)
    val blueYellow = opticsNode.floatParam(EditGraph.PARAM_CA_BLUE_YELLOW, 0f)
    val defringe = opticsNode.floatParam(EditGraph.PARAM_CA_DEFRINGE, 0f)
    val lensProfileEnabled = opticsNode.boolParam(EditGraph.PARAM_OPTICS_PROFILE_ENABLED, false)
    val hasApplicableProfile = lensProfile?.hasApplicableCorrections == true

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .testTag("editor_optics_panel")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Header row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LensBlur,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (mode == OpticsPanelMode.CA_ONLY) {
                            stringResource(R.string.editor_ca_title)
                        } else {
                            stringResource(R.string.editor_optics_title)
                        },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface
                    )
                }
                TextButton(
                    onClick = onReset,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("optics_reset_button")
                ) {
                    Text(
                        text = stringResource(R.string.editor_optics_reset),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            // 1. Remove Chromatic Aberration toggle & manual sliders
            if (mode != OpticsPanelMode.OPTICS_ONLY) {
                Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.editor_optics_remove_ca),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = colorScheme.onSurface
                        )
                        if (isAnalyzingCa) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier
                                    .size(14.dp)
                                    .testTag("optics_ca_progress")
                            )
                        } else if (autoCaEnabled) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = stringResource(R.string.editor_optics_ca_auto_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    if (isAnalyzingCa) {
                        Text(
                            text = stringResource(R.string.editor_optics_remove_ca_analyzing),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.editor_optics_ca_manual_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = autoCaEnabled,
                    onCheckedChange = onToggleAutoCa,
                    enabled = !isAnalyzingCa,
                    modifier = Modifier.testTag("optics_auto_ca_switch")
                )
            }

            OpticsSliderRow(
                label = stringResource(R.string.editor_optics_ca_red_cyan),
                value = redCyan,
                valueRange = -1f..1f,
                signed = true,
                onValueChange = { onCaParamChange(EditGraph.PARAM_CA_RED_CYAN, it) },
                tag = "optics_red_cyan_slider"
            )
            OpticsSliderRow(
                label = stringResource(R.string.editor_optics_ca_blue_yellow),
                value = blueYellow,
                valueRange = -1f..1f,
                signed = true,
                onValueChange = { onCaParamChange(EditGraph.PARAM_CA_BLUE_YELLOW, it) },
                tag = "optics_blue_yellow_slider"
            )
                OpticsSliderRow(
                    label = stringResource(R.string.editor_optics_ca_defringe),
                    value = defringe,
                    valueRange = 0f..1f,
                    signed = false,
                    onValueChange = { onCaParamChange(EditGraph.PARAM_CA_DEFRINGE, it) },
                    tag = "optics_defringe_slider"
                )
            }

            if (mode == OpticsPanelMode.COMBINED) {
                HorizontalDivider(color = colorScheme.outlineVariant)
            }

            // 2. Enable Lens Corrections toggle + honest Profile status row
            if (mode != OpticsPanelMode.CA_ONLY) {
                Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.editor_optics_enable_lens_corrections),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = if (hasApplicableProfile) colorScheme.onSurface else colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (hasApplicableProfile) {
                            stringResource(R.string.editor_optics_profile_embedded)
                        } else {
                            stringResource(R.string.editor_optics_profile_none)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasApplicableProfile) colorScheme.primary else colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("optics_profile_status")
                    )
                }
                Switch(
                    checked = lensProfileEnabled && hasApplicableProfile,
                    onCheckedChange = onToggleLensProfile,
                    enabled = hasApplicableProfile,
                    modifier = Modifier.testTag("optics_lens_profile_switch")
                )
            }

            if (lensProfile != null && lensProfile.opcodeSummaryParts().isNotEmpty()) {
                Text(
                    text = "${stringResource(R.string.editor_optics_profile_label)}: ${
                        lensProfile.opcodeSummaryParts().joinToString(" • ")
                    }",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("optics_opcode_summary")
                )
            } else {
                Text(
                    text = stringResource(R.string.editor_optics_profile_jpeg_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = stringResource(R.string.editor_optics_profile_db_unavailable),
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.testTag("optics_db_unavailable_note")
            )

            HorizontalDivider(color = colorScheme.outlineVariant)

            // 3. Manual Distortion & Vignetting corrections (synced with Crop & Vignette nodes)
            OpticsSliderRow(
                label = stringResource(R.string.editor_optics_distortion),
                value = lensDistortion,
                valueRange = -1f..1f,
                signed = true,
                onValueChange = onDistortionChange,
                tag = "optics_distortion_slider"
            )
            OpticsSliderRow(
                label = stringResource(R.string.editor_optics_vignetting),
                value = vignetteAmount,
                valueRange = -1f..1f,
                signed = true,
                onValueChange = onVignetteChange,
                tag = "optics_vignette_slider"
            )
                Text(
                    text = stringResource(R.string.editor_optics_manual_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OpticsSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    signed: Boolean,
    onValueChange: (Float) -> Unit,
    tag: String
) {
    val colorScheme = MaterialTheme.colorScheme
    val displayInt = (value * 100f).roundToInt()
    val formatted = if (signed) {
        if (displayInt > 0) "+$displayInt" else "$displayInt"
    } else {
        "$displayInt"
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = colorScheme.onSurface
            )
            Text(
                text = formatted,
                style = MonoBadgeStyle,
                color = if (displayInt != 0) colorScheme.primary else colorScheme.onSurfaceVariant
            )
        }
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
                .fillMaxWidth()
                .testTag(tag)
        )
    }
}
