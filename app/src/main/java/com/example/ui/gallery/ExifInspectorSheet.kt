package com.example.ui.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import com.example.core.common.UriFileHelper
import com.example.domain.model.ExifSummary
import com.example.domain.model.PhotoAsset
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExifInspectorBottomSheet(
    state: ExifInspectorState,
    onOpenInEditor: (PhotoAsset) -> Unit,
    onDismiss: () -> Unit,
    onOpenQuickViewer: ((PhotoAsset) -> Unit)? = null
) {
    if (state is ExifInspectorState.Hidden) return

    val spacing = LocalStudioSpacing.current
    val photo = when (state) {
        is ExifInspectorState.Loading -> state.photo
        is ExifInspectorState.Loaded -> state.photo
        is ExifInspectorState.Error -> state.photo
        ExifInspectorState.Hidden -> return
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.screenEdge)
                .padding(bottom = spacing.xl)
                .testTag("exif_inspector_sheet")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.exif_sheet_title),
                        style = MonoBadgeStyle,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = photo.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                FormatBadge(
                    format = photo.format,
                    label = photo.format.badgeLabel ?: photo.format.displayLabel
                )
            }

            Spacer(modifier = Modifier.height(spacing.md))

            when (state) {
                is ExifInspectorState.Loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = spacing.xl),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                is ExifInspectorState.Error -> {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(spacing.md)
                        )
                    }
                }
                is ExifInspectorState.Loaded -> {
                    ExifMetadataContent(summary = state.summary)
                }
                ExifInspectorState.Hidden -> Unit
            }

            Spacer(modifier = Modifier.height(spacing.lg))

            if (onOpenQuickViewer != null) {
                androidx.compose.material3.OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenQuickViewer(photo)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("exif_open_quick_viewer_button")
                ) {
                    Text(stringResource(R.string.gallery_quick_viewer_open))
                }
                Spacer(modifier = Modifier.height(spacing.xs))
            }

            Button(
                onClick = {
                    onDismiss()
                    onOpenInEditor(photo)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("exif_open_editor_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Icon(imageVector = Icons.Rounded.Edit, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.exif_open_editor))
            }
        }
    }
}

@Composable
private fun ExifMetadataContent(summary: ExifSummary) {
    val spacing = LocalStudioSpacing.current
    val unknown = stringResource(R.string.exif_unknown)

    Text(
        text = stringResource(R.string.exif_section_optics),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(spacing.sm))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm)
    ) {
        OpticsPill(
            label = stringResource(R.string.exif_label_iso),
            value = summary.iso ?: "—",
            modifier = Modifier.weight(1f)
        )
        OpticsPill(
            label = stringResource(R.string.exif_label_shutter),
            value = summary.shutterSpeed ?: "—",
            modifier = Modifier.weight(1f)
        )
        OpticsPill(
            label = stringResource(R.string.exif_label_aperture),
            value = summary.aperture ?: "—",
            modifier = Modifier.weight(1f)
        )
        OpticsPill(
            label = stringResource(R.string.exif_label_focal),
            value = summary.focalLength ?: "—",
            modifier = Modifier.weight(1f)
        )
    }

    Spacer(modifier = Modifier.height(spacing.md))

    Text(
        text = stringResource(R.string.exif_section_file),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(spacing.sm))

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            val resValue = if (summary.width > 0 && summary.height > 0) {
                "${summary.width} × ${summary.height} px"
            } else {
                unknown
            }
            ExifKeyValueRow(stringResource(R.string.exif_label_resolution), resValue)
            ExifKeyValueRow(
                stringResource(R.string.exif_label_megapixels),
                UriFileHelper.formatMegapixels(summary.width, summary.height)
            )
            ExifKeyValueRow(
                stringResource(R.string.exif_label_size),
                UriFileHelper.formatFileSize(summary.sizeBytes)
            )
            ExifKeyValueRow(
                stringResource(R.string.exif_label_format),
                summary.format.displayLabel
            )
            ExifKeyValueRow(
                stringResource(R.string.exif_label_color_space),
                summary.colorSpaceName ?: unknown
            )
            ExifKeyValueRow(
                stringResource(R.string.exif_label_camera),
                summary.cameraFullName ?: unknown
            )
            summary.lensModel?.let { lens ->
                ExifKeyValueRow(
                    stringResource(R.string.exif_label_lens),
                    lens
                )
            }
            summary.bitDepthLabel?.let { bitDepth ->
                ExifKeyValueRow(
                    stringResource(R.string.exif_label_bit_depth),
                    bitDepth
                )
            }
            summary.rawPipelineLabel?.let { pipeline ->
                ExifKeyValueRow(
                    stringResource(R.string.exif_label_raw_pipeline),
                    pipeline
                )
            }
            ExifKeyValueRow(
                stringResource(R.string.exif_label_date),
                summary.dateTimeOriginal ?: unknown
            )
            ExifKeyValueRow(
                label = stringResource(R.string.exif_label_path),
                value = summary.filePath ?: unknown,
                isLast = true
            )
        }
    }
}

@Composable
private fun OpticsPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MonoBadgeStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ExifKeyValueRow(
    label: String,
    value: String,
    isLast: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 16.dp)
        )
        Text(
            text = value,
            style = MonoSpecStyle,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f, fill = false),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
    if (!isLast) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
}
