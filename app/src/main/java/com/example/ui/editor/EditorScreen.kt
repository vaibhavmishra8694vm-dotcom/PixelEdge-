package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.gallery.ExifInspectorBottomSheet
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    viewModel: EditorViewModel,
    onNavigateBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val spacing = LocalStudioSpacing.current

    var scale by remember(uiState.uriString) { mutableFloatStateOf(1f) }
    var offset by remember(uiState.uriString) { mutableStateOf(Offset.Zero) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    fun resetTransform() {
        scale = 1f
        offset = Offset.Zero
    }

    LaunchedEffect(Unit) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                is EditorEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
            }
        }
    }

    val titleText = (uiState.canvasState as? EditorCanvasState.Ready)?.displayName
        ?: stringResource(R.string.editor_title)

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = Color(0xFF07080A),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xE60B0C0E),
                    titleContentColor = Color(0xFFF3F4F6),
                    navigationIconContentColor = Color(0xFFF3F4F6),
                    actionIconContentColor = Color(0xFFF3F4F6)
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("editor_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val hw = uiState.hardwareProfile
                        val pipelineLabel = if (hw?.gpu?.supports16BitPipeline == true) {
                            stringResource(R.string.editor_pipeline_badge)
                        } else if (hw?.gpu?.supportsGlEs32 == true) {
                            "GLES 3.2 READY"
                        } else {
                            "FULL-RES CANVAS"
                        }
                        Text(
                            text = pipelineLabel,
                            style = MonoBadgeStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                actions = {
                    if (uiState.canvasState is EditorCanvasState.Ready) {
                        IconButton(
                            onClick = viewModel::togglePinDraft,
                            modifier = Modifier.testTag("editor_pin_draft_button")
                        ) {
                            Icon(
                                imageVector = if (uiState.isDraftPinned) {
                                    Icons.Rounded.Bookmark
                                } else {
                                    Icons.Outlined.BookmarkBorder
                                },
                                contentDescription = stringResource(R.string.editor_save_draft),
                                tint = if (uiState.isDraftPinned) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    Color(0xFFF3F4F6)
                                }
                            )
                        }
                        IconButton(
                            onClick = viewModel::openExifInspector,
                            modifier = Modifier.testTag("editor_info_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = stringResource(R.string.action_info)
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color(0xFF07080A))
        ) {
            when (val state = uiState.canvasState) {
                EditorCanvasState.Loading -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .testTag("editor_loading_state"),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(spacing.md))
                        Text(
                            text = stringResource(R.string.editor_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFF9AA2B1)
                        )
                    }
                }
                is EditorCanvasState.Error -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(spacing.lg)
                            .testTag("editor_error_state"),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(modifier = Modifier.height(spacing.md))
                        Text(
                            text = stringResource(R.string.editor_error_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = Color(0xFFF3F4F6)
                        )
                        Spacer(modifier = Modifier.height(spacing.xs))
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFF9AA2B1),
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(spacing.lg))
                        Button(
                            onClick = onNavigateBack,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("editor_error_back_button")
                        ) {
                            Text(stringResource(R.string.editor_error_back))
                        }
                    }
                }
                is EditorCanvasState.Ready -> {
                    val imageBitmap = remember(state.bitmap) { state.bitmap.asImageBitmap() }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .onSizeChanged { canvasSize = it }
                            .pointerInput(state.bitmap) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val newScale = (scale * zoom).coerceIn(1f, 6f)
                                    val maxX = ((canvasSize.width * (newScale - 1f)) / 2f).coerceAtLeast(0f)
                                    val maxY = ((canvasSize.height * (newScale - 1f)) / 2f).coerceAtLeast(0f)
                                    scale = newScale
                                    offset = if (newScale <= 1.01f) {
                                        Offset.Zero
                                    } else {
                                        Offset(
                                            x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                                            y = (offset.y + pan.y).coerceIn(-maxY, maxY)
                                        )
                                    }
                                }
                            }
                            .pointerInput(state.bitmap) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (scale > 1.1f) {
                                            resetTransform()
                                        } else {
                                            scale = 2.5f
                                        }
                                    }
                                )
                            }
                            .testTag("editor_preview_canvas"),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = state.displayName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = offset.x
                                    translationY = offset.y
                                }
                        )

                        if (uiState.showGridOverlay) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val lineColor = Color.White.copy(alpha = 0.24f)
                                val thirdW = size.width / 3f
                                val thirdH = size.height / 3f
                                drawLine(lineColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1f)
                                drawLine(lineColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth = 1f)
                                drawLine(lineColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1f)
                                drawLine(lineColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth = 1f)
                            }
                        }
                    }

                    // Bottom studio telemetry HUD & real canvas inspection controls
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = spacing.screenEdge, vertical = spacing.md),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(spacing.sm)
                    ) {
                        AnimatedVisibility(
                            visible = uiState.showTelemetryHud,
                            enter = fadeIn(),
                            exit = fadeOut()
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xCC121418),
                                border = BorderStroke(1.dp, Color(0xFF2B313F)),
                                modifier = Modifier.testTag("editor_telemetry_hud")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${state.descriptor.width}×${state.descriptor.height}",
                                        style = MonoSpecStyle,
                                        color = Color(0xFFF3F4F6)
                                    )
                                    Text(
                                        text = state.descriptor.bitDepth.label,
                                        style = MonoSpecStyle,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = state.descriptor.colorSpace.name,
                                        style = MonoSpecStyle,
                                        color = MaterialTheme.colorScheme.secondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.editor_zoom_percent,
                                            (scale * 100f).roundToInt()
                                        ),
                                        style = MonoSpecStyle,
                                        color = Color(0xFF9AA2B1)
                                    )
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xE616191F),
                            border = BorderStroke(1.dp, Color(0xFF2D3342))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                IconButton(
                                    onClick = { resetTransform() },
                                    modifier = Modifier.testTag("editor_reset_zoom_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CenterFocusStrong,
                                        contentDescription = stringResource(R.string.editor_reset_zoom),
                                        tint = if (scale > 1.05f) MaterialTheme.colorScheme.primary else Color(0xFFF3F4F6)
                                    )
                                }
                                IconButton(
                                    onClick = viewModel::toggleGridOverlay,
                                    modifier = Modifier.testTag("editor_grid_toggle_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.GridOn,
                                        contentDescription = stringResource(R.string.editor_toggle_grid),
                                        tint = if (uiState.showGridOverlay) MaterialTheme.colorScheme.primary else Color(0xFFF3F4F6)
                                    )
                                }
                                IconButton(
                                    onClick = viewModel::toggleTelemetryHud,
                                    modifier = Modifier.testTag("editor_hud_toggle_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Layers,
                                        contentDescription = stringResource(R.string.editor_toggle_hud),
                                        tint = if (uiState.showTelemetryHud) MaterialTheme.colorScheme.primary else Color(0xFFF3F4F6)
                                    )
                                }
                                Spacer(modifier = Modifier.width(2.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    ExifInspectorBottomSheet(
        state = uiState.exifInspector,
        onOpenInEditor = { viewModel.dismissExifInspector() },
        onDismiss = viewModel::dismissExifInspector
    )
}
