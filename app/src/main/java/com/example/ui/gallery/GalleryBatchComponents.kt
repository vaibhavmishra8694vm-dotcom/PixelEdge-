package com.example.ui.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle

/**
 * Floating bottom action bar shown in Gallery multi-selection mode.
 */
@Composable
fun GalleryBatchSelectionBar(
    selectedCount: Int,
    recipeLabel: String?,
    onImportPxe: () -> Unit,
    onClearRecipe: () -> Unit,
    onBatchExport: () -> Unit,
    modifier: Modifier = Modifier,
    selectionRating: Int = 0,
    selectionFlag: com.example.domain.model.PhotoFlag = com.example.domain.model.PhotoFlag.NONE,
    selectionColor: com.example.domain.model.PhotoColorLabel = com.example.domain.model.PhotoColorLabel.NONE,
    onRateSelected: ((Int) -> Unit)? = null,
    onFlagSelected: ((com.example.domain.model.PhotoFlag) -> Unit)? = null,
    onColorSelected: ((com.example.domain.model.PhotoColorLabel) -> Unit)? = null,
    onAddSelectedToAlbum: (() -> Unit)? = null,
    onBulkApply: (() -> Unit)? = null
) {
    val studioColors = LocalStudioColors.current
    Surface(
        modifier = modifier
            .widthIn(max = 580.dp)
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("gallery_batch_selection_bar"),
        shape = RoundedCornerShape(18.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (selectedCount > 0 && onRateSelected != null && onFlagSelected != null && onColorSelected != null && onAddSelectedToAlbum != null) {
                QuickCurationRow(
                    currentRating = selectionRating,
                    currentFlag = selectionFlag,
                    currentColor = selectionColor,
                    onTapStar = onRateSelected,
                    onTapFlag = onFlagSelected,
                    onTapColor = onColorSelected,
                    onAddToAlbum = onAddSelectedToAlbum,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.gallery_selected_count, selectedCount),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = recipeLabel ?: "Per-photo drafts",
                        style = MonoBadgeStyle,
                        color = if (recipeLabel != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (recipeLabel != null) {
                    IconButton(
                        onClick = onClearRecipe,
                        modifier = Modifier.testTag("gallery_clear_recipe_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (onBulkApply != null) {
                    IconButton(
                        onClick = onBulkApply,
                        enabled = selectedCount > 0,
                        modifier = Modifier.testTag("gallery_bulk_apply_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentPaste,
                            contentDescription = stringResource(R.string.bulk_apply_button),
                            tint = if (selectedCount > 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            }
                        )
                    }
                }

                IconButton(
                    onClick = onImportPxe,
                    modifier = Modifier.testTag("gallery_import_pxe_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileOpen,
                        contentDescription = stringResource(R.string.batch_export_import_pxe),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                Button(
                    onClick = onBatchExport,
                    enabled = selectedCount > 0,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gallery_batch_export_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.gallery_batch_export_cta),
                        maxLines = 1
                    )
                }
            }
        }
    }
}
