package com.example.ui.editor

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FilterTiltShift
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.InvertColors
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditNode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskShapeKind
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SubjectSegmentationEngine
import com.example.ui.theme.LocalStudioColors

/**
 * Compact Snapseed-style "Layers" bottom sheet capped at ~45% of screen height.
 * Shows only:
 *   - Title "Layers"
 *   - Active tool's masks (or "No masks created") with preview, eye toggle, and Invert/Rename/Delete menu
 *   - Base "Photo" row with the photo thumbnail
 *   - "Create" section with 2x2 grid (Subject, Background, Radial, Linear) + Sky and Brush under "More"
 */
@Composable
fun EditorSimpleLayersSheet(
    visible: Boolean,
    node: EditNode?,
    photoBitmap: Bitmap?,
    onSelectMask: (String) -> Unit,
    onToggleMaskEnabled: (String) -> Unit,
    onInvertMask: (String) -> Unit,
    onRenameMask: (String, String) -> Unit,
    onDeleteMask: (String) -> Unit,
    onCreateSubjectMask: (SubjectMaskTarget) -> Unit,
    onCreateToolMask: (MaskToolMode) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var renameTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

    BackHandler(enabled = visible && renameTarget == null) {
        onDismiss()
    }

    DimmedCompactBottomSheetOverlay(
        visible = visible,
        title = stringResource(R.string.editor_simple_layers_title),
        sheetTestTag = "editor_simple_layers_sheet",
        onDismiss = onDismiss,
        modifier = modifier
    ) {
        val colorScheme = MaterialTheme.colorScheme
        val components = node?.effectiveMaskStack()?.components.orEmpty()
        val displayLabels = rememberMaskDisplayLabels(components)
        var showMoreCreate by remember { mutableStateOf(false) }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (components.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("simple_layers_empty_state")
                ) {
                    Text(
                        text = stringResource(R.string.editor_simple_layers_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 16.dp, horizontal = 12.dp)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    components.forEachIndexed { index, component ->
                        val readableName = displayLabels.getOrElse(index) { component.label }
                        SimpleMaskLayerRow(
                            component = component,
                            displayName = readableName,
                            onSelect = { onSelectMask(component.id) },
                            onToggleEnabled = { onToggleMaskEnabled(component.id) },
                            onInvert = { onInvertMask(component.id) },
                            onRenameClick = { renameTarget = component.id to readableName },
                            onDelete = { onDeleteMask(component.id) }
                        )
                    }
                }
            }

            // Base "Photo" row with the photo thumbnail
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .testTag("simple_layers_base_photo_row")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val photoDesc = stringResource(R.string.editor_simple_layers_base_photo_desc)
                    if (photoBitmap != null) {
                        Image(
                            bitmap = photoBitmap.asImageBitmap(),
                            contentDescription = photoDesc,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colorScheme.surfaceContainerHigh)
                                .border(1.dp, colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        )
                    }
                    Text(
                        text = stringResource(R.string.editor_simple_layers_base_photo),
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = colorScheme.onSurface
                    )
                }
            }

            HorizontalDivider(
                color = colorScheme.outlineVariant.copy(alpha = 0.7f),
                modifier = Modifier.padding(vertical = 2.dp)
            )

            Text(
                text = stringResource(R.string.editor_simple_layers_create),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colorScheme.onSurfaceVariant
            )

            MaskCreateButtonGrid(
                showMore = showMoreCreate,
                onToggleMore = { showMoreCreate = !showMoreCreate },
                onCreateSubjectMask = onCreateSubjectMask,
                onCreateToolMask = onCreateToolMask,
                showSkyInMore = true
            )
        }
    }

    val pendingRename = renameTarget
    if (pendingRename != null) {
        RenameMaskDialog(
            initialName = pendingRename.second,
            onDismiss = { renameTarget = null },
            onSave = { newName ->
                onRenameMask(pendingRename.first, newName)
                renameTarget = null
            }
        )
    }
}

