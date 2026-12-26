package com.example.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.common.AppLocaleManager
import com.example.core.common.UriFileHelper
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.StudioLookPackCodec
import com.example.core.imaging.ColorSpaceManager
import com.example.core.ml.DeviceHardwareProfile
import com.example.domain.model.AppThemeMode
import com.example.ui.editor.PresetImportConflictDialog
import com.example.ui.gallery.SortOrderBottomSheet
import com.example.ui.gallery.labelResId
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import kotlinx.coroutines.flow.collectLatest
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateBack: () -> Unit,
    onOpenLicenses: () -> Unit = {},
    onOpenTips: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showSortSheet by rememberSaveable { mutableStateOf(false) }
    val spacing = LocalStudioSpacing.current

    val importPresetLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.inspectPresetFileUri(uri) }

    val backupPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) viewModel.backupAllPresetsToUri(uri) }

    val backupLibraryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) viewModel.backupLibraryDataToUri(uri) }

    val restoreLibraryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.restoreLibraryDataFromUri(uri) }

    LaunchedEffect(Unit) {
        viewModel.refreshCacheSize()
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                is SettingsEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = spacing.screenEdge, vertical = spacing.sm),
                verticalArrangement = Arrangement.spacedBy(spacing.md)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.settings_privacy_badge),
                            style = MonoBadgeStyle,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }

                SettingsSectionCard(title = stringResource(R.string.settings_section_appearance)) {
                    Text(
                        text = stringResource(R.string.settings_theme_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(spacing.sm))

                    val themeOptions = listOf(
                        AppThemeMode.SYSTEM to R.string.settings_theme_system,
                        AppThemeMode.LIGHT to R.string.settings_theme_light,
                        AppThemeMode.DARK to R.string.settings_theme_dark
                    )
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_theme_selector")
                    ) {
                        themeOptions.forEachIndexed { index, (mode, labelRes) ->
                            SegmentedButton(
                                selected = uiState.settings.themeMode == mode,
                                onClick = { viewModel.updateThemeMode(mode) },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = themeOptions.size),
                                modifier = Modifier.testTag("settings_theme_${mode.key}")
                            ) {
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(spacing.md))

                    val languageContext = LocalContext.current
                    val languageActivity = remember(languageContext) {
                        var ctx: Context? = languageContext
                        while (ctx is ContextWrapper) {
                            if (ctx is Activity) break
                            ctx = ctx.baseContext
                        }
                        ctx as? Activity
                    }
                    val currentLanguageTag = remember(uiState.settings.languageTag, languageContext) {
                        val stored = AppLocaleManager.normalizeTag(uiState.settings.languageTag)
                        stored.ifEmpty { AppLocaleManager.getSavedTag(languageContext) }
                    }

                    Text(
                        text = stringResource(R.string.settings_language_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(spacing.sm))

                    val languageOptions = listOf(
                        AppLocaleManager.TAG_SYSTEM to R.string.settings_language_system,
                        AppLocaleManager.TAG_ENGLISH to R.string.settings_language_english,
                        AppLocaleManager.TAG_HINDI to R.string.settings_language_hindi
                    )
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_language_selector")
                    ) {
                        languageOptions.forEachIndexed { index, (tag, labelRes) ->
                            SegmentedButton(
                                selected = currentLanguageTag == tag,
                                onClick = {
                                    viewModel.updateLanguageTag(tag)
                                    AppLocaleManager.applyLanguage(languageContext, languageActivity, tag)
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = languageOptions.size),
                                modifier = Modifier.testTag("settings_language_${tag.ifEmpty { "system" }}")
                            ) {
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                SettingsSectionCard(title = stringResource(R.string.settings_section_gallery)) {
                    Text(
                        text = stringResource(R.string.settings_grid_columns),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(spacing.sm))

                    val options = listOf(3, 4, 5)
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_grid_density_selector")
                    ) {
                        options.forEachIndexed { index, count ->
                            SegmentedButton(
                                selected = uiState.settings.gridColumns == count,
                                onClick = { viewModel.updateGridColumns(count) },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                                modifier = Modifier.testTag("settings_grid_col_$count")
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_grid_columns_option, count),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(spacing.md))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(spacing.sm))

                    Surface(
                        onClick = { showSortSheet = true },
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_default_sort_row")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_default_sort),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = stringResource(uiState.settings.defaultSortOrder.labelResId()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(spacing.sm))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(spacing.sm))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = stringResource(R.string.settings_show_grid_badges),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.settings_show_grid_badges_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = uiState.settings.showGridBadges,
                            onCheckedChange = viewModel::updateShowGridBadges,
                            modifier = Modifier.testTag("settings_show_grid_badges_switch")
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = stringResource(R.string.settings_hide_rejected_photos),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.settings_hide_rejected_photos_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = uiState.settings.hideRejectedPhotos,
                            onCheckedChange = viewModel::updateHideRejectedPhotos,
                            modifier = Modifier.testTag("settings_hide_rejected_switch")
                        )
                    }
                }

                SettingsSectionCard(title = stringResource(R.string.settings_section_library_backup)) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = stringResource(R.string.settings_library_backup_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.settings_library_backup_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    backupLibraryLauncher.launch("PixelEdge_Library_Backup.json")
                                },
                                enabled = !uiState.isTransferringLibraryBackup,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_backup_library_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.settings_library_backup_cta))
                            }
                            OutlinedButton(
                                onClick = {
                                    restoreLibraryLauncher.launch(
                                        arrayOf("application/json", "application/octet-stream", "*/*")
                                    )
                                },
                                enabled = !uiState.isTransferringLibraryBackup,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_restore_library_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.UploadFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.settings_library_restore_cta))
                            }
                        }
                    }
                }

                SettingsSectionCard(
                    title = stringResource(R.string.settings_section_storage),
                    trailing = {
                        IconButton(
                            onClick = viewModel::refreshCacheSize,
                            enabled = !uiState.isClearingCache,
                            modifier = Modifier.testTag("settings_refresh_storage_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.action_refresh),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                ) {
                    val report = uiState.storageReport
                    val cleanDateText = remember(uiState.lastCleanedMillis) {
                        if (uiState.lastCleanedMillis > 0L) {
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                .format(Date(uiState.lastCleanedMillis))
                        } else {
                            null
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_cache_size),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${UriFileHelper.formatFileSize(report.totalReclaimableBytes)} • ${report.totalReclaimableFileCount} file(s)",
                                    style = MonoSpecStyle,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("settings_cache_size_text")
                                )
                            }
                            if (uiState.isClearingCache) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                        HardwareSpecRow(
                            label = stringResource(R.string.settings_storage_thumbnails),
                            value = "${UriFileHelper.formatFileSize(report.thumbnailCacheBytes)} (${report.thumbnailFileCount})"
                        )
                        HardwareSpecRow(
                            label = stringResource(R.string.settings_storage_scratch),
                            value = "${UriFileHelper.formatFileSize(report.decodeScratchBytes)} (${report.decodeScratchFileCount})"
                        )
                        HardwareSpecRow(
                            label = stringResource(R.string.settings_storage_orphaned),
                            value = "${UriFileHelper.formatFileSize(report.orphanedTempBytes)} (${report.orphanedTempFileCount})"
                        )
                        HardwareSpecRow(
                            label = stringResource(R.string.settings_storage_projects_db),
                            value = "${UriFileHelper.formatFileSize(report.databaseBytes)} • ${uiState.savedDraftCount} draft(s)",
                            isLast = true
                        )

                        Text(
                            text = if (cleanDateText != null) {
                                stringResource(R.string.settings_storage_last_cleaned, cleanDateText)
                            } else {
                                stringResource(R.string.settings_storage_never_cleaned)
                            },
                            style = MonoBadgeStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_storage_last_cleaned_text")
                        )
                        Text(
                            text = stringResource(R.string.settings_storage_protected_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = viewModel::clearTempAndScratch,
                                enabled = !uiState.isClearingCache,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_clear_temp_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_clear_temp_only),
                                    maxLines = 1
                                )
                            }
                            OutlinedButton(
                                onClick = viewModel::clearCache,
                                enabled = !uiState.isClearingCache,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_clear_cache_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.settings_clear_cache),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                SettingsSectionCard(title = stringResource(R.string.settings_section_presets)) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = stringResource(R.string.settings_presets_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(
                                R.string.settings_presets_count_summary,
                                uiState.customPresetCount,
                                StudioLookPackCodec.CURRENT_PACK_VERSION
                            ),
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_presets_summary_text")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    importPresetLauncher.launch(
                                        arrayOf("application/json", "application/octet-stream", "*/*")
                                    )
                                },
                                enabled = !uiState.isTransferringPresets,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_import_presets_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.UploadFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.settings_presets_import))
                            }
                            OutlinedButton(
                                onClick = {
                                    backupPackLauncher.launch("PixelEdge_Presets_Backup.pxpack.json")
                                },
                                enabled = uiState.customPresetCount > 0 && !uiState.isTransferringPresets,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_export_presets_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.settings_presets_backup))
                            }
                        }
                    }
                }

                HardwareInfoCard(
                    profile = uiState.hardwareProfile,
                    isProbing = uiState.isProbingHardware,
                    onRefresh = viewModel::refreshHardwareProbe
                )

                OfflineAiModelsCard(
                    models = uiState.installedAiModels,
                    onOpenLicenses = onOpenLicenses
                )

                SettingsSectionCard(title = stringResource(R.string.settings_section_about)) {
                    Surface(
                        onClick = onOpenTips,
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_tips_row")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_tips_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = stringResource(R.string.settings_tips_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(spacing.sm))

                    Surface(
                        onClick = onOpenLicenses,
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_open_source_licenses_row")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_open_source_licenses),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = stringResource(R.string.settings_open_source_licenses_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(spacing.lg))
            }
        }
    }

    if (showSortSheet) {
        SortOrderBottomSheet(
            currentSortOrder = uiState.settings.defaultSortOrder,
            onSelect = viewModel::updateSortOrder,
            onDismiss = { showSortSheet = false }
        )
    }

    PresetImportConflictDialog(
        preview = uiState.pendingPresetImportPreview,
        selectedStrategy = uiState.selectedImportStrategy,
        onSelectStrategy = viewModel::selectImportStrategy,
        onConfirmImport = viewModel::confirmPresetImport,
        onDismiss = viewModel::cancelPresetImport
    )
}

