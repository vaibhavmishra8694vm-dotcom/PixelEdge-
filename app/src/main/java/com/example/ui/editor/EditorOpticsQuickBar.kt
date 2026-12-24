package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.LensBlur
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.imaging.lens.LensProfileEntry
import com.example.core.imaging.lens.LensProfileSource
import com.example.core.imaging.raw.DngLensProfile
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import kotlin.math.roundToInt

/**
 * Compact docked Optics panel styled after Lightroom's Optics section.
 * Respects both Light and Dark themes, enforces 48dp minimum touch targets, keeps numeric
 * readouts in monospace, and keeps all user-facing strings in strings.xml.
 */
enum class OpticsPanelMode {
    COMBINED,
    CA_ONLY,
    OPTICS_ONLY
}

@Composable
fun EditorOpticsQuickBar(
    opticsNode: EditNode,
    lensDistortion: Float,
    vignetteAmount: Float,
    lensProfile: DngLensProfile?,
    lensProfileState: LensProfileUiState,
    isAnalyzingCa: Boolean,
    mode: OpticsPanelMode = OpticsPanelMode.COMBINED,
    onToggleAutoCa: (Boolean) -> Unit,
    onCaParamChange: (key: String, value: Float) -> Unit,
    onToggleLensProfile: (Boolean) -> Unit,
    onOpenLensPicker: () -> Unit,
    onDismissLensPicker: () -> Unit,
    onSearchLensProfiles: (String) -> Unit,
    onSelectLensProfile: (LensProfileEntry) -> Unit,
    onClearLensProfile: () -> Unit,
    onImportLensXml: () -> Unit,
    onRemoveImportedXml: (String) -> Unit,
    onDistortionChange: (Float) -> Unit,
    onVignetteChange: (Float) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val autoCaEnabled = opticsNode.boolParam(EditGraph.PARAM_CA_AUTO_ENABLED, false)
    val redCyan = opticsNode.floatParam(EditGraph.PARAM_CA_RED_CYAN, 0f)
    val blueYellow = opticsNode.floatParam(EditGraph.PARAM_CA_BLUE_YELLOW, 0f)
    val defringe = opticsNode.floatParam(EditGraph.PARAM_CA_DEFRINGE, 0f)
    val lensProfileEnabled = opticsNode.boolParam(EditGraph.PARAM_OPTICS_PROFILE_ENABLED, false)
    val appliedSource = LensProfileSource.fromCode(opticsNode.stringParam(EditGraph.PARAM_OPTICS_PROFILE_SOURCE))
    val appliedLabel = opticsNode.stringParam(EditGraph.PARAM_OPTICS_PROFILE_LABEL).orEmpty()

    val hasEmbeddedDng = lensProfile?.hasApplicableCorrections == true
    val hasAutoMatch = lensProfileState.autoMatchedLens != null
    val hasDbLoaded = lensProfileState.databaseSummary.bundledLoaded ||
        lensProfileState.databaseSummary.userImportedLensCount > 0
    val switchEnabled = hasEmbeddedDng || hasAutoMatch || lensProfileEnabled || hasDbLoaded

    val profileStatusText = when {
        lensProfileEnabled && appliedSource == LensProfileSource.EMBEDDED_DNG ->
            stringResource(R.string.editor_optics_profile_embedded)
        lensProfileEnabled && appliedSource == LensProfileSource.LENSFUN_USER_IMPORTED && appliedLabel.isNotEmpty() ->
            stringResource(R.string.editor_optics_profile_lensfun_user, appliedLabel)
        lensProfileEnabled && appliedSource == LensProfileSource.LENSFUN_BUNDLED && appliedLabel.isNotEmpty() ->
            stringResource(R.string.editor_optics_profile_lensfun_bundled, appliedLabel)
        hasEmbeddedDng ->
            stringResource(R.string.editor_optics_profile_embedded)
        hasAutoMatch -> {
            val matched = lensProfileState.autoMatchedLens!!
            if (matched.source == LensProfileSource.LENSFUN_USER_IMPORTED) {
                stringResource(R.string.editor_optics_profile_match_user, matched.displayName)
            } else {
                stringResource(R.string.editor_optics_profile_match_bundled, matched.displayName)
            }
        }
        lensProfileState.isLoadingMatch ->
            stringResource(R.string.editor_optics_profile_matching)
        hasDbLoaded ->
            stringResource(R.string.editor_optics_profile_no_auto_match)
        else ->
            stringResource(R.string.editor_optics_profile_none)
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .testTag("editor_optics_panel")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 290.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Header row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LensBlur,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (mode == OpticsPanelMode.CA_ONLY) {
                            stringResource(R.string.editor_ca_title)
                        } else {
                            stringResource(R.string.editor_optics_title)
                        },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface
                    )
                }
                TextButton(
                    onClick = onReset,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("optics_reset_button")
                ) {
                    Text(
                        text = stringResource(R.string.editor_optics_reset),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            // 1. Remove Chromatic Aberration toggle & manual sliders
            if (mode != OpticsPanelMode.OPTICS_ONLY) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.editor_optics_remove_ca),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = colorScheme.onSurface
                            )
                            if (isAnalyzingCa) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .testTag("optics_ca_progress")
                                )
                            } else if (autoCaEnabled) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = stringResource(R.string.editor_optics_ca_auto_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = stringResource(
                                if (isAnalyzingCa) R.string.editor_optics_remove_ca_analyzing
                                else R.string.editor_optics_ca_manual_hint
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = autoCaEnabled,
                        onCheckedChange = onToggleAutoCa,
                        enabled = !isAnalyzingCa,
                        modifier = Modifier.testTag("optics_auto_ca_switch")
                    )
                }

                OpticsSliderRow(
                    label = stringResource(R.string.editor_optics_ca_red_cyan),
                    value = redCyan,
                    valueRange = -1f..1f,
                    signed = true,
                    onValueChange = { onCaParamChange(EditGraph.PARAM_CA_RED_CYAN, it) },
                    tag = "optics_red_cyan_slider"
                )
                OpticsSliderRow(
                    label = stringResource(R.string.editor_optics_ca_blue_yellow),
                    value = blueYellow,
                    valueRange = -1f..1f,
                    signed = true,
                    onValueChange = { onCaParamChange(EditGraph.PARAM_CA_BLUE_YELLOW, it) },
                    tag = "optics_blue_yellow_slider"
                )
                OpticsSliderRow(
                    label = stringResource(R.string.editor_optics_ca_defringe),
                    value = defringe,
                    valueRange = 0f..1f,
                    signed = false,
                    onValueChange = { onCaParamChange(EditGraph.PARAM_CA_DEFRINGE, it) },
                    tag = "optics_defringe_slider"
                )
            }

            if (mode == OpticsPanelMode.COMBINED) {
                HorizontalDivider(color = colorScheme.outlineVariant)
            }

            // 2. Enable Lens Corrections toggle + honest Profile source status + Picker / Import actions
            if (mode != OpticsPanelMode.CA_ONLY) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.editor_optics_enable_lens_corrections),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = if (switchEnabled) colorScheme.onSurface else colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = profileStatusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (lensProfileEnabled || hasEmbeddedDng || hasAutoMatch) {
                                colorScheme.primary
                            } else {
                                colorScheme.onSurfaceVariant
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("optics_profile_status")
                        )
                    }
                    Switch(
                        checked = lensProfileEnabled,
                        onCheckedChange = onToggleLensProfile,
                        enabled = switchEnabled,
                        modifier = Modifier.testTag("optics_lens_profile_switch")
                    )
                }

                if (lensProfile != null && lensProfile.opcodeSummaryParts().isNotEmpty()) {
                    Text(
                        text = "${stringResource(R.string.editor_optics_profile_label)}: ${
                            lensProfile.opcodeSummaryParts().joinToString(" • ")
                        }",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("optics_opcode_summary")
                    )
                }

                // Offline Lensfun DB summary & picker/import row
                val summary = lensProfileState.databaseSummary
                Text(
                    text = if (summary.bundledLoaded) {
                        stringResource(
                            R.string.editor_optics_db_ready_summary,
                            summary.bundledLensCount + summary.userImportedLensCount
                        )
                    } else if (summary.userImportedLensCount > 0) {
                        stringResource(R.string.editor_optics_db_user_only_summary, summary.userImportedLensCount)
                    } else {
                        stringResource(R.string.editor_optics_profile_db_unavailable)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    modifier = Modifier.testTag("optics_db_status_note")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onOpenLensPicker,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("optics_choose_lens_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(
                            text = stringResource(R.string.editor_optics_choose_lens),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    OutlinedButton(
                        onClick = onImportLensXml,
                        enabled = !lensProfileState.isImportingXml,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("optics_import_xml_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileUpload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(
                            text = stringResource(R.string.editor_optics_import_xml),
                            maxLines = 1,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                HorizontalDivider(color = colorScheme.outlineVariant)

                // 3. Manual Distortion & Vignetting corrections (synced with Crop & Vignette nodes)
                OpticsSliderRow(
                    label = stringResource(R.string.editor_optics_distortion),
                    value = lensDistortion,
                    valueRange = -1f..1f,
                    signed = true,
                    onValueChange = onDistortionChange,
                    tag = "optics_distortion_slider"
                )
                OpticsSliderRow(
                    label = stringResource(R.string.editor_optics_vignetting),
                    value = vignetteAmount,
                    valueRange = -1f..1f,
                    signed = true,
                    onValueChange = onVignetteChange,
                    tag = "optics_vignette_slider"
                )
                Text(
                    text = stringResource(R.string.editor_optics_manual_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (lensProfileState.isPickerOpen) {
        LensProfilePickerDialog(
            state = lensProfileState,
            activeProfileId = opticsNode.stringParam(EditGraph.PARAM_OPTICS_PROFILE_ID).orEmpty(),
            onDismiss = onDismissLensPicker,
            onQueryChange = onSearchLensProfiles,
            onSelectLens = onSelectLensProfile,
            onClearLens = onClearLensProfile,
            onImportXml = onImportLensXml,
            onRemoveImportedFile = onRemoveImportedXml
        )
    }
}

@Composable
private fun LensProfilePickerDialog(
    state: LensProfileUiState,
    activeProfileId: String,
    onDismiss: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectLens: (LensProfileEntry) -> Unit,
    onClearLens: () -> Unit,
    onImportXml: () -> Unit,
    onRemoveImportedFile: (String) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.editor_optics_picker_title),
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = state.pickerQuery,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.editor_optics_picker_search_hint)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (state.pickerQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { onQueryChange("") },
                                modifier = Modifier.testTag("optics_picker_clear_search")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.editor_optics_picker_clear_search)
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("optics_picker_search_input")
                )

                if (state.databaseSummary.userImportedFiles.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.editor_optics_imported_files_label),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colorScheme.onSurfaceVariant
                        )
                        state.databaseSummary.userImportedFiles.forEach { fileName ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = fileName,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { onRemoveImportedFile(fileName) },
                                        modifier = Modifier.testTag("optics_remove_imported_$fileName")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = stringResource(R.string.editor_optics_remove_xml),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                when {
                    state.isSearchingPicker -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        }
                    }
                    state.pickerResults.isEmpty() -> {
                        Text(
                            text = stringResource(R.string.editor_optics_picker_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp)
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(state.pickerResults, key = { it.id }) { entry ->
                                val isActive = entry.id == activeProfileId
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isActive) {
                                        colorScheme.primaryContainer
                                    } else {
                                        colorScheme.surfaceContainerLow
                                    },
                                    border = if (isActive) {
                                        BorderStroke(1.dp, colorScheme.primary)
                                    } else {
                                        null
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .clickable { onSelectLens(entry) }
                                        .testTag("optics_picker_item")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Text(
                                            text = entry.displayName,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = if (isActive) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        val sourceTag = if (entry.source == LensProfileSource.LENSFUN_USER_IMPORTED) {
                                            stringResource(R.string.editor_optics_source_user_xml)
                                        } else {
                                            stringResource(R.string.editor_optics_source_bundled_db)
                                        }
                                        Text(
                                            text = "$sourceTag • ${entry.summaryParts().joinToString(", ")}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isActive) {
                                                colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                            } else {
                                                colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onImportXml,
                    modifier = Modifier.testTag("optics_picker_import_button")
                ) {
                    Text(stringResource(R.string.editor_optics_import_xml))
                }
                if (activeProfileId.isNotEmpty()) {
                    TextButton(
                        onClick = onClearLens,
                        modifier = Modifier.testTag("optics_picker_clear_button")
                    ) {
                        Text(stringResource(R.string.editor_optics_clear_profile))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("optics_picker_close_button")
            ) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@Composable
private fun OpticsSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    signed: Boolean,
    onValueChange: (Float) -> Unit,
    tag: String
) {
    val colorScheme = MaterialTheme.colorScheme
    val displayInt = (value * 100f).roundToInt()
    val formatted = if (signed) {
        if (displayInt > 0) "+$displayInt" else "$displayInt"
    } else {
        "$displayInt"
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = colorScheme.onSurface
            )
            Text(
                text = formatted,
                style = MonoBadgeStyle,
                color = if (displayInt != 0) colorScheme.primary else colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = colorScheme.primary,
                activeTrackColor = colorScheme.primary,
                inactiveTrackColor = colorScheme.surfaceContainerHighest
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(tag)
        )
    }
}
