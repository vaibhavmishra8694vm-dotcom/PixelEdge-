package com.example.ui.settings

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class LicenseCategory(val titleRes: Int) {
    FONTS(R.string.licenses_section_fonts),
    ML_MODEL(R.string.licenses_section_ml_model),
    LIBRARIES(R.string.licenses_section_libraries)
}

data class OpenSourceLicenseEntry(
    val id: String,
    val title: String,
    val licenseBadge: String,
    val category: LicenseCategory,
    val assetPath: String
)

object OpenSourceLicenseCatalog {
    val entries: List<OpenSourceLicenseEntry> = listOf(
        OpenSourceLicenseEntry(
            id = "font_bebas_neue",
            title = "Bebas Neue",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_bebas_neue_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "font_dm_serif_display",
            title = "DM Serif Display",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_dm_serif_display_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "font_inter",
            title = "Inter",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_inter_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "font_jetbrains_mono",
            title = "JetBrains Mono",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_jetbrains_mono_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "font_lora",
            title = "Lora",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_lora_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "font_noto_sans_devanagari",
            title = "Noto Sans Devanagari",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_noto_sans_devanagari_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "font_oswald",
            title = "Oswald",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_oswald_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "font_pacifico",
            title = "Pacifico",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_pacifico_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "font_playfair_display",
            title = "Playfair Display",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_playfair_display_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "font_space_grotesk",
            title = "Space Grotesk",
            licenseBadge = "SIL OFL 1.1",
            category = LicenseCategory.FONTS,
            assetPath = "licenses/font_space_grotesk_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "mediapipe_selfie_segmenter",
            title = "MediaPipe Selfie Segmenter",
            licenseBadge = "Apache 2.0",
            category = LicenseCategory.ML_MODEL,
            assetPath = "licenses/mediapipe_selfie_segmenter_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "mlkit_face_detection",
            title = "Google ML Kit Face Detection (16.1.7)",
            licenseBadge = "ML Kit Terms",
            category = LicenseCategory.ML_MODEL,
            assetPath = "licenses/mlkit_face_detection_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "nafnet_gopro_width32",
            title = "NAFNet-GoPro-width32 (Motion deblur)",
            licenseBadge = "MIT / Apache 2.0",
            category = LicenseCategory.ML_MODEL,
            assetPath = "licenses/nafnet_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "gopro_dataset_cc_by_4",
            title = "GOPRO_Large Dataset (Nah et al., CVPR 2017)",
            licenseBadge = "CC BY 4.0",
            category = LicenseCategory.ML_MODEL,
            assetPath = "licenses/gopro_dataset_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "real_esrgan_x4v3",
            title = "Real-ESRGAN General x4v3 (Super-Res)",
            licenseBadge = "BSD 3-Clause",
            category = LicenseCategory.ML_MODEL,
            assetPath = "licenses/real_esrgan_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "litert",
            title = "LiteRT (TensorFlow Lite Runtime)",
            licenseBadge = "Apache 2.0",
            category = LicenseCategory.LIBRARIES,
            assetPath = "licenses/litert_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "androidx_heifwriter",
            title = "AndroidX HeifWriter (1.2.0)",
            licenseBadge = "Apache 2.0",
            category = LicenseCategory.LIBRARIES,
            assetPath = "licenses/heifwriter_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "libraw_0_22_3",
            title = "LibRaw 0.22.3 (Camera RAW decoder)",
            licenseBadge = "CDDL-1.0",
            category = LicenseCategory.LIBRARIES,
            assetPath = "licenses/libraw_CDDL_1_0_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "lensfun_db_cc_by_sa_3",
            title = "Lensfun Lens Database (1,583 lenses)",
            licenseBadge = "CC BY-SA 3.0",
            category = LicenseCategory.LIBRARIES,
            assetPath = "licenses/lensfun_CC_BY_SA_3_0_LICENSE.txt"
        ),
        OpenSourceLicenseEntry(
            id = "android_core_apache_libraries",
            title = "AndroidX, Kotlin, Coroutines, Coil & Transitive Libs",
            licenseBadge = "Apache 2.0",
            category = LicenseCategory.LIBRARIES,
            assetPath = "licenses/apache_2_0_libraries_LICENSE.txt"
        )
    )