@Composable
private fun SettingsSectionCard(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val spacing = LocalStudioSpacing.current
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(spacing.cardPadding)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    style = MonoBadgeStyle,
                    color = MaterialTheme.colorScheme.primary
                )
                trailing?.invoke()
            }
            Spacer(modifier = Modifier.height(spacing.sm))
            content()
        }
    }
}

@Composable
private fun HardwareInfoCard(
    profile: DeviceHardwareProfile?,
    isProbing: Boolean,
    onRefresh: () -> Unit
) {
    val supportedLabel = stringResource(R.string.settings_hw_supported)
    val unavailableLabel = stringResource(R.string.settings_hw_unavailable)

    SettingsSectionCard(
        title = stringResource(R.string.settings_section_hardware),
        trailing = {
            IconButton(
                onClick = onRefresh,
                enabled = !isProbing,
                modifier = Modifier.testTag("settings_refresh_hardware_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.settings_refresh_hardware),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    ) {
        if (profile == null || isProbing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.settings_hw_probing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val context = LocalContext.current
            val budget = remember(profile) { TilePyramidScheduler.computeBudget(profile) }
            val displayTarget = remember(context) { ColorSpaceManager.detectDisplayTarget(context) }

            Column(modifier = Modifier.testTag("settings_hardware_info_card")) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(bottom = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "${profile.gpu.glVendor} • ${profile.gpu.glRenderer}",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_gles),
                    value = "${profile.gpu.glEsMajorVersion}.${profile.gpu.glEsMinorVersion} (${if (profile.gpu.supportsGlEs32) "ES 3.2 ✓" else "Legacy"})"
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_pipeline),
                    value = if (budget.useHalfFloat16Bit) {
                        "16-bit GL_RGBA16F Linear"
                    } else {
                        "8-bit GL_RGBA8 Fallback"
                    }
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_color_target),
                    value = displayTarget.displayName
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_max_tex),
                    value = "${profile.gpu.maxTextureSize} × ${profile.gpu.maxTextureSize} px"
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_float_tex),
                    value = buildString {
                        append("FP32: ")
                        append(if (profile.gpu.supportsTextureFloat) supportedLabel else unavailableLabel)
                        append(" • FP16: ")
                        append(if (profile.gpu.supportsColorBufferHalfFloat) supportedLabel else unavailableLabel)
                    }
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_vulkan),
                    value = profile.gpu.vulkan.formattedVersion
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_ram),
                    value = "${UriFileHelper.formatFileSize(profile.memory.availableRamBytes)} free / ${UriFileHelper.formatFileSize(profile.memory.totalRamBytes)}" +
                        if (profile.memory.isLowMemory) " (Low Mem)" else ""
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_tile),
                    value = "${budget.tileSizePx}px tile • ${budget.overlapHaloPx}px halo • ${budget.pyramidMaxPreviewDimPx}px proxy"
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_cache_limits),
                    value = "${budget.maxCachedTextures} textures • ${budget.maxCachedFbos} FBOs"
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_cpu),
                    value = "${profile.cpuCoreCount} cores"
                )
                HardwareSpecRow(
                    label = stringResource(R.string.settings_hw_ml),
                    value = "${profile.ml.recommendedDelegate.label} (${profile.ml.summary})",
                    isLast = true
                )
            }
        }
    }
}

