package com.example.ui.editor

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BlurCircular
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.WbCloudy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.R
import com.example.core.graph.EditLayer
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SubjectMaskTarget
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import kotlin.math.roundToInt

/**
 * Always-visible indicator docked above the bottom strip whenever a non-base common layer
 * is active, with a faint red mask Overlay toggle and a 1-tap X to return to "Photo".
 */
@Composable
fun ActiveLayerIndicatorBar(
    layer: EditLayer,
    showOverlay: Boolean,
    onToggleOverlay: () -> Unit,
    onClearActiveLayer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val overlayTint = colorScheme.error
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("active_layer_indicator_bar"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = colorScheme.primaryContainer,
            border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.5f)),
            modifier = Modifier.weight(1f, fill = false)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 12.dp, end = 2.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Layers,
                    contentDescription = null,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.editor_common_layer_active_chip, layer.name),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                )
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .clickable(onClick = onClearActiveLayer)
                        .testTag("active_layer_clear_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.editor_common_layer_clear_active),
                        tint = colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = if (showOverlay) overlayTint.copy(alpha = 0.16f) else colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                width = 1.dp,
                color = if (showOverlay) overlayTint.copy(alpha = 0.65f) else colorScheme.outlineVariant
            ),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onToggleOverlay)
                .testTag("active_layer_overlay_toggle")
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = if (showOverlay) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                    contentDescription = stringResource(R.string.editor_common_layer_overlay_desc),
                    tint = if (showOverlay) overlayTint else colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.editor_common_layer_overlay),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (showOverlay) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (showOverlay) overlayTint else colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Snapseed-style horizontal strip (~100dp high) for the Layers tab:
 * "Photo" base chip, drag-reorderable common layer chips with mini mask previews + menu,
 * and "+ New layer" chip (up to [EditLayer.MAX_LAYERS]).
 */
