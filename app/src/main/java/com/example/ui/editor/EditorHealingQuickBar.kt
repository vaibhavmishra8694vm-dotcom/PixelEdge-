package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.HealMode
import com.example.core.imaging.HealingNodeParams
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import kotlin.math.roundToInt

/**
 * Compact 2-tier floating translucent Healing & Clone control strip anchored cleanly above
 * [EditorCompactBottomBar] ONLY when [com.example.core.graph.EditNodeKind.HEAL_RETOUCH] is active.
 * Keeps the photo canvas completely unobstructed while exposing Heal/Clone mode switch,
 * stroke delete, pin visibility toggle, and tactile Size / Feather / Opacity steppers.
 */
@Composable
fun EditorHealingQuickBar(
    params: HealingNodeParams,
    showPins: Boolean,
    onSelectMode: (HealMode) -> Unit,
    onAdjustRadius: (Float) -> Unit,
    onAdjustFeather: (Float) -> Unit,
    onAdjustOpacity: (Float) -> Unit,
    onDeleteSelectedSpot: () -> Unit,
    onTogglePins: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current
    val brush = params.brush
    val spotCount = params.strokes.size

    Column(
        modifier = modifier
            .widthIn(max = 560.dp)
            .testTag("editor_healing_quick_bar"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        // Row 1: Heal / Clone mode toggle, Spot count badge, Delete Spot, Pins visibility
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
                HealModeChip(
                    icon = Icons.Rounded.Healing,
                    label = stringResource(R.string.editor_heal_mode_heal),
                    active = brush.mode == HealMode.HEAL,
                    activeColor = accent,
                    onClick = { onSelectMode(HealMode.HEAL) },
                    tag = "heal_mode_heal_button"
                )
                HealModeChip(
                    icon = Icons.Rounded.ContentCopy,
                    label = stringResource(R.string.editor_heal_mode_clone),
                    active = brush.mode == HealMode.CLONE,
                    activeColor = studioColors.maskCyan,
                    onClick = { onSelectMode(HealMode.CLONE) },
                    tag = "heal_mode_clone_button"
                )

                Text(
                    text = if (spotCount == 1) {
                        stringResource(R.string.editor_heal_spot_single)
                    } else {
                        stringResource(R.string.editor_heal_spot_plural, spotCount)
                    },
                    style = MonoBadgeStyle,
                    color = if (spotCount > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 6.dp)
                        .testTag("heal_spot_count_badge")
                )

                if (spotCount > 0) {
                    HealModeChip(
                        icon = Icons.Rounded.DeleteOutline,
                        label = stringResource(R.string.editor_heal_delete_spot),
                        active = false,
                        activeColor = MaterialTheme.colorScheme.error,
                        onClick = onDeleteSelectedSpot,
                        tag = "heal_delete_spot_button"
                    )
                }

                HealModeChip(
                    icon = if (showPins) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                    label = stringResource(R.string.editor_heal_pins),
                    active = showPins,
                    activeColor = studioColors.warning,
                    onClick = onTogglePins,
                    tag = "heal_toggle_pins_button"
                )
            }
        }

        // Row 2: Compact Size, Feather, and Opacity steppers with live size dot preview
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = studioColors.overlaySurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Live proportional brush size indicator dot
                val dotDp = (6f + ((brush.radius - 0.006f) / 0.134f).coerceIn(0f, 1f) * 14f).dp
                Box(
                    modifier = Modifier
                        .size(22.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(dotDp)
                            .clip(CircleShape)
                            .background(if (brush.mode == HealMode.CLONE) studioColors.maskCyan else accent)
                    )
                }

                BrushStepperControl(
                    label = stringResource(R.string.editor_heal_size),
                    valueText = "${(brush.radius * 100f).roundToInt()}%",
                    onDecrement = { onAdjustRadius(-0.008f) },
                    onIncrement = { onAdjustRadius(0.008f) },
                    tagPrefix = "heal_radius"
                )
                BrushStepperControl(
                    label = stringResource(R.string.editor_heal_feather),
                    valueText = "${(brush.feather * 100f).roundToInt()}%",
                    onDecrement = { onAdjustFeather(-0.10f) },
                    onIncrement = { onAdjustFeather(0.10f) },
                    tagPrefix = "heal_feather"
                )
                BrushStepperControl(
                    label = stringResource(R.string.editor_heal_opacity),
                    valueText = "${(brush.opacity * 100f).roundToInt()}%",
                    onDecrement = { onAdjustOpacity(-0.10f) },
                    onIncrement = { onAdjustOpacity(0.10f) },
                    tagPrefix = "heal_opacity"
                )
            }
        }
    }
}

@Composable
private fun HealModeChip(
    icon: ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    tag: String
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (active) activeColor.copy(alpha = 0.24f) else Color.Transparent,
        border = BorderStroke(1.dp, if (active) activeColor.copy(alpha = 0.85f) else Color.Transparent),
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
                contentDescription = label,
                tint = if (active) activeColor else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = label,
                style = MonoBadgeStyle,
                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BrushStepperControl(
    label: String,
    valueText: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    tagPrefix: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(30.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(onClick = onDecrement)
                .testTag("${tagPrefix}_dec")
        ) {
            Icon(
                imageVector = Icons.Rounded.Remove,
                contentDescription = stringResource(R.string.action_decrease_param, label),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(15.dp)
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 4.dp)
        ) {
            Text(
                text = label,
                style = MonoBadgeStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = valueText,
                style = MonoBadgeStyle,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(30.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(onClick = onIncrement)
                .testTag("${tagPrefix}_inc")
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = stringResource(R.string.action_increase_param, label),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}