/**
 * Compact mask-creation options sheet opened from the "Mask" button in the tool action bar.
 * Shows Subject, Background, Radial, Linear in a 2x2 grid, plus Brush and Sky under "More".
 */
@Composable
fun EditorMaskOptionsSheet(
    visible: Boolean,
    onCreateSubjectMask: (SubjectMaskTarget) -> Unit,
    onCreateToolMask: (MaskToolMode) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(enabled = visible) {
        onDismiss()
    }

    DimmedCompactBottomSheetOverlay(
        visible = visible,
        title = stringResource(R.string.editor_simple_layers_mask_options),
        sheetTestTag = "editor_mask_options_sheet",
        onDismiss = onDismiss,
        modifier = modifier
    ) {
        var showMore by remember { mutableStateOf(false) }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MaskCreateButtonGrid(
                showMore = showMore,
                onToggleMore = { showMore = !showMore },
                onCreateSubjectMask = onCreateSubjectMask,
                onCreateToolMask = onCreateToolMask,
                showSkyInMore = true
            )
        }
    }
}

@Composable
private fun DimmedCompactBottomSheetOverlay(
    visible: Boolean,
    title: String,
    sheetTestTag: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    var dragAccumPx by remember(visible) { mutableFloatStateOf(0f) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val maxSheetHeight = maxHeight * 0.45f

        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(studioColors.photoScrim.copy(alpha = 0.48f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
                    .testTag("${sheetTestTag}_scrim")
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = colorScheme.surfaceContainer,
                contentColor = colorScheme.onSurface,
                tonalElevation = 3.dp,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .testTag(sheetTestTag)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .windowInsetsPadding(
                            WindowInsets.displayCutout.only(
                                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                            )
                        )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(onDismiss) {
                                detectVerticalDragGestures(
                                    onDragStart = { dragAccumPx = 0f },
                                    onVerticalDrag = { _, dragAmount ->
                                        if (dragAmount > 0f) {
                                            dragAccumPx += dragAmount
                                        }
                                    },
                                    onDragEnd = {
                                        if (dragAccumPx > 120f) {
                                            onDismiss()
                                        }
                                        dragAccumPx = 0f
                                    },
                                    onDragCancel = { dragAccumPx = 0f }
                                )
                            },
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .size(width = 36.dp, height = 4.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(colorScheme.onSurfaceVariant.copy(alpha = 0.35f))
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colorScheme.onSurface
                            )
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.testTag("${sheetTestTag}_close")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.editor_simple_layers_close_desc),
                                    tint = colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    content()
                }
            }
        }
    }
}

@Composable
private fun SimpleMaskLayerRow(
    component: MaskComponent,
    displayName: String,
    onSelect: () -> Unit,
    onToggleEnabled: () -> Unit,
    onInvert: () -> Unit,
    onRenameClick: () -> Unit,
    onDelete: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }

    val statusParts = buildList {
        if (component.inverted) add(stringResource(R.string.editor_simple_layers_inverted_tag))
        if (!component.isEnabled) add(stringResource(R.string.editor_simple_layers_hidden_tag))
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.8f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onSelect)
            .testTag("simple_layer_mask_row_${component.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MaskComponentPreviewThumbnail(
                component = component,
                modifier = Modifier
                    .size(40.dp)
                    .alpha(if (component.isEnabled) 1f else 0.45f),
                cornerRadius = 8.dp
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (component.isEnabled) 1f else 0.6f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = colorScheme.onSurface,
                    maxLines = 2
                )
                if (statusParts.isNotEmpty()) {
                    Text(
                        text = statusParts.joinToString(" • "),
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }

            IconButton(
                onClick = onToggleEnabled,
                modifier = Modifier.testTag("simple_layer_eye_${component.id}")
            ) {
                Icon(
                    imageVector = if (component.isEnabled) {
                        Icons.Outlined.Visibility
                    } else {
                        Icons.Outlined.VisibilityOff
                    },
                    contentDescription = stringResource(
                        if (component.isEnabled) R.string.editor_simple_layers_hide_mask
                        else R.string.editor_simple_layers_show_mask
                    ),
                    tint = if (component.isEnabled) colorScheme.onSurface else colorScheme.onSurfaceVariant
                )
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.testTag("simple_layer_menu_${component.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.editor_simple_layers_row_menu),
                        tint = colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = colorScheme.surfaceContainerHighest
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.editor_simple_layers_invert),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colorScheme.onSurface
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.InvertColors,
                                contentDescription = null,
                                tint = colorScheme.onSurfaceVariant
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onInvert()
                        },
                        modifier = Modifier.testTag("simple_layer_invert_${component.id}")
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.editor_simple_layers_rename),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colorScheme.onSurface
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = null,
                                tint = colorScheme.onSurfaceVariant
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onRenameClick()
                        },
                        modifier = Modifier.testTag("simple_layer_rename_${component.id}")
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.editor_simple_layers_delete),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colorScheme.error
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = null,
                                tint = colorScheme.error
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                        modifier = Modifier.testTag("simple_layer_delete_${component.id}")
                    )
                }
            }
        }
    }
}

