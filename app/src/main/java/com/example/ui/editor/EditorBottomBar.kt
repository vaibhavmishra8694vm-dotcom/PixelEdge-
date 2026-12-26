package com.example.ui.editor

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R

/**
 * Clean, photo-first 4-tab bottom bar docked beneath the photo area:
 * Styles, Layers, Tools, and Export (1 tap away).
 */
@Composable
fun EditorCompactBottomBar(
    isStylesSelected: Boolean,
    isLayersSelected: Boolean,
    isToolsSelected: Boolean,
    isExportSelected: Boolean,
    onOpenStyles: () -> Unit,
    onOpenLayers: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenExport: () -> Unit,
    onExpandToolGrid: () -> Unit = {},
    showToolsExpandCaret: Boolean = true,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surfaceContainerLowest,
        contentColor = colorScheme.onSurface,
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_compact_bottom_bar")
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
            Row(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("editor_quick_action_strip"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                EditorBottomTabButton(
                    icon = Icons.Rounded.AutoAwesome,
                    label = stringResource(R.string.editor_tab_styles),
                    selected = isStylesSelected,
                    onClick = onOpenStyles,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_quick_looks_button")
                )
                EditorBottomTabButton(
                    icon = Icons.Outlined.Layers,
                    label = stringResource(R.string.editor_tab_layers),
                    selected = isLayersSelected,
                    onClick = onOpenLayers,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_quick_layers_button")
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    EditorBottomTabButton(
                        icon = Icons.Rounded.Tune,
                        label = stringResource(R.string.editor_tab_tools),
                        selected = isToolsSelected,
                        onClick = onOpenTools,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("editor_quick_tools_button")
                    )
                    if (showToolsExpandCaret) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onExpandToolGrid)
                                .padding(top = 0.dp)
                                .testTag("editor_tools_expand_caret"),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowUp,
                                contentDescription = stringResource(R.string.editor_tools_expand),
                                tint = if (isToolsSelected) colorScheme.primary else colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                EditorBottomTabButton(
                    icon = Icons.Outlined.Download,
                    label = stringResource(R.string.editor_tab_export),
                    selected = isExportSelected,
                    onClick = onOpenExport,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_quick_export_button")
                )
            }
        }
    }
}

@Composable
private fun EditorBottomTabButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeTint = MaterialTheme.colorScheme.primary
    val contentColor = if (selected) activeTint else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) activeTint.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = contentColor,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .height(2.dp)
                    .size(width = 20.dp, height = 2.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(activeTint)
            )
        }
    }
}
