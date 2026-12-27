package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.BatchExportRecipeMode
import com.example.core.imaging.ExportColorProfileOption
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportScaleMode
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import kotlin.math.roundToInt

/**
 * Shared 100% offline Batch Export modal sheet used from Gallery multi-selection and Editor Batch Apply.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchExportBottomSheet(
    visible: Boolean,
    queuedItems: List<BatchExportItemInput>,
    hardwareSupports16Bit: Boolean,
    activePreset: ExportPresetProfile?,
    options: ExportOptions,
    batchState: BatchExportProgressState,
    exportHistory: List<ExportHistoryRecord>,
    showRecipeSourceControls: Boolean,
    batchRecipeMode: BatchExportRecipeMode = BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT,
    batchRecipeLabel: String? = null,
    onSelectPreset: (ExportPresetProfile) -> Unit,
    onUpdateOptions: ((ExportOptions) -> ExportOptions) -> Unit,
    onSelectRecipeMode: (BatchExportRecipeMode) -> Unit = {},
    onPickPxeRecipe: () -> Unit = {},
    onStartBatch: () -> Unit,
    onCancelBatch: () -> Unit,
    onClearHistory: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
    onDismiss: () -> Unit
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val controlsEnabled = !batchState.isRunning

    ModalBottomSheet(
        onDismissRequest = {
            if (!batchState.isRunning) onDismiss()
        },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("batch_export_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.batch_export_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.batch_export_subtitle, queuedItems.size),
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(
                    onClick = { if (batchState.isRunning) onCancelBatch() else onDismiss() },
                    modifier = Modifier.testTag("batch_export_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            ExportPresetSelectorRow(
                activePreset = activePreset,
                enabled = controlsEnabled,
                onSelectPreset = onSelectPreset
            )

            // Format & Quality
            ExportSectionLabel(text = stringResource(R.string.editor_export_format))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportFormat.entries.forEach { fmt ->
                    ExportChoiceChip(
                        label = fmt.displayName,
                        sublabel = ".${fmt.extension}",
                        selected = options.format == fmt,
                        enabled = controlsEnabled,
                        onClick = { onUpdateOptions { it.copy(format = fmt) } },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("batch_format_${fmt.name.lowercase()}")
                    )
                }
            }

            AnimatedVisibility(visible = options.format.supportsQuality) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ExportSectionLabel(text = stringResource(R.string.editor_export_quality))
                        Text(
                            text = "${options.quality}%",
                            style = MonoBadgeStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = options.quality.toFloat(),
                        onValueChange = { raw ->
                            val q = raw.roundToInt().coerceIn(ExportOptions.MIN_QUALITY, ExportOptions.MAX_QUALITY)
                            onUpdateOptions { it.copy(quality = q) }
                        },
                        enabled = controlsEnabled,
                        valueRange = ExportOptions.MIN_QUALITY.toFloat()..ExportOptions.MAX_QUALITY.toFloat(),
                        modifier = Modifier.testTag("batch_quality_slider")
                    )
                }
            }

            AnimatedVisibility(visible = options.format == ExportFormat.TIFF_16) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExportSwitchRow(
                        title = stringResource(R.string.editor_export_tiff_deflate_title),
                        subtitle = stringResource(R.string.editor_export_tiff_deflate_desc),
                        checked = options.tiffDeflateCompression,
                        enabled = controlsEnabled,
                        onCheckedChange = { checked ->
                            onUpdateOptions { it.copy(tiffDeflateCompression = checked) }
                        },
                        testTag = "batch_tiff_deflate_switch"
                    )
                    Text(
                        text = stringResource(R.string.editor_export_tiff_unsupported_extras),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("batch_tiff_unsupported_extras_warning")
                    )
                }
            }

            ExportSectionLabel(text = stringResource(R.string.editor_export_resolution))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportScaleMode.entries.forEach { mode ->
                    ExportChoiceChip(
                        label = mode.shortLabel,
                        sublabel = mode.maxLongEdgePx?.let { "≤$it px" } ?: "Native",
                        selected = options.scaleMode == mode,
                        enabled = controlsEnabled,
                        onClick = { onUpdateOptions { it.copy(scaleMode = mode) } },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("batch_scale_${mode.name.lowercase()}")
                    )
                }
            }

            ExportSectionLabel(text = stringResource(R.string.editor_export_color_profile))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportColorProfileOption.entries.forEach { profile ->
                    ExportChoiceChip(
                        label = profile.shortLabel,
                        sublabel = if (profile == ExportColorProfileOption.DISPLAY_P3) "Wide Gamut" else "Universal",
                        selected = options.colorProfile == profile,
                        enabled = controlsEnabled,
                        onClick = { onUpdateOptions { it.copy(colorProfile = profile) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            ExportMetadataModeSelector(
                format = options.format,
                metadataMode = options.effectiveMetadataMode,
                enabled = controlsEnabled,
                onSelectMode = { mode -> onUpdateOptions { it.withMetadataMode(mode) } }
            )

            ExportExtrasSection(
                options = options,
                enabled = controlsEnabled && options.format != ExportFormat.TIFF_16,
                onUpdateOptions = onUpdateOptions
            )

            ExportNamingAndFolderSection(
                sampleDisplayName = queuedItems.firstOrNull()?.displayName ?: "IMG_Batch",
                options = options,
                enabled = controlsEnabled,
                onUpdateOptions = onUpdateOptions
            )

            ExportSwitchRow(
                title = stringResource(R.string.editor_export_16bit_title),
                subtitle = if (hardwareSupports16Bit) {
                    stringResource(R.string.editor_export_16bit_desc)
                } else {
                    stringResource(R.string.editor_pipeline_fallback_badge)
                },
                checked = options.use16BitPipeline && hardwareSupports16Bit,
                enabled = controlsEnabled && hardwareSupports16Bit,
                onCheckedChange = { checked -> onUpdateOptions { it.copy(use16BitPipeline = checked) } },
                testTag = "batch_16bit_switch"
            )

            if (showRecipeSourceControls) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExportSectionLabel(text = stringResource(R.string.batch_export_recipe_source))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ExportChoiceChip(
                            label = BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT.displayName,
                            sublabel = "Per-photo drafts",
                            selected = batchRecipeMode == BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT,
                            enabled = controlsEnabled,
                            onClick = { onSelectRecipeMode(BatchExportRecipeMode.PHOTO_SAVED_DRAFT_OR_DEFAULT) },
                            modifier = Modifier.weight(1f)
                        )
                        ExportChoiceChip(
                            label = BatchExportRecipeMode.APPLY_SHARED_GRAPH.displayName,
                            sublabel = batchRecipeLabel ?: "Pick .pxe file",
                            selected = batchRecipeMode == BatchExportRecipeMode.APPLY_SHARED_GRAPH,
                            enabled = controlsEnabled,
                            onClick = {
                                if (batchRecipeLabel == null) onPickPxeRecipe()
                                else onSelectRecipeMode(BatchExportRecipeMode.APPLY_SHARED_GRAPH)
                            },
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = onPickPxeRecipe,
                            enabled = controlsEnabled,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("batch_load_pxe_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FileOpen,
                                contentDescription = stringResource(R.string.batch_export_import_pxe),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // Live Progress, Summary & Per-Item List
            BatchQueueProgressPanel(
                queuedItems = queuedItems,
                batchState = batchState,
                onCancel = onCancelBatch
            )

            ExportHistorySection(
                history = exportHistory,
                onClearHistory = onClearHistory,
                onOpenDiagnostics = onOpenDiagnostics
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (batchState.isRunning) {
                    OutlinedButton(
                        onClick = onCancelBatch,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("batch_cancel_button")
                    ) {
                        Text(stringResource(R.string.editor_export_cancel))
                    }
                } else {
                    Button(
                        onClick = onStartBatch,
                        enabled = queuedItems.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("batch_start_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.batch_export_start, queuedItems.size))
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}