@Composable
private fun MaskCreateButtonGrid(
    showMore: Boolean,
    onToggleMore: () -> Unit,
    onCreateSubjectMask: (SubjectMaskTarget) -> Unit,
    onCreateToolMask: (MaskToolMode) -> Unit,
    showSkyInMore: Boolean
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CreateMaskGridButton(
                icon = Icons.Rounded.Person,
                label = stringResource(R.string.editor_layers_mask_subject),
                onClick = { onCreateSubjectMask(SubjectMaskTarget.SUBJECT) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("simple_layers_create_subject")
            )
            CreateMaskGridButton(
                icon = Icons.Rounded.Landscape,
                label = stringResource(R.string.editor_layers_mask_background),
                onClick = { onCreateSubjectMask(SubjectMaskTarget.BACKGROUND) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("simple_layers_create_background")
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CreateMaskGridButton(
                icon = Icons.Rounded.FilterTiltShift,
                label = stringResource(R.string.editor_layers_mask_radial),
                onClick = { onCreateToolMask(MaskToolMode.RADIAL) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("simple_layers_create_radial")
            )
            CreateMaskGridButton(
                icon = Icons.Rounded.Gradient,
                label = stringResource(R.string.editor_layers_mask_linear),
                onClick = { onCreateToolMask(MaskToolMode.LINEAR) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("simple_layers_create_linear")
            )
        }

        TextButton(
            onClick = onToggleMore,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("simple_layers_create_more_toggle")
        ) {
            Text(
                text = stringResource(
                    if (showMore) R.string.editor_less_toggle else R.string.editor_more_toggle
                ),
                style = MaterialTheme.typography.labelLarge,
                color = colorScheme.onSurfaceVariant
            )
            Icon(
                imageVector = if (showMore) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }

        AnimatedVisibility(visible = showMore) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (showSkyInMore) {
                        CreateMaskGridButton(
                            icon = Icons.Rounded.Cloud,
                            label = stringResource(R.string.editor_layers_mask_sky),
                            onClick = { onCreateSubjectMask(SubjectMaskTarget.SKY) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("simple_layers_create_sky")
                        )
                    }
                    CreateMaskGridButton(
                        icon = Icons.Rounded.Brush,
                        label = stringResource(R.string.editor_layers_mask_brush),
                        onClick = { onCreateToolMask(MaskToolMode.BRUSH) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("simple_layers_create_brush")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CreateMaskGridButton(
                        icon = Icons.Rounded.Gesture,
                        label = stringResource(R.string.editor_layers_mask_lasso),
                        onClick = { onCreateToolMask(MaskToolMode.LASSO) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("simple_layers_create_lasso")
                    )
                    CreateMaskGridButton(
                        icon = Icons.Rounded.CropSquare,
                        label = stringResource(R.string.editor_layers_mask_shape),
                        onClick = { onCreateToolMask(MaskToolMode.SHAPE) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("simple_layers_create_shape")
                    )
                    CreateMaskGridButton(
                        icon = Icons.Rounded.AutoAwesome,
                        label = stringResource(R.string.editor_layers_mask_wand),
                        onClick = { onCreateToolMask(MaskToolMode.MAGIC_WAND) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("simple_layers_create_wand")
                    )
                }
            }
        }
    }
}

@Composable
private fun CreateMaskGridButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2
            )
        }
    }
}

@Composable
private fun RenameMaskDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var text by remember(initialName) { mutableStateOf(initialName) }
    val trimmed = text.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.editor_simple_layers_rename_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
            )
        },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= 40) text = it },
                label = { Text(stringResource(R.string.editor_simple_layers_rename_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rename_mask_input")
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(trimmed) },
                enabled = trimmed.isNotEmpty(),
                modifier = Modifier.testTag("rename_mask_save_button")
            ) {
                Text(stringResource(R.string.editor_simple_layers_rename_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("rename_mask_cancel_button")
            ) {
                Text(stringResource(R.string.editor_tool_action_cancel))
            }
        }
    )
}

