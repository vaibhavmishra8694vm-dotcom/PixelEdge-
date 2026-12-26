package com.example.ui.editor

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.common.AppResult
import com.example.core.common.DefaultDispatcherProvider
import com.example.core.gpu.ImageTileSpec
import com.example.core.gpu.OffscreenTileRenderer
import com.example.core.gpu.PixelRect
import com.example.core.graph.EditGraph
import com.example.core.imaging.ColorPipelineTransform
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPlanner
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoSpecStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private const val EXPORT_PREVIEW_MAX_EDGE_PX = 480

/**
 * Action-oriented Export bottom sheet replacing the old horizontal export strip.
 * Shows an edited preview, the 4 export actions with accurate descriptions, current
 * size/format/quality summary with a settings shortcut, and a primary Share button.
 */
@Composable
fun EditorExportActionSheet(
    visible: Boolean,
    sourceBitmap: Bitmap?,
    sourceFullWidth: Int,
    sourceFullHeight: Int,
    colorTransform: ColorPipelineTransform,
    graph: EditGraph,
    options: ExportOptions,
    hardwareSupports16Bit: Boolean,
    onSaveCopy: () -> Unit,
    onExportFullRes: () -> Unit,
    onBatchExport: () -> Unit,
    onExportPxe: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (visible) {
        BackHandler(onBack = onDismiss)
    }

    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    var dragAccumPx by remember(visible) { mutableFloatStateOf(0f) }

    val dimPlan = remember(
        sourceFullWidth,
        sourceFullHeight,
        graph,
        options.scaleMode,
        options.targetWidthPx,
        options.targetHeightPx
    ) {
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
    val summaryText = remember(dimPlan, options.format, options.quality, estLabel) {
        val dims = String.format(Locale.US, "%d×%d", dimPlan.outputWidth, dimPlan.outputHeight)
        if (options.format.supportsQuality) {
            "$dims • ${options.format.displayName} • ${options.quality}% • ~$estLabel"
        } else {
            "$dims • ${options.format.displayName} • ~$estLabel"
        }
    }

    var renderedPreview by remember { mutableStateOf<Bitmap?>(null) }
    var isRenderingPreview by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            renderedPreview = null
        }
    }

    LaunchedEffect(visible, sourceBitmap, graph, colorTransform, hardwareSupports16Bit) {
        if (!visible) return@LaunchedEffect
        val src = sourceBitmap ?: run {
            renderedPreview = null
            isRenderingPreview = false
            return@LaunchedEffect
        }
        if (src.isRecycled || src.width <= 0 || src.height <= 0) {
            renderedPreview = null
            isRenderingPreview = false
            return@LaunchedEffect
        }
        isRenderingPreview = true
        val preview = withContext(Dispatchers.Default) {
            var scaledInput: Bitmap? = null
            try {
                val maxEdge = max(src.width, src.height)
                val scale = (EXPORT_PREVIEW_MAX_EDGE_PX.toFloat() / maxEdge.toFloat()).coerceAtMost(1f)
                val targetW = (src.width * scale).roundToInt().coerceAtLeast(1)
                val targetH = (src.height * scale).roundToInt().coerceAtLeast(1)
                val tileInput = if (targetW == src.width && targetH == src.height) {
                    src
                } else {
                    Bitmap.createScaledBitmap(src, targetW, targetH, true).also { scaledInput = it }
                }
                val rect = PixelRect(0, 0, tileInput.width, tileInput.height)
                val spec = ImageTileSpec(
                    tileIndex = 0,
                    col = 0,
                    row = 0,
                    coreRect = rect,
                    paddedRect = rect
                )
                val renderer = OffscreenTileRenderer(DefaultDispatcherProvider())
                val result = renderer.renderTile(
                    paddedTileBitmap = tileInput,
                    tileSpec = spec,
                    transform = colorTransform,
                    preferHalfFloat16Bit = hardwareSupports16Bit,
                    editGraph = graph,
                    fullImageWidth = tileInput.width,
                    fullImageHeight = tileInput.height
                )
                when (result) {
                    is AppResult.Success -> result.data
                    is AppResult.Error, is AppResult.Loading -> null
                }
            } catch (_: Throwable) {
                null
            } finally {
                val temp = scaledInput
                if (temp != null && temp !== src && !temp.isRecycled) {
                    temp.recycle()
                }
            }
        }
        renderedPreview = preview
        isRenderingPreview = false
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val maxSheetHeight = maxHeight * 0.88f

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
                    .testTag("export_action_sheet_scrim")
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = colorScheme.surfaceContainerLow,
                contentColor = colorScheme.onSurface,
                tonalElevation = 2.dp,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .testTag("editor_export_action_sheet")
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
                    // Header with drag handle, Export title, and Close button
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(onDismiss) {
                                detectVerticalDragGestures(
                                    onDragStart = { dragAccumPx = 0f },
                                    onVerticalDrag = { _, dragAmount ->
                                        if (dragAmount > 0f) dragAccumPx += dragAmount
                                    },
                                    onDragEnd = {
                                        if (dragAccumPx > 120f) onDismiss()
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
                                .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.editor_tab_export),
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.testTag("export_action_sheet_close")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.editor_export_sheet_close),
                                    tint = colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.6f))

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Edited photo preview
                        val displayPreview = renderedPreview?.takeIf { !it.isRecycled }
                            ?: sourceBitmap?.takeIf { !it.isRecycled }
                        val aspect = if (dimPlan.outputWidth > 0 && dimPlan.outputHeight > 0) {
                            (dimPlan.outputWidth.toFloat() / dimPlan.outputHeight.toFloat()).coerceIn(0.75f, 2.2f)
                        } else {
                            1.5f
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 210.dp)
                                .aspectRatio(aspect, matchHeightConstraintsFirst = true)
                                .align(Alignment.CenterHorizontally)
                                .clip(RoundedCornerShape(14.dp))
                                .background(studioColors.canvasBg)
                                .testTag("export_action_sheet_preview"),
                            contentAlignment = Alignment.Center
                        ) {
                            if (displayPreview != null) {
                                Image(
                                    bitmap = displayPreview.asImageBitmap(),
                                    contentDescription = stringResource(R.string.editor_export_sheet_preview_desc),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            if (isRenderingPreview) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(8.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(studioColors.photoScrim)
                                        .padding(6.dp)
                                ) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        color = studioColors.photoOnScrim,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }

                        // Export actions list
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                ExportActionSheetRow(
                                    icon = Icons.Outlined.FileCopy,
                                    title = stringResource(R.string.editor_strip_export_copy),
                                    description = stringResource(R.string.editor_export_action_copy_desc),
                                    onClick = onSaveCopy,
                                    testTag = "export_action_save_copy"
                                )
                                HorizontalDivider(
                                    color = colorScheme.outlineVariant.copy(alpha = 0.55f),
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                                ExportActionSheetRow(
                                    icon = Icons.Outlined.Download,
                                    title = stringResource(R.string.editor_strip_export_full),
                                    description = stringResource(R.string.editor_export_action_full_desc),
                                    onClick = onExportFullRes,
                                    testTag = "export_action_full_res"
                                )
                                HorizontalDivider(
                                    color = colorScheme.outlineVariant.copy(alpha = 0.55f),
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                                ExportActionSheetRow(
                                    icon = Icons.Outlined.Collections,
                                    title = stringResource(R.string.editor_strip_export_batch),
                                    description = stringResource(R.string.editor_export_action_batch_desc),
                                    onClick = onBatchExport,
                                    testTag = "export_action_batch"
                                )
                                HorizontalDivider(
                                    color = colorScheme.outlineVariant.copy(alpha = 0.55f),
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                                ExportActionSheetRow(
                                    icon = Icons.Outlined.Description,
                                    title = stringResource(R.string.editor_strip_export_pxe),
                                    description = stringResource(R.string.editor_export_action_pxe_desc),
                                    onClick = onExportPxe,
                                    testTag = "export_action_pxe"
                                )
                            }
                        }

                        // Current size / format / quality summary row + settings button
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(colorScheme.surfaceContainer)
                                .clickable(role = Role.Button, onClick = onExportFullRes)
                                .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                                .testTag("export_action_summary_row"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = summaryText,
                                style = MonoSpecStyle.copy(color = colorScheme.onSurfaceVariant),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onExportFullRes,
                                modifier = Modifier.testTag("export_action_settings_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Settings,
                                    contentDescription = stringResource(R.string.editor_export_sheet_settings_desc),
                                    tint = colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Large Share button
                        Button(
                            onClick = onShare,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("export_action_share_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.editor_strip_export_share),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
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
private fun ExportActionSheetRow(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit,
    testTag: String
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
}
