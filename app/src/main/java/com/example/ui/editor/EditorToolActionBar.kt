package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.MaskComponent
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle

/**
 * Snapseed-style bottom action bar shown while a tool is open:
 *   - Parameter slider (name + monospace value) right above the action bar
 *   - Cancel (x) on the left
 *   - "Mask" (+) and "Layers" (current mask thumbnail or layers icon) in the center
 *   - Apply (tick) on the right
 */
@Composable
fun EditorToolActionBar(
    selectedNode: EditNode,
    activeSpec: AdjustableParamSpec?,
    selectedCurveChannel: CurveChannel,
    selectedSelectivePointIndex: Int,
    activeMaskComponent: MaskComponent?,
    maskCount: Int,
    onParamValueChange: (Float) -> Unit,
    onResetParam: () -> Unit,
    onCancel: () -> Unit,
    onOpenMaskOptions: () -> Unit,
    onOpenSimpleLayers: () -> Unit,
    onApply: () -> Unit,
    activeParams: List<AdjustableParamSpec> = emptyList(),
    onSelectParamIndex: (Int) -> Unit = {},
    onDragSessionBoundary: () -> Unit = {},
    paramIndex: Int = 0,
    paramCount: Int = 0,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current

    Surface(
        color = colorScheme.surfaceContainerLowest,
        contentColor = colorScheme.onSurface,
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_active_tool_strip_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .windowInsetsPadding(
                    WindowInsets.displayCutout.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                    )
                ),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            HorizontalDivider(color = colorScheme.outlineVariant)

            val isGlobalOpticsTool = selectedNode.kind == EditNodeKind.CHROMATIC_ABERRATION
            val showSlider = activeSpec != null &&
                selectedNode.kind != EditNodeKind.HEAL_RETOUCH &&
                !isGlobalOpticsTool
            if (showSlider && activeSpec != null) {
                val currentValue = EditorGestureEngine.readParamValue(
                    node = selectedNode,
                    spec = activeSpec,
                    curveChannel = selectedCurveChannel,
                    selectivePointIndex = selectedSelectivePointIndex
                )
                val formattedValue = EditorGestureEngine.formatParamValue(activeSpec, currentValue)
                val useValueRuler = EditorValueRulerMath.supportsValueRuler(selectedNode)

                if (useValueRuler) {
                    val rulerParams = activeParams.ifEmpty { listOf(activeSpec) }
                    EditorParameterRow(
                        selectedNode = selectedNode,
                        params = rulerParams,
                        selectedIndex = paramIndex,
                        selectedCurveChannel = selectedCurveChannel,
                        selectedSelectivePointIndex = selectedSelectivePointIndex,
                        onSelectParamIndex = onSelectParamIndex
                    )
                    EditorValueRuler(
                        spec = activeSpec,
                        currentValue = currentValue,
                        formattedValue = formattedValue,
                        paramIndex = paramIndex,
                        paramCount = paramCount.coerceAtLeast(rulerParams.size),
                        onValueChange = onParamValueChange,
                        onResetParam = onResetParam,
                        onDragStart = onDragSessionBoundary,
                        onDragEnd = onDragSessionBoundary
                    )
                } else {
                    val resetDesc = stringResource(R.string.editor_tool_reset_param, activeSpec.label)
                    Column(
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 0.dp)
                            .testTag("editor_tool_param_slider_row")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = activeSpec.label,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                    color = colorScheme.onSurface,
                                    maxLines = 1
                                )
                                if (paramCount > 1) {
                                    Text(
                                        text = "${paramIndex + 1}/$paramCount",
                                        style = MonoBadgeStyle,
                                        color = colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(1.dp, studioColors.overlayBorder.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(
                                            role = Role.Button,
                                            onClick = onResetParam
                                        )
                                        .semantics { contentDescription = resetDesc }
                                        .testTag("editor_tool_param_value_reset")
                                ) {
                                    Text(
                                        text = formattedValue,
                                        style = MonoBadgeStyle,
                                        color = if (!EditorGestureEngine.isNearDefault(activeSpec, currentValue)) {
                                            colorScheme.primary
                                        } else {
                                            colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                                IconButton(
                                    onClick = onResetParam,
                                    enabled = !EditorGestureEngine.isNearDefault(activeSpec, currentValue),
                                    modifier = Modifier.testTag("editor_tool_param_reset_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.RestartAlt,
                                        contentDescription = resetDesc,
                                        tint = if (!EditorGestureEngine.isNearDefault(activeSpec, currentValue)) {
                                            colorScheme.onSurfaceVariant
                                        } else {
                                            colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                        Slider(
                            value = currentValue.coerceIn(activeSpec.min, activeSpec.max),
                            onValueChange = onParamValueChange,
                            onValueChangeFinished = onDragSessionBoundary,
                            valueRange = activeSpec.min..activeSpec.max,
                            colors = SliderDefaults.colors(
                                thumbColor = colorScheme.primary,
                                activeTrackColor = colorScheme.primary,
                                inactiveTrackColor = colorScheme.surfaceContainerHighest
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    contentDescription = activeSpec.label
                                    stateDescription = formattedValue
                                }
                                .testTag("editor_tool_param_slider")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("editor_tool_action_cancel")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.editor_tool_action_cancel),
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!isGlobalOpticsTool) {
                        ToolActionCenterButton(
                            label = stringResource(R.string.editor_tool_action_mask),
                            onClick = onOpenMaskOptions,
                            modifier = Modifier.testTag("editor_tool_action_mask")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onApply,
                    modifier = Modifier.testTag("editor_tool_action_apply")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = stringResource(R.string.editor_tool_action_apply),
                        tint = colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolActionCenterButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconContent: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        iconContent()
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}
