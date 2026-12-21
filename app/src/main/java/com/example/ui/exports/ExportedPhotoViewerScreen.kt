package com.example.ui.exports

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.core.common.UriFileHelper
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoSpecStyle
import kotlinx.coroutines.flow.collectLatest
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportedPhotoViewerScreen(
    photoUri: String,
    viewModel: ExportsViewModel,
    onNavigateBack: () -> Unit,
    onEditPhoto: (String) -> Unit
) {
    val context = LocalContext.current
    val studioColors = LocalStudioColors.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val item = remember(uiState.items, photoUri) {
        uiState.items.firstOrNull { it.uriString == photoUri }
    }

    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var showDetails by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val deleteConfirmationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.onDeleteConfirmedBySystem()
            onNavigateBack()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                is ExportsEffect.RequestDeleteConfirmation -> {
                    deleteConfirmationLauncher.launch(
                        IntentSenderRequest.Builder(effect.intentSender).build()
                    )
                }
                is ExportsEffect.Deleted -> onNavigateBack()
                is ExportsEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.statusBars,
        containerColor = studioColors.canvasBg,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = studioColors.canvasBg.copy(alpha = 0.85f),
                    titleContentColor = studioColors.photoOnScrim,
                    navigationIconContentColor = studioColors.photoOnScrim,
                    actionIconContentColor = studioColors.photoOnScrim
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("export_viewer_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.exports_action_back)
                        )
                    }
                },
                title = {
                    Text(
                        text = item?.displayName ?: stringResource(R.string.exports_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    IconButton(
                        onClick = { showDetails = true },
                        modifier = Modifier.testTag("export_viewer_details_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = stringResource(R.string.exports_action_details)
                        )
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ViewerActionItem(
                        icon = Icons.Outlined.Share,
                        label = stringResource(R.string.exports_action_share),
                        enabled = item != null && !item.isFileMissing,
                        tag = "export_viewer_share_button",
                        onClick = {
                            val uri = runCatching { Uri.parse(photoUri) }.getOrNull() ?: return@ViewerActionItem
                            shareImageUris(context, listOf(uri))
                        }
                    )
                    ViewerActionItem(
                        icon = Icons.Outlined.Edit,
                        label = stringResource(R.string.exports_action_edit_again),
                        enabled = item == null || !item.isFileMissing,
                        tag = "export_viewer_edit_again_button",
                        onClick = { onEditPhoto(photoUri) }
                    )
                    if (item?.canReeditOriginal == true && item.sourceUri != null) {
                        ViewerActionItem(
                            icon = Icons.Outlined.History,
                            label = stringResource(R.string.exports_action_reedit_original),
                            enabled = true,
                            tag = "export_viewer_reedit_original_button",
                            onClick = { onEditPhoto(item.sourceUri) }
                        )
                    }
                    ViewerActionItem(
                        icon = Icons.Outlined.Delete,
                        label = stringResource(R.string.exports_action_delete),
                        enabled = true,
                        tag = "export_viewer_delete_button",
                        tintError = true,
                        onClick = { showDeleteConfirm = true }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(studioColors.canvasBg)
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                        scale = nextScale
                        offset = if (nextScale > 1.01f) {
                            Offset(offset.x + pan.x, offset.y + pan.y)
                        } else {
                            Offset.Zero
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (item?.isFileMissing == true) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BrokenImage,
                        contentDescription = stringResource(R.string.exports_file_missing),
                        tint = studioColors.photoOnScrim.copy(alpha = 0.7f),
                        modifier = Modifier.size(48.dp)
                    )
                    Text(
                        text = stringResource(R.string.exports_missing_toast),
                        style = MaterialTheme.typography.bodyMedium,
                        color = studioColors.photoOnScrim.copy(alpha = 0.85f)
                    )
                }
            } else {
                val request = remember(photoUri) {
                    ImageRequest.Builder(context)
                        .data(photoUri)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = stringResource(R.string.exports_viewer_image_desc),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                        .testTag("export_viewer_image")
                )
            }
        }
    }

    if (showDetails && item != null) {
        val unknown = stringResource(R.string.exports_details_unknown)
        val dateText = remember(item.timestampMillis) {
            if (item.timestampMillis > 0L) {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(item.timestampMillis))
            } else unknown
        }
        AlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text(stringResource(R.string.exports_details_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DetailRow(stringResource(R.string.exports_details_name), item.displayName)
                    DetailRow(stringResource(R.string.exports_details_folder), item.folderPath)
                    DetailRow(stringResource(R.string.exports_details_format), item.formatLabel)
                    DetailRow(
                        stringResource(R.string.exports_details_resolution),
                        if (item.width > 0 && item.height > 0) "${item.width} × ${item.height}" else unknown
                    )
                    DetailRow(
                        stringResource(R.string.exports_details_size),
                        if (item.sizeBytes > 0L) UriFileHelper.formatFileSize(item.sizeBytes) else unknown
                    )
                    DetailRow(stringResource(R.string.exports_details_preset), item.presetId ?: unknown)
                    DetailRow(stringResource(R.string.exports_details_date), dateText)
                }
            },
            confirmButton = {
                TextButton(onClick = { showDetails = false }) {
                    Text(stringResource(R.string.exports_details_close))
                }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.exports_delete_confirm_title, 1)) },
            text = { Text(stringResource(R.string.exports_delete_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.requestDelete(listOf(photoUri))
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(stringResource(R.string.exports_delete_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.exports_delete_cancel))
                }
            }
        )
    }
}

@Composable
private fun ViewerActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    tag: String,
    tintError: Boolean = false,
    onClick: () -> Unit
) {
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        tintError -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.testTag(tag)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MonoSpecStyle,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
