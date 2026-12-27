package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.imaging.ExportColorProfileOption
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPhase
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportProgressState
import com.example.core.imaging.ExportScaleMode
import com.example.core.imaging.HeicCapability
import com.example.core.imaging.UltraHdrEligibility
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Full-resolution Pro Export sheet supporting presets, format, compression quality,
 * resolution scale, 16-bit FP16 linear working pipeline toggle, sRGB / Display P3 color profile,
 * 3-mode metadata/EXIF control, export history, batch look apply, and MediaStore + SAF saving.
 */
@Composable
fun EditorExportSheet(
    visible: Boolean,
    displayName: String,
    sourceFullWidth: Int,
    sourceFullHeight: Int,
    hardwareSupports16Bit: Boolean,
    graph: EditGraph,
    activePreset: ExportPresetProfile?,
    options: ExportOptions,
    exportState: ExportProgressState,
    exportHistory: List<ExportHistoryRecord>,
    onSelectPreset: (ExportPresetProfile) -> Unit,
    onUpdateOptions: ((ExportOptions) -> ExportOptions) -> Unit,
    onStartMediaStoreExport: () -> Unit,
    onStartSafExport: (suggestedFileName: String, mimeType: String) -> Unit,
    onOpenBatchPicker: () -> Unit,
    onCancelExport: () -> Unit,
    onClearHistory: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
    ultraHdrEligibility: UltraHdrEligibility = UltraHdrEligibility.evaluate(
        sdkInt = android.os.Build.VERSION.SDK_INT,
        isLinearRawSource = false,
        hasMeaningfulHighlights = false
    ),
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return

    val dimPlan = remember(sourceFullWidth, sourceFullHeight, graph, options.scaleMode, options.targetWidthPx, options.targetHeightPx) {
        ExportPlanner.computeDimensionPlan(
            sourceWidth = sourceFullWidth,
            sourceHeight = sourceFullHeight,
            graph = graph,
            options = options
        )
    }
    val estBytes = remember(
        dimPlan.outputWidth,
        dimPlan.outputHeight,
        options.format,
        options.quality,
        options.tiffDeflateCompression
    ) {
        ExportPlanner.estimateOutputBytes(
            outputWidth = dimPlan.outputWidth,
            outputHeight = dimPlan.outputHeight,
            format = options.format,
            quality = options.quality,
            tiffDeflateCompression = options.tiffDeflateCompression
        )
    }
    val estLabel = remember(estBytes) { ExportPlanner.formatEstimatedSize(estBytes) }
    val suggestedName = remember(displayName, options) {
        ExportPlanner.buildSuggestedFileName(displayName, options)
    }
    val controlsEnabled = !exportState.isRunning

    Column(
        modifier = modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("editor_export_sheet"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.editor_export_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(
                            R.string.editor_export_subtitle,
                            String.format(
                                Locale.US,
                                "%d×%d (%.1f MP) • %s",
                                dimPlan.outputWidth,
                                dimPlan.outputHeight,
                                dimPlan.megapixels,
                                estLabel
                            )
                        ),
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("export_dimension_summary")
                    )
                }
                IconButton(
                    onClick = { if (exportState.isRunning) onCancelExport() else onDismiss() },
                    modifier = Modifier.testTag("export_close_button")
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

            val heicCapability = remember { HeicCapability.detect() }
            ExportSectionLabel(text = stringResource(R.string.editor_export_format))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ExportFormat.entries.chunked(3).forEach { rowFormats ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowFormats.forEach { fmt ->
                            val fmtAvailable = when (fmt) {
                                ExportFormat.HEIC -> heicCapability.supported
                                ExportFormat.ULTRA_HDR_JPEG -> ultraHdrEligibility.supported
                                else -> true
                            }
                            val sublabel = if (!fmtAvailable) {
                                stringResource(R.string.export_format_sub_unavailable)
                            } else {
                                when (fmt) {
                                    ExportFormat.JPEG -> stringResource(R.string.export_format_sub_lossy)
                                    ExportFormat.PNG -> stringResource(R.string.export_format_sub_lossless)
                                    ExportFormat.WEBP -> stringResource(R.string.export_format_sub_lossy)
                                    ExportFormat.TIFF_16 -> stringResource(R.string.export_format_sub_tiff16)
                                    ExportFormat.HEIC -> stringResource(R.string.export_format_sub_heic)
                                    ExportFormat.ULTRA_HDR_JPEG -> stringResource(R.string.export_format_sub_uhdr)
                                }
                            }
                            ExportChoiceChip(
                                label = fmt.displayName,
                                sublabel = sublabel,
                                selected = options.format == fmt,
                                enabled = controlsEnabled && fmtAvailable,
                                onClick = { onUpdateOptions { it.copy(format = fmt) } },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("export_format_${fmt.name.lowercase()}")
                            )
                        }
                        repeat((3 - rowFormats.size).coerceAtLeast(0)) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }

                val formatNote: String? = when {
                    options.format == ExportFormat.HEIC && !heicCapability.supported ->
                        stringResource(R.string.export_format_note_heic_unsupported)
                    options.format == ExportFormat.HEIC ->
                        stringResource(R.string.export_format_note_heic_srgb)
                    options.format == ExportFormat.ULTRA_HDR_JPEG && ultraHdrEligibility.supported ->
                        stringResource(R.string.export_format_note_uhdr_ready)
                    options.format == ExportFormat.ULTRA_HDR_JPEG && !ultraHdrEligibility.hasApiSupport ->
                        stringResource(R.string.export_format_note_uhdr_needs_api)
                    options.format == ExportFormat.ULTRA_HDR_JPEG ->
                        stringResource(R.string.export_format_note_uhdr_needs_raw)
                    !ultraHdrEligibility.hasApiSupport ->
                        stringResource(R.string.export_format_note_uhdr_needs_api)
                    !ultraHdrEligibility.hasRealHdrSource ->
                        stringResource(R.string.export_format_note_uhdr_needs_raw)
                    !heicCapability.supported ->
                        stringResource(R.string.export_format_note_heic_unsupported)
                    else -> null
                }
                if (formatNote != null) {
                    Text(
                        text = formatNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .testTag("export_format_capability_note")
                    )
                }
                Text(
                    text = stringResource(R.string.export_format_note_avif_unavailable),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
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
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("export_quality_value")
                        )
                    }
                    Slider(
                        value = options.quality.toFloat(),
                        onValueChange = { raw ->
                            val q = raw.roundToInt().coerceIn(
                                ExportOptions.MIN_QUALITY,
                                ExportOptions.MAX_QUALITY
                            )
                            onUpdateOptions { it.copy(quality = q) }
                        },
                        enabled = controlsEnabled,
                        valueRange = ExportOptions.MIN_QUALITY.toFloat()..ExportOptions.MAX_QUALITY.toFloat(),
                        modifier = Modifier.testTag("export_quality_slider")
                    )
                }
            }

            AnimatedVisibility(visible = options.format == ExportFormat.TIFF_16) {
                val skippedFeatures = remember(graph, options) {
                    com.example.core.imaging.FullResExportEngine.detectUnsupportedTiff16Features(graph, options)
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExportSwitchRow(
                        title = stringResource(R.string.editor_export_tiff_deflate_title),
                        subtitle = stringResource(R.string.editor_export_tiff_deflate_desc),
                        checked = options.tiffDeflateCompression,
                        enabled = controlsEnabled,
                        onCheckedChange = { checked ->
                            onUpdateOptions { it.copy(tiffDeflateCompression = checked) }
                        },
                        testTag = "export_tiff_deflate_switch"
                    )
                    Text(
                        text = if (skippedFeatures.isNotEmpty()) {
                            stringResource(
                                R.string.editor_export_tiff_skipped_active,
                                skippedFeatures.joinToString(", ")
                            )
                        } else {
                            stringResource(R.string.editor_export_tiff_unsupported_extras)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("export_tiff_unsupported_extras_warning")
                    )
                }
            }

            ExportSectionLabel(text = stringResource(R.string.editor_export_resolution))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportScaleMode.entries.forEach { mode ->
                    val modePlan = remember(sourceFullWidth, sourceFullHeight, graph, mode) {
                        ExportPlanner.computeDimensionPlan(sourceFullWidth, sourceFullHeight, graph, mode)
                    }
                    ExportChoiceChip(
                        label = mode.shortLabel,
                        sublabel = "${modePlan.outputWidth}×${modePlan.outputHeight}",
                        selected = options.scaleMode == mode,
                        enabled = controlsEnabled,
                        onClick = { onUpdateOptions { it.copy(scaleMode = mode) } },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("export_scale_${mode.name.lowercase()}")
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
                        modifier = Modifier
                            .weight(1f)
                            .testTag("export_color_${profile.name.lowercase()}")
                    )
                }
            }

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
                testTag = "export_16bit_switch"
            )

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
                sampleDisplayName = displayName,
                options = options,
                enabled = controlsEnabled,
                onUpdateOptions = onUpdateOptions
            )

            AnimatedVisibility(visible = exportState.phase != ExportPhase.IDLE) {
                ExportStatusCard(
                    state = exportState,
                    onCancel = onCancelExport
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { onStartSafExport(suggestedName, options.format.mimeType) },
                    enabled = controlsEnabled,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("export_saf_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.editor_export_save_as),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Button(
                    onClick = onStartMediaStoreExport,
                    enabled = controlsEnabled,
                    modifier = Modifier
                        .weight(1.25f)
                        .minimumInteractiveComponentSize()
                        .testTag("export_gallery_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.editor_export_save_gallery),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenBatchPicker,
                enabled = controlsEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("editor_export_batch_apply_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Collections,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.editor_export_batch_apply))
            }

            ExportHistorySection(
                history = exportHistory,
                onClearHistory = onClearHistory,
                onOpenDiagnostics = onOpenDiagnostics
            )
            Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun ExportStatusCard(
    state: ExportProgressState,
    onCancel: () -> Unit
) {
    val studioColors = LocalStudioColors.current
    val borderColor = when (state.phase) {
        ExportPhase.COMPLETE -> studioColors.success
        ExportPhase.ERROR -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("export_status_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (state.phase) {
                        ExportPhase.COMPLETE -> Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = studioColors.success,
                            modifier = Modifier.size(18.dp)
                        )
                        ExportPhase.ERROR -> Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        else -> Unit
                    }
                    val message = when (state.phase) {
                        ExportPhase.COMPLETE -> {
                            val res = state.lastResult
                            if (res != null) {
                                stringResource(
                                    R.string.editor_export_done,
                                    res.displayName,
                                    res.outputWidth,
                                    res.outputHeight,
                                    ExportPlanner.formatEstimatedSize(res.fileSizeBytes)
                                )
                            } else {
                                state.statusMessage
                            }
                        }
                        ExportPhase.ERROR -> state.errorMessage ?: state.statusMessage
                        else -> state.statusMessage
                    }
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (state.isRunning) {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("export_cancel_button")
                    ) {
                        Text(stringResource(R.string.editor_export_cancel))
                    }
                }
            }

            if (state.isRunning) {
                LinearProgressIndicator(
                    progress = { state.fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("export_progress_bar")
                )
            }
        }
    }
}
