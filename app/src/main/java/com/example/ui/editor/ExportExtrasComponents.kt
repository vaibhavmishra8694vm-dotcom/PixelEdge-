package com.example.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.SettingsDataStore
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.ExportFitMode
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPresetCatalog
import com.example.core.imaging.ExportScaleMode
import com.example.core.imaging.WatermarkAnchor
import com.example.core.imaging.WatermarkConfig
import com.example.core.imaging.WatermarkOverlayRenderer
import com.example.core.imaging.WatermarkPreset
import com.example.core.imaging.WatermarkPresetCodec
import com.example.ui.theme.MonoBadgeStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val WATERMARK_COLOR_SWATCHES = listOf(
    0xFFFFFFFFL,
    0xFF000000L,
    0xFFFFD54FL,
    0xFFEF5350L,
    0xFF81D4FAL
)

private val TARGET_SIZE_PRESETS_KB = listOf(0, 500, 1024, 2048, 5120)

/**
 * Shared Phase 3 export extras section embedded inside [EditorExportSheet] and [BatchExportBottomSheet].
 */
@Composable
fun ExportExtrasSection(
    options: ExportOptions,
    enabled: Boolean,
    watermarkPresets: List<WatermarkPreset> = emptyList(),
    onUpdateOptions: ((ExportOptions) -> ExportOptions) -> Unit,
    onSaveWatermarkPreset: ((name: String, config: WatermarkConfig) -> Unit)? = null,
    onDeleteWatermarkPreset: ((id: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsDataStore = remember(context) { SettingsDataStore(context.applicationContext) }
    val rawWmPresets by settingsDataStore.watermarkPresetsJsonFlow.collectAsStateWithLifecycle(initialValue = null)
    val storedPresets = remember(rawWmPresets) { WatermarkPresetCodec.decodePresets(rawWmPresets) }
    val effectivePresets = if (onSaveWatermarkPreset != null) watermarkPresets else storedPresets
    val effectiveSavePreset: (String, WatermarkConfig) -> Unit = onSaveWatermarkPreset ?: { name, cfg ->
        val next = storedPresets + WatermarkPreset(name = name, config = cfg)
        scope.launch { settingsDataStore.setWatermarkPresetsJson(WatermarkPresetCodec.encodePresets(next)) }
    }
    val effectiveDeletePreset: (String) -> Unit = onDeleteWatermarkPreset ?: { id ->
        val next = storedPresets.filterNot { it.id == id }
        scope.launch { settingsDataStore.setWatermarkPresetsJson(WatermarkPresetCodec.encodePresets(next)) }
    }
    val socialPresets = remember(context) { ExportPresetCatalog.loadPresets(context) }
    var showPreview by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var presetNameDraft by remember { mutableStateOf("") }

    val appContext = context.applicationContext
    val latestOnUpdateOptions by rememberUpdatedState(onUpdateOptions)
    val logoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { pickedUri ->
        if (pickedUri != null) {
            scope.launch {
                val savedPath = withContext(Dispatchers.IO) {
                    WatermarkOverlayRenderer.importLogoToPrivateStorage(appContext, pickedUri)
                }
                if (savedPath != null) {
                    latestOnUpdateOptions { opt ->
                        opt.copy(watermark = opt.watermark.copy(enabled = true, logoPath = savedPath))
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // --- Social & Print Presets ---
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.export_social_presets_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.export_social_presets_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (options.socialPresetId != null || options.targetWidthPx != null) {
                TextButton(
                    onClick = {
                        onUpdateOptions {
                            it.copy(
                                socialPresetId = null,
                                targetWidthPx = null,
                                targetHeightPx = null
                            )
                        }
                    },
                    enabled = enabled,
                    modifier = Modifier.testTag("export_social_preset_clear")
                ) {
                    Text(stringResource(R.string.export_social_preset_clear))
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            socialPresets.forEach { preset ->
                val selected = options.socialPresetId == preset.id
                FilterChip(
                    selected = selected,
                    enabled = enabled,
                    onClick = {
                        onUpdateOptions { opt ->
                            val nextScale = when (preset.longEdge) {
                                1600, 2048 -> ExportScaleMode.MAX_2048
                                1080 -> ExportScaleMode.MAX_1080
                                else -> opt.scaleMode
                            }
                            opt.copy(
                                socialPresetId = preset.id,
                                targetWidthPx = preset.width,
                                targetHeightPx = preset.height,
                                scaleMode = nextScale,
                                quality = preset.quality,
                                format = preset.format
                            )
                        }
                    },
                    label = {
                        Text(
                            text = preset.label,
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    modifier = Modifier.testTag("export_social_${preset.id}")
                )
            }
        }

        // --- Crop / Pad Fit Mode (when exact W×H preset is active) ---
        AnimatedVisibility(visible = options.targetWidthPx != null && options.targetHeightPx != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.export_fit_mode_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val modes = listOf(
                        ExportFitMode.CROP_TO_FILL to R.string.export_fit_crop,
                        ExportFitMode.FIT_BLUR to R.string.export_fit_blur,
                        ExportFitMode.FIT_SOLID to R.string.export_fit_solid
                    )
                    modes.forEach { (mode, labelRes) ->
                        FilterChip(
                            selected = options.fitMode == mode,
                            enabled = enabled,
                            onClick = { onUpdateOptions { it.copy(fitMode = mode) } },
                            label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_fit_${mode.name.lowercase()}")
                        )
                    }
                }

                if (options.fitMode == ExportFitMode.CROP_TO_FILL) {
                    Text(
                        text = stringResource(R.string.export_focus_point_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                            .pointerInput(enabled) {
                                if (!enabled) return@pointerInput
                                detectTapGestures { offset ->
                                    val fx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    val fy = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    onUpdateOptions { it.copy(focusX = fx, focusY = fy) }
                                }
                            }
                            .pointerInput(enabled) {
                                if (!enabled) return@pointerInput
                                detectDragGestures { change, _ ->
                                    change.consume()
                                    val fx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    val fy = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    onUpdateOptions { it.copy(focusX = fx, focusY = fy) }
                                }
                            }
                            .testTag("export_focus_point_pad")
                    ) {
                        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                            val pt = Offset(options.focusX * size.width, options.focusY * size.height)
                            drawCircle(color = Color.White, radius = 9.dp.toPx(), center = pt)
                            drawCircle(color = Color(0xFF1A73E8), radius = 5.dp.toPx(), center = pt)
                        }
                    }
                } else if (options.fitMode == ExportFitMode.FIT_SOLID) {
                    Text(
                        text = stringResource(R.string.export_pad_color_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf(0xFF000000L, 0xFFFFFFFFL, 0xFF1C1C1EL, 0xFFF5F1E8L).forEach { argb ->
                            val selected = options.padColorArgb == argb
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb.toInt()))
                                    .border(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                        shape = CircleShape
                                    )
                                    .clickable(enabled = enabled) {
                                        onUpdateOptions { it.copy(padColorArgb = argb) }
                                    }
                            )
                        }
                    }
                }
            }
        }

        // --- Target File Size ---
        AnimatedVisibility(visible = options.format.supportsQuality) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.export_target_size_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TARGET_SIZE_PRESETS_KB.forEach { kb ->
                        val label = when (kb) {
                            0 -> stringResource(R.string.export_target_size_off)
                            500 -> "500 KB"
                            1024 -> "1 MB"
                            2048 -> "2 MB"
                            else -> "5 MB"
                        }
                        FilterChip(
                            selected = options.targetFileSizeKb == kb,
                            enabled = enabled,
                            onClick = { onUpdateOptions { it.copy(targetFileSizeKb = kb) } },
                            label = { Text(label, maxLines = 1, softWrap = false) },
                            modifier = Modifier.testTag("export_target_kb_$kb")
                        )
                    }
                }
                if (options.targetFileSizeKb > 0) {
                    Text(
                        text = stringResource(R.string.export_target_size_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // --- Downscale Output Sharpening ---
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.export_sharpening_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.export_sharpening_desc),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = options.outputSharpeningEnabled,
                enabled = enabled,
                onCheckedChange = { checked ->
                    onUpdateOptions { it.copy(outputSharpeningEnabled = checked) }
                },
                modifier = Modifier.testTag("export_sharpening_switch")
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // --- Export-Time Watermark ---
        Text(
            text = stringResource(R.string.export_watermark_section),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.export_watermark_enable),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = options.watermark.enabled,
                enabled = enabled,
                onCheckedChange = { checked ->
                    onUpdateOptions { it.copy(watermark = it.watermark.copy(enabled = checked)) }
                },
                modifier = Modifier.testTag("export_watermark_switch")
            )
        }

        AnimatedVisibility(visible = options.watermark.enabled) {
            val wm = options.watermark
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = wm.text,
                    onValueChange = { txt ->
                        onUpdateOptions { it.copy(watermark = it.watermark.copy(text = txt.take(120))) }
                    },
                    enabled = enabled,
                    label = { Text(stringResource(R.string.export_watermark_text_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("export_watermark_text_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            logoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = enabled,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("export_watermark_pick_logo")
                    ) {
                        Icon(Icons.Outlined.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.export_watermark_logo_pick))
                    }
                    if (!wm.logoPath.isNullOrBlank()) {
                        TextButton(
                            onClick = {
                                onUpdateOptions { it.copy(watermark = it.watermark.copy(logoPath = null)) }
                            },
                            enabled = enabled,
                            modifier = Modifier.testTag("export_watermark_clear_logo")
                        ) {
                            Text(stringResource(R.string.export_watermark_logo_clear))
                        }
                    }
                }

                // 9-anchor grid
                Text(
                    text = stringResource(R.string.export_watermark_anchor_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (r in 0..2) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (c in 0..2) {
                                val anchor = WatermarkAnchor.entries.first { it.row == r && it.col == c }
                                val selected = wm.anchor == anchor
                                Surface(
                                    onClick = {
                                        onUpdateOptions { it.copy(watermark = it.watermark.copy(anchor = anchor)) }
                                    },
                                    enabled = enabled && !wm.repeatDiagonal,
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .weight(1f)
                                        .height(32.dp)
                                        .testTag("export_wm_anchor_${anchor.name.lowercase()}")
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                WmSliderRow(stringResource(R.string.export_watermark_size), "${(wm.sizePct * 100f).roundToInt()}%", wm.sizePct, 0.02f..0.28f, enabled) { v ->
                    onUpdateOptions { it.copy(watermark = it.watermark.copy(sizePct = v)) }
                }
                WmSliderRow(stringResource(R.string.export_watermark_opacity), "${(wm.opacity * 100f).roundToInt()}%", wm.opacity, 0.05f..1f, enabled) { v ->
                    onUpdateOptions { it.copy(watermark = it.watermark.copy(opacity = v)) }
                }
                WmSliderRow(stringResource(R.string.export_watermark_margin), "${(wm.marginPct * 100f).roundToInt()}%", wm.marginPct, 0f..0.2f, enabled) { v ->
                    onUpdateOptions { it.copy(watermark = it.watermark.copy(marginPct = v)) }
                }
                WmSliderRow(stringResource(R.string.export_watermark_rotation), "${wm.rotationDeg.roundToInt()}°", wm.rotationDeg, -45f..45f, enabled) { v ->
                    onUpdateOptions { it.copy(watermark = it.watermark.copy(rotationDeg = v)) }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    WATERMARK_COLOR_SWATCHES.forEach { argb ->
                        val selected = wm.colorArgb == argb
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(argb.toInt()))
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = CircleShape
                                )
                                .clickable(enabled = enabled) {
                                    onUpdateOptions { it.copy(watermark = it.watermark.copy(colorArgb = argb)) }
                                }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.export_watermark_shadow), style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = wm.shadowEnabled,
                        enabled = enabled,
                        onCheckedChange = { onUpdateOptions { o -> o.copy(watermark = o.watermark.copy(shadowEnabled = it)) } }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.export_watermark_repeat), style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = wm.repeatDiagonal,
                        enabled = enabled,
                        onCheckedChange = { onUpdateOptions { o -> o.copy(watermark = o.watermark.copy(repeatDiagonal = it)) } },
                        modifier = Modifier.testTag("export_watermark_repeat_switch")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.export_watermark_preview_toggle), style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = showPreview,
                        onCheckedChange = { showPreview = it },
                        modifier = Modifier.testTag("export_watermark_preview_switch")
                    )
                }

                if (showPreview && wm.isActive) {
                    WatermarkLivePreviewCard(config = wm)
                }

                // Saved watermark presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.export_watermark_presets_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = {
                            presetNameDraft = wm.text.take(20).ifBlank { "Watermark" }
                            showSavePresetDialog = true
                        },
                        enabled = enabled && wm.isActive,
                        modifier = Modifier.testTag("export_watermark_save_preset")
                    ) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.export_watermark_save_preset))
                    }
                }
                if (effectivePresets.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        effectivePresets.forEach { preset ->
                            FilterChip(
                                selected = false,
                                enabled = enabled,
                                onClick = {
                                    onUpdateOptions {
                                        it.copy(watermark = preset.config.copy(enabled = true))
                                    }
                                },
                                label = { Text(preset.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                trailingIcon = {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .size(20.dp)
                                            .clickable(
                                                enabled = enabled,
                                                onClick = { effectiveDeletePreset(preset.id) }
                                            )
                                    ) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = stringResource(R.string.action_close),
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSavePresetDialog) {
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text(stringResource(R.string.export_watermark_save_preset)) },
            text = {
                OutlinedTextField(
                    value = presetNameDraft,
                    onValueChange = { presetNameDraft = it.take(36) },
                    label = { Text(stringResource(R.string.export_watermark_preset_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = presetNameDraft.trim()
                        if (trimmed.isNotEmpty()) {
                            effectiveSavePreset(trimmed, options.watermark)
                        }
                        showSavePresetDialog = false
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(stringResource(R.string.export_watermark_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) {
                    Text(stringResource(R.string.gallery_albums_cancel))
                }
            }
        )
    }
}

@Composable
private fun WmSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(valueText, style = MonoBadgeStyle, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = range, enabled = enabled)
    }
}

@Composable
private fun WatermarkLivePreviewCard(config: WatermarkConfig) {
    val context = LocalContext.current
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(config) {
        val generated = withContext(Dispatchers.Default) {
            val w = 480
            val h = 300
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(AndroidColor.rgb(46, 52, 64))
            WatermarkOverlayRenderer.drawWatermarkOnCanvas(
                targetCanvas = canvas,
                context = context,
                config = config,
                fullCanvasWidth = w,
                fullCanvasHeight = h,
                tileLeft = 0,
                tileTop = 0
            )
            bmp
        }
        previewBmp = generated
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 10f)
            .testTag("export_watermark_preview_card")
    ) {
        val bmp = previewBmp
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = stringResource(R.string.export_watermark_preview_toggle),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
