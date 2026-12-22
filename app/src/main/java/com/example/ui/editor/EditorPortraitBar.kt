package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import com.example.core.imaging.PortraitRetouchParams
import com.example.core.imaging.PortraitStyleCatalog
import com.example.core.imaging.PortraitStylePreset
import com.example.ui.theme.MonoBadgeStyle

/**
 * Compact docked control strip for the Portrait tool (`EditNodeKind.PORTRAIT_RETOUCH`).
 *
 * Shows offline ML Kit detection status, multi-face chips (`All`, `Face 1`, ...),
 * `"No face found"` manual ellipse fallback toggle, and the 5 original Portrait style presets.
 */
@Composable
fun EditorPortraitBar(
    params: PortraitRetouchParams,
    isDetecting: Boolean,
    hasScannedOnce: Boolean,
    onSelectStyle: (PortraitStylePreset) -> Unit,
    onSelectFaceIndex: (Int) -> Unit,
    onToggleManualRegion: (Boolean) -> Unit,
    onCancelDetect: () -> Unit,
    onRescanFaces: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_portrait_bar"),
        shape = RoundedCornerShape(16.dp),
        color = colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Row 1: Face detection status / multi-face selector / manual fallback
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when {
                    isDetecting -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.editor_portrait_detecting),
                            style = MonoBadgeStyle,
                            color = colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onCancelDetect,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("portrait_cancel_detect_button")
                        ) {
                            Text(stringResource(R.string.editor_ai_restore_cancel))
                        }
                    }
                    params.faces.isNotEmpty() -> {
                        Icon(
                            imageVector = Icons.Rounded.Face,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PortraitChip(
                                label = stringResource(R.string.editor_portrait_face_all),
                                selected = !params.useManualRegion && params.selectedFaceIndex == PortraitRetouchParams.ALL_FACES,
                                testTag = "portrait_face_chip_all",
                                onClick = {
                                    onToggleManualRegion(false)
                                    onSelectFaceIndex(PortraitRetouchParams.ALL_FACES)
                                }
                            )
                            params.faces.forEachIndexed { index, _ ->
                                PortraitChip(
                                    label = stringResource(R.string.editor_portrait_face_n, index + 1),
                                    selected = !params.useManualRegion && params.selectedFaceIndex == index,
                                    testTag = "portrait_face_chip_$index",
                                    onClick = {
                                        onToggleManualRegion(false)
                                        onSelectFaceIndex(index)
                                    }
                                )
                            }
                        }
                    }
                    hasScannedOnce -> {
                        Text(
                            text = if (params.useManualRegion) {
                                stringResource(R.string.editor_portrait_manual_active)
                            } else {
                                stringResource(R.string.editor_portrait_no_face)
                            },
                            style = MonoBadgeStyle,
                            color = colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            onClick = { onToggleManualRegion(!params.useManualRegion) },
                            shape = RoundedCornerShape(999.dp),
                            color = if (params.useManualRegion) colorScheme.primaryContainer else colorScheme.surfaceContainer,
                            border = BorderStroke(
                                1.dp,
                                if (params.useManualRegion) colorScheme.primary else colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("portrait_manual_region_toggle")
                        ) {
                            Text(
                                text = if (params.useManualRegion) {
                                    stringResource(R.string.editor_portrait_manual_hide)
                                } else {
                                    stringResource(R.string.editor_portrait_manual_place)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (params.useManualRegion) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                        Surface(
                            onClick = onRescanFaces,
                            shape = RoundedCornerShape(999.dp),
                            color = colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, colorScheme.outlineVariant),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("portrait_rescan_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.editor_portrait_rescan),
                                tint = colorScheme.onSurface,
                                modifier = Modifier.padding(10.dp).size(18.dp)
                            )
                        }
                    }
                    else -> {
                        Text(
                            text = stringResource(R.string.editor_portrait_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Row 2: 5 Original Portrait style presets
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PortraitStyleCatalog.presets.forEach { preset ->
                    val selected = params.styleId == preset.id
                    Surface(
                        onClick = { onSelectStyle(preset) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) colorScheme.primaryContainer else colorScheme.surfaceContainer,
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) colorScheme.primary else colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("portrait_style_${preset.id}")
                    ) {
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (selected) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                        )
                    }
                }
            }

            if (params.faces.isNotEmpty() || params.useManualRegion) {
                Text(
                    text = stringResource(R.string.editor_portrait_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun PortraitChip(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) colorScheme.primary else colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (selected) colorScheme.primary else colorScheme.outlineVariant
        ),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) colorScheme.onPrimary else colorScheme.onSurface
            )
            Spacer(modifier = Modifier.width(2.dp))
        }
    }
}
