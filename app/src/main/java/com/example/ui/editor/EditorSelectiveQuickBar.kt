package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.PowerSettingsNew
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle

/**
 * Compact darkroom quick-action bar above [EditorCompactBottomBar] when the Snapseed-style
 * U-Point [EditNodeKind.SELECTIVE_POINTS] node is active.
 */
@Composable
fun EditorSelectiveQuickBar(
    params: SelectivePointsNodeParams,
    selectedPointIndex: Int,
    showPins: Boolean,
    onSelectPoint: (Int) -> Unit,
    onTogglePointEnabled: (Int) -> Unit,
    onDuplicateSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onTogglePins: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current
    val safeIndex = if (selectedPointIndex in params.points.indices) {
        selectedPointIndex
    } else {
        params.points.lastIndex
    }
    val selectedPoint = params.points.getOrNull(safeIndex)

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .testTag("editor_selective_quick_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (params.points.isEmpty()) {
                Text(
                    text = stringResource(R.string.editor_selective_no_pins),
                    style = MonoBadgeStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            } else {
                params.points.forEachIndexed { idx, pt ->
                    val isSelected = idx == safeIndex
                    val swatch = Color(
                        red = MaskEngine.linearChannelToSrgb(pt.sampleR).coerceIn(0f, 1f),
                        green = MaskEngine.linearChannelToSrgb(pt.sampleG).coerceIn(0f, 1f),
                        blue = MaskEngine.linearChannelToSrgb(pt.sampleB).coerceIn(0f, 1f),
                        alpha = 1f
                    )
                    Surface(
                        onClick = { onSelectPoint(idx) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (isSelected) accent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            when {
                                isSelected -> accent
                                pt.isEnabled -> MaterialTheme.colorScheme.outlineVariant
                                else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            }
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("selective_pin_chip_$idx")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(if (pt.isEnabled) swatch else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f))
                            )
                            Text(
                                text = "P${idx + 1}",
                                style = MonoBadgeStyle.copy(
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = when {
                                    isSelected -> accent
                                    pt.isEnabled -> MaterialTheme.colorScheme.onSurface
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                }
                            )
                        }
                    }
                }
            }

            if (selectedPoint != null && safeIndex >= 0) {
                Surface(
                    onClick = { onTogglePointEnabled(safeIndex) },
                    shape = RoundedCornerShape(999.dp),
                    color = if (selectedPoint.isEnabled) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        1.dp,
                        if (selectedPoint.isEnabled) accent else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("selective_toggle_pin_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = stringResource(R.string.editor_selective_toggle_pin),
                            tint = if (selectedPoint.isEnabled) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (selectedPoint.isEnabled) {
                                stringResource(R.string.editor_selective_active)
                            } else {
                                stringResource(R.string.editor_selective_bypass)
                            },
                            style = MonoBadgeStyle,
                            color = if (selectedPoint.isEnabled) accent else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable(onClick = onDuplicateSelected)
                        .testTag("selective_duplicate_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(R.string.editor_selective_duplicate),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable(onClick = onDeleteSelected)
                        .testTag("selective_delete_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.editor_selective_delete),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Surface(
                onClick = onTogglePins,
                shape = RoundedCornerShape(999.dp),
                color = if (showPins) accent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, if (showPins) accent else MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("selective_pins_visibility_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (showPins) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                        contentDescription = stringResource(R.string.editor_selective_pins),
                        tint = if (showPins) accent else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(R.string.editor_selective_pins),
                        style = MonoBadgeStyle,
                        color = if (showPins) accent else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