@Composable
private fun HardwareSpecRow(
    label: String,
    value: String,
    isLast: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp)
        )
        Text(
            text = value,
            style = MonoSpecStyle,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
    if (!isLast) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
}

@Composable
private fun OfflineAiModelsCard(
    models: List<com.example.core.ai.InstalledAiModelInfo>,
    onOpenLicenses: () -> Unit
) {
    SettingsSectionCard(
        title = stringResource(R.string.settings_ai_models_title)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_ai_models_card"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.settings_ai_models_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val denoiseLabel = stringResource(R.string.settings_ai_models_denoise_classic)
            val gpuOnlyLabel = stringResource(R.string.settings_ai_models_gpu_only)
            val installedLabel = stringResource(R.string.settings_ai_models_installed)
            val missingLabel = stringResource(R.string.settings_ai_models_not_installed)
            if (models.isEmpty()) {
                Text(
                    text = missingLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                models.forEachIndexed { idx, model ->
                    val statusParts = buildList {
                        if (model.isInstalled && model.sizeMbLabel.isNotBlank()) {
                            add(model.sizeMbLabel)
                        } else if (model.isInstalled) {
                            add(installedLabel)
                        } else {
                            add(missingLabel)
                        }
                        if (model.gpuOnly) add(gpuOnlyLabel)
                        if (model.scale > 1) add("${model.scale}x")
                    }
                    HardwareSpecRow(
                        label = model.displayName,
                        value = statusParts.joinToString(" • "),
                        isLast = false
                    )
                    if (model.modelNote.isNotBlank()) {
                        Text(
                            text = model.modelNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            HardwareSpecRow(
                label = stringResource(R.string.settings_ai_models_denoise_label),
                value = denoiseLabel,
                isLast = true
            )
            TextButton(
                onClick = onOpenLicenses,
                modifier = Modifier.testTag("settings_ai_models_licenses_button")
            ) {
                Text(text = stringResource(R.string.settings_ai_models_view_licenses))
            }
        }
    }
}

