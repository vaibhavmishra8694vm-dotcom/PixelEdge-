package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale

/**
 * Compact darkroom quick-action bar displayed when the AI Restore node is selected.
 * Keeps full-screen canvas uncluttered while exposing mode selection, Run/Cancel, Bypass,
 * and honest offline delegate + 100 MB model budget status.
 */
@Composable
fun EditorAiRestoreQuickBar(
    params: AiRestorationParams,
    sessionState: AiRestoreSessionState,
    onSelectMode: (AiRestoreMode) -> Unit,
    onRunRestore: () -> Unit,
    onCancelRestore: () -> Unit,
    onToggleBypass: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(
            1.dp,
            if (sessionState.isError) MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
            else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_ai_restore_quick_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AiRestoreMode.entries.forEach { mode ->
                        val selected = params.mode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectMode(mode) },
                            label = {
                                Text(
                                    text = mode.shortLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent.copy(alpha = 0.22f),
                                selectedLabelColor = accent
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("ai_restore_mode_${mode.id.lowercase(Locale.US)}")
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Bypass original toggle
                    Surface(
                        onClick = onToggleBypass,
                        shape = RoundedCornerShape(12.dp),
                        color = if (params.bypassed) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = BorderStroke(
                            1.dp,
                            if (params.bypassed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("ai_restore_bypass_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (params.bypassed) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = stringResource(R.string.editor_ai_restore_bypass),
                                tint = if (params.bypassed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    // Run or Cancel button
                    Surface(
                        onClick = if (sessionState.isRunning) onCancelRestore else onRunRestore,
                        shape = RoundedCornerShape(12.dp),
                        color = if (sessionState.isRunning) {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.20f)
                        } else {
                            accent
                        },
                        border = BorderStroke(
                            1.dp,
                            if (sessionState.isRunning) MaterialTheme.colorScheme.error else accent
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag(
                                if (sessionState.isRunning) "ai_restore_cancel_button"
                                else "ai_restore_run_button"
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (sessionState.isRunning) {
                                CircularProgressIndicator(
                                    progress = { sessionState.progress.coerceIn(0.05f, 1f) },
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(14.dp)
                                )
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.editor_ai_restore_cancel),
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(15.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.AutoFixHigh,
                                    contentDescription = stringResource(R.string.editor_ai_restore_run),
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = stringResource(R.string.editor_ai_restore_run),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // Compact honest offline status + mode guard/upscale badge + optional budget badge line
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val hasAiModel = sessionState.isModelLoaded &&
                    sessionState.activeDelegateBadge != "CLASSIC" &&
                    sessionState.activeDelegateBadge != "DSP"
                val classicFallbackText = stringResource(R.string.editor_ai_restore_classic_fallback)
                val statusText = when {
                    sessionState.isError -> sessionState.fallbackOrErrorMessage ?: classicFallbackText
                    !hasAiModel -> classicFallbackText
                    else -> sessionState.fallbackOrErrorMessage ?: stringResource(
                        R.string.editor_ai_restore_status_ready,
                        sessionState.activeDelegateBadge
                    )
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (sessionState.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (!hasAiModel && !sessionState.isError) 2 else 1,
                    softWrap = true,
                    overflow = if (!hasAiModel && !sessionState.isError) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (params.mode.isFaceRestore) {
                    Text(
                        text = stringResource(R.string.editor_ai_restore_face_guard_badge),
                        style = MonoBadgeStyle,
                        color = studioColors.warning,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .testTag("ai_restore_face_guard_badge")
                    )
                } else if (params.mode.isUpscale) {
                    val badgeText = sessionState.targetResolutionLabel?.let {
                        stringResource(R.string.editor_ai_restore_upscale_target, params.mode.scaleFactor, it)
                    } ?: stringResource(R.string.editor_ai_restore_upscale_badge, params.mode.scaleFactor)
                    Text(
                        text = badgeText,
                        style = MonoBadgeStyle,
                        color = studioColors.maskCyan,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .testTag("ai_restore_upscale_badge")
                    )
                }
                if (hasAiModel) {
                    Text(
                        text = stringResource(
                            R.string.editor_ai_restore_budget_badge,
                            sessionState.activeDelegateBadge,
                            sessionState.activeModelSlotLabel
                        ),
                        style = MonoBadgeStyle,
                        color = accent,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .testTag("ai_restore_budget_badge")
                    )
                }
            }
        }
    }
}
