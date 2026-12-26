package com.example.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.LookShareCodec
import com.example.core.graph.LookShareDecodeResult
import com.example.core.graph.LookShareError
import com.example.core.imaging.StudioLookPreset
import com.example.ui.theme.MonoSpecStyle
import kotlinx.coroutines.launch
import java.util.Locale

private fun normalizePresetNameKey(name: String): String =
    name.trim().replace(Regex("\\s+"), " ").lowercase(Locale.US)

/**
 * Offline share dialog displaying a custom look's name, black-on-white QR code (with quiet zone
 * even in dark theme), read-only text code, Copy button, and Android text share sheet button.
 */
@Composable
fun ShareLookCodeDialog(
    preset: StudioLookPreset?,
    onDismiss: () -> Unit
) {
    if (preset == null) return

    val context = LocalContext.current
    val shareCode = remember(preset.id, preset.updatedAtMillis, preset.nodeRecipes) {
        LookShareCodec.encode(preset)
    }
    val shareMessage = stringResource(
        R.string.editor_look_share_message_template,
        preset.name,
        shareCode
    )
    val chooserTitle = stringResource(R.string.editor_look_share_chooser_title)
    val isTooLongForQr = shareCode.length > LookQrCodec.MAX_QR_CODE_CHARS

    var qrBitmap by remember(shareCode) { mutableStateOf<Bitmap?>(null) }
    var isGeneratingQr by remember(shareCode) { mutableStateOf(!isTooLongForQr) }
    var copiedFeedback by remember(shareCode) { mutableStateOf(false) }

    LaunchedEffect(shareCode) {
        if (isTooLongForQr) {
            qrBitmap = null
            isGeneratingQr = false
            return@LaunchedEffect
        }
        isGeneratingQr = true
        val generated = LookQrCodec.generateQrBitmap(shareCode)
        qrBitmap = generated
        isGeneratingQr = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = {
            Text(
                text = stringResource(R.string.editor_look_share_dialog_title),
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .testTag("share_look_code_dialog"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = preset.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )

                when {
                    isGeneratingQr -> {
                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .widthIn(max = 240.dp)
                                .fillMaxWidth()
                                .aspectRatio(1f)
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    color = Color.Black,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        }
                    }

                    qrBitmap != null -> {
                        val bitmap = qrBitmap!!
                        // Always black modules on pure white with quiet zone, even in dark theme.
                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .widthIn(max = 240.dp)
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .testTag("share_look_qr_surface")
                        ) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = stringResource(
                                    R.string.editor_look_share_qr_content_desc,
                                    preset.name
                                ),
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.None,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(8.dp)
                            )
                        }
                    }

                    else -> {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("share_look_qr_too_long_notice")
                        ) {
                            Text(
                                text = stringResource(R.string.editor_look_share_qr_too_long),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = shareCode,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.editor_look_share_code_label)) },
                    textStyle = MonoSpecStyle,
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("share_look_code_field")
                )

                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("PixelEdge Look Code", shareCode))
                        copiedFeedback = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("share_look_copy_button")
                ) {
                    Icon(
                        imageVector = if (copiedFeedback) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (copiedFeedback) {
                            stringResource(R.string.editor_look_share_copied)
                        } else {
                            stringResource(R.string.editor_look_share_copy)
                        }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareMessage)
                    }
                    context.startActivity(Intent.createChooser(sendIntent, chooserTitle))
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("share_look_send_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.editor_look_share_action))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("share_look_close_button")
            ) {
                Text(stringResource(R.string.editor_look_share_close))
            }
        }
    )
}

/**
 * Offline import dialog allowing users to paste a look code (or full chat message), prefill from
 * clipboard only if it contains `"PXE1:"`, or read a QR from a gallery photo via the zero-permission
 * Android Photo Picker. Never auto-imports on scan.
 */
