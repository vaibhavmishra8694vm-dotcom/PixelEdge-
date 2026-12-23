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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale

/**
 * Compact darkroom quick-action bar for Restore.
 * Displays honest engine labels ("AI model: <name>" only when a real ML model ran),
 * real installed model names/sizes, Motion deblur scope note, Re-run prompt when cache is missing,
 * thermal warning state, and benchmark ETA confirmation dialog.
 */
@Composable
fun EditorAiRestoreQuickBar(
    params: AiRestorationParams,
    sessionState: AiRestoreSessionState,
    onSelectMode: (AiRestoreMode) -> Unit,
    onRunRestore: () -> Unit,
    onCancelRestore: () -> Unit,
    onToggleBypass: () -> Unit,
    onConfirmBenchmarkRun: () -> Unit = onRunRestore,
    onDismissBenchmarkRun: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current

    sessionState.pendingBenchmarkEtaText?.let { etaText ->
        AlertDialog(
            onDismissRequest = onDismissBenchmarkRun,
            title = { Text(stringResource(R.string.editor_ai_restore_eta_title)) },
            text = { Text(etaText) },
            confirmButton = {
                TextButton(
                    onClick = onConfirmBenchmarkRun,
                    modifier = Modifier.testTag("ai_restore_eta_continue_button")
                ) {
                    Text(stringResource(R.string.editor_ai_restore_eta_continue))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissBenchmarkRun,
                    modifier = Modifier.testTag("ai_restore_eta_cancel_button")
                ) {
                    Text(stringResource(R.string.editor_ai_restore_cancel))
                }
            }
        )
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(
            1.dp,
            if (sessionState.isError || sessionState.isThermalPaused) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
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
                            verticalAlignment = Alignment.CenterVertically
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

                    val runLabel = if (sessionState.isCacheMissing) {
                        stringResource(R.string.editor_ai_restore_rerun)
                    } else {
                        stringResource(R.string.editor_ai_restore_run)
                    }
                    Surface(
                        onClick = if (sessionState.isRunning) onCancelRestore else onRunRestore,
                        shape = RoundedCornerShape(12.dp),
                        color = if (sessionState.isRunning) {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.20f)
                        } else if (sessionState.isCacheMissing) {
                            studioColors.warning
                        } else {
                            accent
                        },
                        border = BorderStroke(
                            1.dp,
                            when {
                                sessionState.isRunning -> MaterialTheme.colorScheme.error
                                sessionState.isCacheMissing -> studioColors.warning
                                else -> accent
                            }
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
                                    imageVector = if (sessionState.isCacheMissing) {
                                        Icons.Rounded.Refresh
                                    } else {
                                        Icons.Rounded.AutoFixHigh
                                    },
                                    contentDescription = runLabel,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = runLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // Honest engine status line + upscale/face badge + delegate badge (no fake 92/100 MB)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val hasAiModel = sessionState.isModelLoaded &&
                    sessionState.usedMlModel &&
                    sessionState.activeDelegateBadge != "CLASSIC" &&
                    sessionState.activeDelegateBadge != "DSP"
                val statusText = when {
                    sessionState.isThermalPaused -> sessionState.fallbackOrErrorMessage
                        ?: stringResource(R.string.editor_ai_restore_thermal_paused)
                    sessionState.isCacheMissing -> stringResource(R.string.editor_ai_restore_cache_missing_hint)
                    sessionState.isError -> sessionState.fallbackOrErrorMessage
                        ?: stringResource(R.string.editor_ai_restore_classic_fallback)
                    hasAiModel -> sessionState.fallbackOrErrorMessage
                        ?: stringResource(R.string.editor_ai_restore_status_ready, sessionState.activeDelegateBadge)
                    else -> sessionState.fallbackOrErrorMessage
                        ?: if (params.mode == AiRestoreMode.DENOISE) {
                            stringResource(R.string.editor_ai_restore_classic_not_installed)
                        } else {
                            stringResource(R.string.editor_ai_restore_classic_fallback)
                        }
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (sessionState.isError || sessionState.isThermalPaused) {
                        MaterialTheme.colorScheme.error
                    } else if (sessionState.isCacheMissing) {
                        studioColors.warning
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    softWrap = true,
                    overflow = TextOverflow.Ellipsis,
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
                        text = sessionState.activeDelegateBadge,
                        style = MonoBadgeStyle,
                        color = accent,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .testTag("ai_restore_delegate_badge")
                    )
                }
            }

            // Honest scope note for Motion deblur + real installed model names/sizes
            if (params.mode == AiRestoreMode.DEBLUR || params.mode == AiRestoreMode.BALANCED) {
                Text(
                    text = stringResource(R.string.editor_ai_restore_motion_deblur_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 2.dp)
                )
            }
            if (sessionState.budgetLabel.isNotBlank()) {
                Text(
                    text = sessionState.budgetLabel,
                    style = MonoBadgeStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(horizontal = 2.dp)
                        .testTag("ai_restore_installed_models_summary")
                )
            }
        }
    }
}