/**
 * Formats default un-numbered mask labels ("Radial", "Linear", "Brush") into
 * Snapseed-friendly numbered names ("Radial 1", "Linear 1", "Brush 1"),
 * while keeping explicit user-renamed labels and smart mask labels intact.
 */
@Composable
private fun rememberMaskDisplayLabels(components: List<MaskComponent>): List<String> {
    val radialPattern = stringResource(R.string.editor_simple_layers_mask_label_radial, 0)
    val linearPattern = stringResource(R.string.editor_simple_layers_mask_label_linear, 0)
    val brushPattern = stringResource(R.string.editor_simple_layers_mask_label_brush, 0)
    val lumaPattern = stringResource(R.string.editor_simple_layers_mask_label_luma, 0)
    val colorPattern = stringResource(R.string.editor_simple_layers_mask_label_color, 0)
    val lassoPattern = stringResource(R.string.editor_simple_layers_mask_label_lasso, 0)
    val shapePattern = stringResource(R.string.editor_simple_layers_mask_label_shape, 0)
    val wandPattern = stringResource(R.string.editor_simple_layers_mask_label_wand, 0)

    return remember(
        components,
        radialPattern,
        linearPattern,
        brushPattern,
        lumaPattern,
        colorPattern,
        lassoPattern,
        shapePattern,
        wandPattern
    ) {
        var radialCount = 0
        var linearCount = 0
        var brushCount = 0
        var lumaCount = 0
        var colorCount = 0
        var lassoCount = 0
        var shapeCount = 0
        var wandCount = 0
        components.map { comp ->
            when (comp) {
                is MaskComponent.RadialGradient -> {
                    radialCount += 1
                    if (comp.label == "Radial" || comp.label == "Radial Mask") {
                        radialPattern.replace("0", radialCount.toString())
                    } else comp.label
                }
                is MaskComponent.LinearGradient -> {
                    linearCount += 1
                    if (comp.label == "Linear" || comp.label == "Linear Mask") {
                        linearPattern.replace("0", linearCount.toString())
                    } else comp.label
                }
                is MaskComponent.BrushLayer -> {
                    brushCount += 1
                    if (comp.label == "Brush" || comp.label == "Brush Mask") {
                        brushPattern.replace("0", brushCount.toString())
                    } else comp.label
                }
                is MaskComponent.LuminanceRange -> {
                    lumaCount += 1
                    if (comp.label == "Luminance" || comp.label == "Luminance Mask") {
                        lumaPattern.replace("0", lumaCount.toString())
                    } else comp.label
                }
                is MaskComponent.ColorRange -> {
                    colorCount += 1
                    if (comp.label == "Color" || comp.label == "Color Mask") {
                        colorPattern.replace("0", colorCount.toString())
                    } else comp.label
                }
                is MaskComponent.Lasso -> {
                    lassoCount += 1
                    if (comp.label == "Lasso" || comp.label == "Lasso Mask") {
                        lassoPattern.replace("0", lassoCount.toString())
                    } else comp.label
                }
                is MaskComponent.Shape -> {
                    shapeCount += 1
                    if (comp.label == "Shape" || comp.label == "Rectangle" || comp.label == "Ellipse") {
                        shapePattern.replace("0", shapeCount.toString())
                    } else comp.label
                }
                is MaskComponent.MagicWand -> {
                    wandCount += 1
                    if (comp.label == "Wand" || comp.label == "Magic Wand") {
                        wandPattern.replace("0", wandCount.toString())
                    } else comp.label
                }
                is MaskComponent.SubjectSegmentation -> comp.label
            }
        }
    }
}

