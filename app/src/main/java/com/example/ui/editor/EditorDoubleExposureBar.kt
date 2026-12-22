package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.BlendMode
import com.example.core.graph.EditNode
import com.example.core.imaging.DoubleExposureEngine
import com.example.core.imaging.DoubleExposureFitMode
import com.example.core.imaging.DoubleExposureParams
import com.example.core.storage.OverlayAssetStore

/**
 * Compact Double Exposure control dock:
 * - Add / Replace second photo via system Photo Picker (zero permission)
 * - Graceful warning when the referenced second photo file is missing
 * - 9 blend mode chips (Lighten, Darken, Screen, Multiply, Overlay, Soft Light, Add, Subtract, Difference)
 * - Fit / Fill toggle and Flip Horizontal toggle
 */
@Composable
internal fun EditorDoubleExposureBar(
    node: EditNode,
    onPickPhoto: () -> Unit,
    onSelectBlendMode: (BlendMode) -> Unit,
    onUpdateParams: (DoubleExposureParams) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val params = remember(node) { DoubleExposureParams.fromNode(node) }
    val isAssetMissing = remember(params.assetId) {
        params.hasAsset && OverlayAssetStore.resolveFile(context, params.assetId) == null
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("double_exposure_bar")
    ) {
        Column(
            modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!params.hasAsset) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.editor_double_exposure_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onPickPhoto,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("double_exposure_add_photo_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AddPhotoAlternate,
                            contentDescription = stringResource(R.string.editor_double_exposure_add_photo),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.editor_double_exposure_add_photo),
                            maxLines = 1
                        )
                    }
                }
            } else {
                if (isAssetMissing) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .testTag("double_exposure_missing_warning")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = stringResource(R.string.editor_double_exposure_missing_photo),
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.editor_double_exposure_missing_photo),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = onPickPhoto,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                ),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("double_exposure_replace_missing_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.editor_double_exposure_replace_photo),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.editor_double_exposure_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.testTag("double_exposure_blend_strip")
                ) {
                    items(DoubleExposureEngine.DOUBLE_EXPOSURE_BLEND_MODES, key = { it.name }) { mode ->
                        val selected = mode == node.blendMode
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectBlendMode(mode) },
                            label = {
                                Text(
                                    text = blendModeLabel(mode),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1
                                )
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("double_exposure_blend_${mode.name.lowercase()}")
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = params.fitMode == DoubleExposureFitMode.FIT,
                        onClick = {
                            val nextMode = if (params.fitMode == DoubleExposureFitMode.FIT) {
                                DoubleExposureFitMode.FILL
                            } else {
                                DoubleExposureFitMode.FIT
                            }
                            onUpdateParams(params.copy(fitMode = nextMode))
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.AspectRatio,
                                contentDescription = stringResource(R.string.editor_double_exposure_fit_fill),
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = {
                            Text(
                                text = if (params.fitMode == DoubleExposureFitMode.FIT) {
                                    stringResource(R.string.editor_double_exposure_fit)
                                } else {
                                    stringResource(R.string.editor_double_exposure_fill)
                                },
                                maxLines = 1
                            )
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("double_exposure_fit_toggle")
                    )

                    FilterChip(
                        selected = params.flipHorizontal,
                        onClick = {
                            onUpdateParams(params.copy(flipHorizontal = !params.flipHorizontal))
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Flip,
                                contentDescription = stringResource(R.string.editor_double_exposure_flip),
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(R.string.editor_double_exposure_flip),
                                maxLines = 1
                            )
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("double_exposure_flip_toggle")
                    )

                    Spacer(Modifier.weight(1f))

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable(onClick = onPickPhoto)
                            .testTag("double_exposure_replace_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AddPhotoAlternate,
                                contentDescription = stringResource(R.string.editor_double_exposure_replace_photo),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.editor_double_exposure_replace_photo),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun blendModeLabel(mode: BlendMode): String = when (mode) {
    BlendMode.LIGHTEN -> stringResource(R.string.blend_mode_lighten)
    BlendMode.DARKEN -> stringResource(R.string.blend_mode_darken)
    BlendMode.SCREEN -> stringResource(R.string.blend_mode_screen)
    BlendMode.MULTIPLY -> stringResource(R.string.blend_mode_multiply)
    BlendMode.OVERLAY -> stringResource(R.string.blend_mode_overlay)
    BlendMode.SOFT_LIGHT -> stringResource(R.string.blend_mode_soft_light)
    BlendMode.ADD -> stringResource(R.string.blend_mode_add)
    BlendMode.SUBTRACT -> stringResource(R.string.blend_mode_subtract)
    BlendMode.DIFFERENCE -> stringResource(R.string.blend_mode_difference)
    BlendMode.NORMAL -> mode.displayName
    BlendMode.LUMINOSITY -> mode.displayName
    BlendMode.COLOR -> mode.displayName
}