@Composable
fun ImportLookCodeDialog(
    visible: Boolean,
    existingPresets: List<StudioLookPreset>,
    onImport: (json: String, presetName: String) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var codeText by remember { mutableStateOf("") }
    var isReadingPhoto by remember { mutableStateOf(false) }
    var photoStatusMessage by remember { mutableStateOf<String?>(null) }
    var photoStatusIsError by remember { mutableStateOf(false) }

    val qrNotFoundMessage = stringResource(R.string.editor_look_import_qr_not_found)
    val qrLoadedMessage = stringResource(R.string.editor_look_import_qr_loaded)

    LaunchedEffect(visible) {
        if (visible) {
            codeText = ""
            photoStatusMessage = null
            photoStatusIsError = false
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = clipboard?.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(context)
                ?.toString()
            if (LookShareCodec.containsLookCodePrefix(clipText)) {
                codeText = clipText.orEmpty()
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isReadingPhoto = true
            photoStatusMessage = null
            val decodedText = LookQrCodec.decodeQrFromPhotoUri(context, uri)
            isReadingPhoto = false
            if (decodedText.isNullOrBlank()) {
                photoStatusIsError = true
                photoStatusMessage = qrNotFoundMessage
            } else {
                // Only fill the field; user must review and tap Import explicitly.
                codeText = decodedText
                photoStatusIsError = false
                photoStatusMessage = qrLoadedMessage
            }
        }
    }

    val decodeResult = remember(codeText) {
        if (codeText.isBlank()) null else LookShareCodec.decode(codeText)
    }

    val existingNameKeys = remember(existingPresets) {
        existingPresets.map { normalizePresetNameKey(it.name) }.toSet()
    }

    val decodedSuccess = (decodeResult as? LookShareDecodeResult.Success)?.data
    val isDuplicateName = decodedSuccess != null &&
        normalizePresetNameKey(decodedSuccess.preset.name) in existingNameKeys

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = {
            Text(
                text = stringResource(R.string.editor_look_import_dialog_title),
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .testTag("import_look_code_dialog"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = codeText,
                    onValueChange = {
                        codeText = it
                        photoStatusMessage = null
                    },
                    label = { Text(stringResource(R.string.editor_look_import_code_label)) },
                    placeholder = { Text(stringResource(R.string.editor_look_import_code_hint)) },
                    textStyle = MonoSpecStyle,
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("import_look_code_input")
                )

                OutlinedButton(
                    onClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    enabled = !isReadingPhoto,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("import_look_read_qr_button")
                ) {
                    if (isReadingPhoto) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.editor_look_import_reading_qr))
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.editor_look_import_read_qr))
                    }
                }

                if (photoStatusMessage != null) {
                    Text(
                        text = photoStatusMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (photoStatusIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.testTag("import_look_photo_status")
                    )
                }

                when (decodeResult) {
                    is LookShareDecodeResult.Success -> {
                        val preset = decodeResult.data.preset
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("import_look_preview_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.editor_look_import_preview_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LookSwatchStrip(swatch = preset.swatch)
                                Text(
                                    text = preset.name,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.testTag("import_look_preview_name")
                                )
                                if (isDuplicateName) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.testTag("import_look_duplicate_error")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ErrorOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.editor_look_import_duplicate_error,
                                                preset.name
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is LookShareDecodeResult.Failure -> {
                        val errorText = when (decodeResult.error) {
                            LookShareError.NOT_A_LOOK ->
                                stringResource(R.string.editor_look_import_error_not_a_look)
                            LookShareError.NEWER_VERSION ->
                                stringResource(R.string.editor_look_import_error_newer_version)
                            LookShareError.CORRUPT_OR_TRUNCATED ->
                                stringResource(R.string.editor_look_import_error_corrupt)
                            LookShareError.INVALID_PRESET ->
                                stringResource(R.string.editor_look_import_error_invalid_preset)
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("import_look_error_card")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = errorText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }

                    null -> Unit
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val data = decodedSuccess ?: return@Button
                    onImport(data.json, data.preset.name)
                    onDismiss()
                },
                enabled = decodedSuccess != null && !isDuplicateName && !isReadingPhoto,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("import_look_confirm_button")
            ) {
                Text(stringResource(R.string.editor_look_import_action))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("import_look_cancel_button")
            ) {
                Text(stringResource(R.string.editor_export_cancel))
            }
        }
    )
}