/**
 * Small grayscale mask preview thumbnail drawn purely in Compose (no GPU/engine changes).
 * Bright white represents the active masked region; dark gray represents unmasked pixels.
 */
@Composable
fun MaskComponentPreviewThumbnail(
    component: MaskComponent,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 8.dp
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(cornerRadius)
    val previewDesc = stringResource(R.string.editor_simple_layers_mask_preview_desc)

    val segBitmap = remember(
        (component as? MaskComponent.SubjectSegmentation)?.alphaB64,
        (component as? MaskComponent.SubjectSegmentation)?.target,
        (component as? MaskComponent.MagicWand)?.alphaB64,
        component.inverted
    ) {
        val alphaB64: String
        val maskW: Int
        val maskH: Int
        val invertMask: Boolean
        when (component) {
            is MaskComponent.SubjectSegmentation -> {
                alphaB64 = component.alphaB64
                maskW = component.maskWidth
                maskH = component.maskHeight
                invertMask = (component.target == SubjectMaskTarget.BACKGROUND) xor component.inverted
            }
            is MaskComponent.MagicWand -> {
                alphaB64 = component.alphaB64
                maskW = component.maskWidth
                maskH = component.maskHeight
                invertMask = component.inverted
            }
            else -> return@remember null
        }
        if (alphaB64.isBlank()) return@remember null
        val decoded = SubjectSegmentationEngine.decodeAlphaB64(alphaB64, maskW, maskH) ?: return@remember null
        val targetW = 40
        val targetH = 40
        val pixels = IntArray(targetW * targetH)
        for (y in 0 until targetH) {
            val sy = ((y + 0.5f) / targetH * maskH).toInt().coerceIn(0, maskH - 1)
            for (x in 0 until targetW) {
                val sx = ((x + 0.5f) / targetW * maskW).toInt().coerceIn(0, maskW - 1)
                val raw = decoded[sy * maskW + sx].coerceIn(0f, 1f)
                val alpha = if (invertMask) 1f - raw else raw
                val luma = (24f + alpha * 226f).toInt().coerceIn(0, 255)
                pixels[y * targetW + x] = AndroidColor.rgb(luma, luma, luma)
            }
        }
        Bitmap.createBitmap(pixels, targetW, targetH, Bitmap.Config.ARGB_8888)
    }

    Box(
        modifier = modifier
            .clip(shape)
            .border(1.dp, colorScheme.outlineVariant, shape)
            .semantics { contentDescription = previewDesc }
    ) {
        if (segBitmap != null) {
            Image(
                bitmap = segBitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            val unmaskedColor = Color.Black.copy(alpha = 0.88f)
            val maskedColor = Color.White
            val bgColor = if (component.inverted) maskedColor else unmaskedColor
            val fgColor = if (component.inverted) unmaskedColor else maskedColor

            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(color = bgColor)
                when (component) {
                    is MaskComponent.RadialGradient -> {
                        val cx = component.centerX * size.width
                        val cy = component.centerY * size.height
                        val rx = (component.radiusX * size.width).coerceAtLeast(size.width * 0.12f)
                        val ry = (component.radiusY * size.height).coerceAtLeast(size.height * 0.12f)
                        rotate(degrees = component.rotationDeg, pivot = Offset(cx, cy)) {
                            drawOval(
                                brush = Brush.radialGradient(
                                    colors = listOf(fgColor, fgColor.copy(alpha = 0.15f)),
                                    center = Offset(cx, cy),
                                    radius = maxOf(rx, ry)
                                ),
                                topLeft = Offset(cx - rx, cy - ry),
                                size = Size(rx * 2f, ry * 2f)
                            )
                        }
                    }
                    is MaskComponent.LinearGradient -> {
                        drawRect(
                            brush = Brush.linearGradient(
                                colors = listOf(fgColor, bgColor),
                                start = Offset(component.startX * size.width, component.startY * size.height),
                                end = Offset(component.endX * size.width, component.endY * size.height)
                            )
                        )
                    }
                    is MaskComponent.BrushLayer -> {
                        component.strokes.forEach { stroke ->
                            if (stroke.points.size >= 2) {
                                val path = Path().apply {
                                    moveTo(
                                        stroke.points.first().x * size.width,
                                        stroke.points.first().y * size.height
                                    )
                                    for (i in 1 until stroke.points.size) {
                                        lineTo(
                                            stroke.points[i].x * size.width,
                                            stroke.points[i].y * size.height
                                        )
                                    }
                                }
                                drawPath(
                                    path = path,
                                    color = if (stroke.isEraser) bgColor else fgColor,
                                    style = Stroke(
                                        width = (stroke.size * size.minDimension * 2f).coerceAtLeast(2.5f),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                            } else if (stroke.points.size == 1) {
                                val pt = stroke.points.first()
                                drawCircle(
                                    color = if (stroke.isEraser) bgColor else fgColor,
                                    radius = (stroke.size * size.minDimension).coerceAtLeast(2f),
                                    center = Offset(pt.x * size.width, pt.y * size.height)
                                )
                            }
                        }
                    }
                    is MaskComponent.LuminanceRange -> {
                        val startX = component.minLuminance.coerceIn(0f, 1f) * size.width
                        val endX = component.maxLuminance.coerceIn(0f, 1f) * size.width
                        drawRect(
                            color = fgColor,
                            topLeft = Offset(startX, 0f),
                            size = Size((endX - startX).coerceAtLeast(2f), size.height)
                        )
                    }
                    is MaskComponent.ColorRange -> {
                        drawCircle(
                            color = Color(
                                red = component.targetR.coerceIn(0f, 1f),
                                green = component.targetG.coerceIn(0f, 1f),
                                blue = component.targetB.coerceIn(0f, 1f)
                            ),
                            radius = size.minDimension * 0.36f
                        )
                    }
                    is MaskComponent.Lasso -> {
                        if (component.points.size >= 3) {
                            val path = Path().apply {
                                moveTo(component.points.first().x * size.width, component.points.first().y * size.height)
                                for (i in 1 until component.points.size) {
                                    lineTo(component.points[i].x * size.width, component.points[i].y * size.height)
                                }
                                close()
                            }
                            drawPath(path = path, color = fgColor)
                        } else {
                            drawCircle(
                                color = fgColor.copy(alpha = 0.45f),
                                radius = size.minDimension * 0.24f
                            )
                        }
                    }
                    is MaskComponent.Shape -> {
                        val cx = component.centerX * size.width
                        val cy = component.centerY * size.height
                        val hw = (component.halfWidth * size.width).coerceAtLeast(size.width * 0.1f)
                        val hh = (component.halfHeight * size.height).coerceAtLeast(size.height * 0.1f)
                        rotate(degrees = component.rotationDeg, pivot = Offset(cx, cy)) {
                            if (component.shapeKind == MaskShapeKind.ELLIPSE) {
                                drawOval(
                                    color = fgColor,
                                    topLeft = Offset(cx - hw, cy - hh),
                                    size = Size(hw * 2f, hh * 2f)
                                )
                            } else {
                                drawRect(
                                    color = fgColor,
                                    topLeft = Offset(cx - hw, cy - hh),
                                    size = Size(hw * 2f, hh * 2f)
                                )
                            }
                        }
                    }
                    is MaskComponent.MagicWand,
                    is MaskComponent.SubjectSegmentation -> {
                        drawCircle(
                            color = fgColor.copy(alpha = 0.55f),
                            radius = size.minDimension * 0.28f
                        )
                    }
                }
            }
        }
    }
}