@Composable
fun LayersHorizontalStrip(
    layers: List<EditLayer>,
    activeLayerId: String?,
    photoBitmap: Bitmap?,
    onSelectLayer: (String?) -> Unit,
    onNewLayerClick: () -> Unit,
    onRenameLayer: (String) -> Unit,
    onToggleInvert: (String) -> Unit,
    onToggleVisibility: (String) -> Unit,
    onOpenOpacity: (String) -> Unit,
    onEditMask: (String) -> Unit,
    onDuplicateLayer: (String) -> Unit,
    onRequestDelete: (String) -> Unit,
    onReorderLayers: (Int, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = colorScheme.primary
    val sortedLayers = remember(layers) { layers.sortedBy { it.order } }
    val canAdd = sortedLayers.size < EditLayer.MAX_LAYERS
    val chipStepPx = with(LocalDensity.current) { 94.dp.toPx() }
    var draggingLayerId by remember { mutableStateOf<String?>(null) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(104.dp)
            .testTag("editor_layers_strip"),
        contentAlignment = Alignment.Center
    ) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            item(key = "common_layer_photo") {
                val isSelected = activeLayerId == null
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) accent.copy(alpha = 0.14f) else colorScheme.surfaceContainer,
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) accent else colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .width(74.dp)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectLayer(null) }
                        .testTag("common_layer_chip_photo")
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(38.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colorScheme.surfaceContainerHighest),
                            contentAlignment = Alignment.Center
                        ) {
                            if (photoBitmap != null && !photoBitmap.isRecycled) {
                                val thumb = remember(photoBitmap) { photoBitmap.asImageBitmap() }
                                Image(
                                    bitmap = thumb,
                                    contentDescription = stringResource(R.string.editor_common_layer_photo),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Wallpaper,
                                    contentDescription = stringResource(R.string.editor_common_layer_photo),
                                    tint = colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.editor_common_layer_photo),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (isSelected) accent else colorScheme.onSurface,
                            maxLines = 2,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            itemsIndexed(sortedLayers, key = { _, layer -> layer.id }) { index, layer ->
                val isSelected = activeLayerId == layer.id
                val isDragging = draggingLayerId == layer.id
                var menuExpanded by remember { mutableStateOf(false) }

                Box(
                    modifier = Modifier
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            translationX = if (isDragging) dragOffsetX else 0f
                            scaleX = if (isDragging) 1.05f else 1f
                            scaleY = if (isDragging) 1.05f else 1f
                        }
                        .pointerInput(layer.id, sortedLayers.size) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    draggingLayerId = layer.id
                                    dragOffsetX = 0f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragOffsetX += dragAmount.x
                                    val curIdx = sortedLayers.indexOfFirst { it.id == layer.id }
                                    if (curIdx >= 0) {
                                        if (dragOffsetX > chipStepPx && curIdx < sortedLayers.lastIndex) {
                                            onReorderLayers(curIdx, curIdx + 1)
                                            dragOffsetX -= chipStepPx
                                        } else if (dragOffsetX < -chipStepPx && curIdx > 0) {
                                            onReorderLayers(curIdx, curIdx - 1)
                                            dragOffsetX += chipStepPx
                                        }
                                    }
                                },
                                onDragEnd = {
                                    draggingLayerId = null
                                    dragOffsetX = 0f
                                },
                                onDragCancel = {
                                    draggingLayerId = null
                                    dragOffsetX = 0f
                                }
                            )
                        }
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) accent.copy(alpha = 0.14f) else colorScheme.surfaceContainer,
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) accent else colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .widthIn(min = 82.dp, max = 104.dp)
                            .alpha(if (layer.isVisible) 1f else 0.55f)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelectLayer(layer.id) }
                            .testTag("common_layer_chip_${layer.id}")
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colorScheme.surfaceContainerHighest)
                            ) {
                                LayerMaskPreviewThumbnail(
                                    layer = layer,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (!layer.isVisible) {
                                    Icon(
                                        imageVector = Icons.Outlined.VisibilityOff,
                                        contentDescription = stringResource(R.string.editor_common_layer_hidden_badge),
                                        tint = colorScheme.error,
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(3.dp)
                                            .size(13.dp)
                                    )
                                } else if (layer.inverted) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = colorScheme.surface.copy(alpha = 0.84f),
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(2.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.editor_common_layer_inverted_badge),
                                            style = MonoBadgeStyle.copy(fontSize = 8.sp),
                                            color = colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .minimumInteractiveComponentSize()
                                        .clip(CircleShape)
                                        .clickable { menuExpanded = true }
                                        .testTag("common_layer_menu_${layer.id}"),
                                    contentAlignment = Alignment.TopEnd
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = colorScheme.surface.copy(alpha = 0.78f),
                                        modifier = Modifier.padding(2.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreVert,
                                            contentDescription = stringResource(R.string.editor_common_layer_menu),
                                            tint = colorScheme.onSurface,
                                            modifier = Modifier
                                                .padding(2.dp)
                                                .size(14.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = layer.name,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    lineHeight = 13.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (isSelected) accent else colorScheme.onSurface,
                                maxLines = 2,
                                softWrap = true,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_common_layer_rename)) },
                            onClick = { menuExpanded = false; onRenameLayer(layer.id) }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_common_layer_invert)) },
                            onClick = { menuExpanded = false; onToggleInvert(layer.id) }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (layer.isVisible) R.string.editor_common_layer_hide
                                        else R.string.editor_common_layer_show
                                    )
                                )
                            },
                            onClick = { menuExpanded = false; onToggleVisibility(layer.id) }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_common_layer_opacity)) },
                            onClick = { menuExpanded = false; onOpenOpacity(layer.id) }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_common_layer_edit_mask)) },
                            onClick = { menuExpanded = false; onEditMask(layer.id) }
                        )
                        if (index > 0) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_common_layer_move_left)) },
                                onClick = { menuExpanded = false; onReorderLayers(index, index - 1) }
                            )
                        }
                        if (index < sortedLayers.lastIndex) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_common_layer_move_right)) },
                                onClick = { menuExpanded = false; onReorderLayers(index, index + 1) }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_common_layer_duplicate)) },
                            enabled = canAdd,
                            onClick = { menuExpanded = false; onDuplicateLayer(layer.id) }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.editor_common_layer_delete),
                                    color = colorScheme.error
                                )
                            },
                            onClick = { menuExpanded = false; onRequestDelete(layer.id) }
                        )
                    }
                }
            }

            item(key = "common_layer_new") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, if (canAdd) colorScheme.outline else colorScheme.outlineVariant),
                    modifier = Modifier
                        .width(86.dp)
                        .height(78.dp)
                        .alpha(if (canAdd) 1f else 0.5f)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onNewLayerClick)
                        .testTag("common_layer_new_button")
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.editor_common_layer_new),
                            tint = accent,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = stringResource(
                                if (canAdd) R.string.editor_common_layer_new
                                else R.string.editor_common_layer_max_reached
                            ),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                lineHeight = 12.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LayerMaskPreviewThumbnail(
    layer: EditLayer,
    modifier: Modifier = Modifier
) {
    val stack = remember(layer.maskStack, layer.inverted) { layer.effectiveMaskStack() }
    val previewBitmap = remember(stack) {
        if (stack == null || !stack.hasActiveMask) return@remember null
        val w = 48
        val h = 32
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val v = (y + 0.5f) / h.toFloat()
            for (x in 0 until w) {
                val u = (x + 0.5f) / w.toFloat()
                val m = MaskEngine.evaluateStackAt(stack, u, v, w.toFloat() / h.toFloat()).coerceIn(0f, 1f)
                val c = (m * 255f).roundToInt().coerceIn(0, 255)
                pixels[y * w + x] = AndroidColor.argb(255, c, c, c)
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        bmp
    }
    val studioColors = LocalStudioColors.current
    if (previewBitmap != null) {
        Image(
            bitmap = previewBitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.editor_simple_layers_mask_preview_desc),
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.background(studioColors.overlayBorder.copy(alpha = 0.25f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(R.string.editor_common_layer_empty_mask_badge),
                style = MonoBadgeStyle.copy(fontSize = 9.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun CommonLayerDialogsHost(
    isNewLayerMenuVisible: Boolean,
    renameLayer: EditLayer?,
    opacityLayer: EditLayer?,
    deleteLayer: EditLayer?,
    onDismissNewLayerMenu: () -> Unit,
    onCreateSubjectLayer: (SubjectMaskTarget) -> Unit,
    onCreateToolLayer: (MaskToolMode) -> Unit,
    onDismissRename: () -> Unit,
    onConfirmRename: (String, String) -> Unit,
    onDismissOpacity: () -> Unit,
    onChangeOpacity: (String, Float) -> Unit,
    onDismissDelete: () -> Unit,
    onConfirmDelete: (String) -> Unit
) {
    if (isNewLayerMenuVisible) {
        AlertDialog(
            onDismissRequest = onDismissNewLayerMenu,
            title = { Text(stringResource(R.string.editor_common_layer_new_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.editor_common_layer_new_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val choices = listOf(
                        Triple(Icons.Rounded.Person, R.string.editor_common_layer_mask_subject) { onCreateSubjectLayer(SubjectMaskTarget.SUBJECT) },
                        Triple(Icons.Rounded.Wallpaper, R.string.editor_common_layer_mask_background) { onCreateSubjectLayer(SubjectMaskTarget.BACKGROUND) },
                        Triple(Icons.Rounded.WbCloudy, R.string.editor_common_layer_mask_sky) { onCreateSubjectLayer(SubjectMaskTarget.SKY) },
                        Triple(Icons.Rounded.BlurCircular, R.string.editor_common_layer_mask_radial) { onCreateToolLayer(MaskToolMode.RADIAL) },
                        Triple(Icons.Rounded.Gradient, R.string.editor_common_layer_mask_linear) { onCreateToolLayer(MaskToolMode.LINEAR) },
                        Triple(Icons.Rounded.Brush, R.string.editor_common_layer_mask_brush) { onCreateToolLayer(MaskToolMode.BRUSH) },
                        Triple(Icons.Rounded.Gesture, R.string.editor_common_layer_mask_lasso) { onCreateToolLayer(MaskToolMode.LASSO) },
                        Triple(Icons.Rounded.CropSquare, R.string.editor_common_layer_mask_shape) { onCreateToolLayer(MaskToolMode.SHAPE) },
                        Triple(Icons.Rounded.AutoFixHigh, R.string.editor_common_layer_mask_wand) { onCreateToolLayer(MaskToolMode.MAGIC_WAND) }
                    )
                    choices.chunked(3).forEach { row ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            row.forEach { (icon, labelRes, action) ->
                                NewLayerMaskChoiceButton(
                                    icon = icon,
                                    label = stringResource(labelRes),
                                    onClick = action,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissNewLayerMenu) {
                    Text(stringResource(R.string.editor_common_layer_cancel))
                }
            }
        )
    }

    if (renameLayer != null) {
        var text by remember(renameLayer.id) { mutableStateOf(renameLayer.name) }
        AlertDialog(
            onDismissRequest = onDismissRename,
            title = { Text(stringResource(R.string.editor_common_layer_rename_title)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(EditLayer.MAX_NAME_LENGTH) },
                    label = { Text(stringResource(R.string.editor_common_layer_rename_hint)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("common_layer_rename_input")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onConfirmRename(renameLayer.id, text) },
                    enabled = text.isNotBlank()
                ) {
                    Text(stringResource(R.string.editor_common_layer_save))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRename) {
                    Text(stringResource(R.string.editor_common_layer_cancel))
                }
            }
        )
    }

    if (opacityLayer != null) {
        var sliderVal by remember(opacityLayer.id) { mutableFloatStateOf(opacityLayer.clampedOpacity) }
        AlertDialog(
            onDismissRequest = onDismissOpacity,
            title = { Text(stringResource(R.string.editor_common_layer_opacity_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${opacityLayer.name}  •  ${(sliderVal * 100f).roundToInt()}%",
                        style = MonoBadgeStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Slider(
                        value = sliderVal,
                        onValueChange = {
                            sliderVal = it
                            onChangeOpacity(opacityLayer.id, it)
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier.testTag("common_layer_opacity_slider")
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissOpacity) {
                    Text(stringResource(R.string.editor_common_layer_save))
                }
            }
        )
    }

    if (deleteLayer != null) {
        AlertDialog(
            onDismissRequest = onDismissDelete,
            title = { Text(stringResource(R.string.editor_common_layer_delete_title, deleteLayer.name)) },
            text = { Text(stringResource(R.string.editor_common_layer_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = { onConfirmDelete(deleteLayer.id) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("common_layer_delete_confirm")
                ) {
                    Text(stringResource(R.string.editor_common_layer_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDelete) {
                    Text(stringResource(R.string.editor_common_layer_cancel))
                }
            }
        )
    }
}

@Composable
private fun NewLayerMaskChoiceButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag("new_layer_mask_${label.lowercase()}")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 13.sp),
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2
            )
        }
    }
}