    suspend fun loadLicenseText(context: Context, assetPath: String): String =
        withContext(Dispatchers.IO) {
            context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenSourceLicensesScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val spacing = LocalStudioSpacing.current
    val colorScheme = MaterialTheme.colorScheme
    var selectedEntry by remember { mutableStateOf<OpenSourceLicenseEntry?>(null) }

    val groupedSections = remember {
        LicenseCategory.entries.mapNotNull { category ->
            val items = OpenSourceLicenseCatalog.entries.filter { it.category == category }
            if (items.isEmpty()) null else category to items
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colorScheme.background,
                    titleContentColor = colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("licenses_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.licenses_title),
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
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .navigationBarsPadding()
                    .testTag("licenses_list"),
                contentPadding = PaddingValues(
                    horizontal = spacing.screenEdge,
                    vertical = spacing.sm
                ),
                verticalArrangement = Arrangement.spacedBy(spacing.md)
            ) {
                item(key = "licenses_intro") {
                    Text(
                        text = stringResource(R.string.licenses_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }

                items(groupedSections, key = { it.first.name }) { (category, entries) ->
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(spacing.cardPadding)) {
                            Text(
                                text = stringResource(category.titleRes),
                                style = MonoBadgeStyle,
                                color = colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(spacing.sm))
                            entries.forEachIndexed { index, entry ->
                                Surface(
                                    onClick = { selectedEntry = entry },
                                    shape = RoundedCornerShape(10.dp),
                                    color = colorScheme.surfaceContainer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("license_item_${entry.id}")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(end = 8.dp)
                                        ) {
                                            Text(
                                                text = entry.title,
                                                style = MaterialTheme.typography.titleSmall.copy(
                                                    fontWeight = FontWeight.Medium
                                                ),
                                                color = colorScheme.onSurface
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = entry.licenseBadge,
                                                style = MonoSpecStyle,
                                                color = colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                if (index < entries.lastIndex) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                }
                            }
                        }
                    }
                }

                item(key = "licenses_bottom_spacer") {
                    Spacer(modifier = Modifier.height(spacing.md))
                }
            }
        }
    }

    val active = selectedEntry
    if (active != null) {
        var licenseText by remember(active.id) { mutableStateOf<String?>(null) }
        var loadError by remember(active.id) { mutableStateOf(false) }
        val errorFallback = stringResource(R.string.licenses_load_error)

        LaunchedEffect(active.id) {
            loadError = false
            licenseText = null
            val result = runCatching {
                OpenSourceLicenseCatalog.loadLicenseText(context, active.assetPath)
            }
            if (result.isSuccess) {
                licenseText = result.getOrNull().orEmpty()
            } else {
                loadError = true
            }
        }

        AlertDialog(
            onDismissRequest = { selectedEntry = null },
            title = {
                Column {
                    Text(
                        text = active.title,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = active.licenseBadge,
                        style = MonoSpecStyle,
                        color = colorScheme.primary
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 420.dp)
                ) {
                    HorizontalDivider(color = colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(8.dp))
                    when {
                        loadError -> Text(
                            text = errorFallback,
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.error
                        )
                        licenseText == null -> Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.dp)
                        }
                        else -> SelectionContainer {
                            Text(
                                text = licenseText.orEmpty(),
                                style = MonoSpecStyle.copy(
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                ),
                                color = colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState())
                                    .testTag("license_dialog_text")
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { selectedEntry = null },
                    modifier = Modifier.testTag("license_dialog_close")
                ) {
                    Text(stringResource(R.string.licenses_close))
                }
            }
        )
    }
}
