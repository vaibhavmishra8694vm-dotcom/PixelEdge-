package com.example

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.ui.editor.EditorScreen
import com.example.ui.editor.EditorViewModel
import com.example.ui.navigation.PixelEdgeRoutes
import com.example.ui.theme.PixelEdgeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Instrumented Compose smoke test that opens the real [EditorScreen] with a tiny cached PNG
 * and verifies that the editor renders cleanly without crashing.
 */
@RunWith(AndroidJUnit4::class)
class EditorComposeSmokeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun editorScreenOpensAndRendersRootStateWithoutCrashing() {
        val app = ApplicationProvider.getApplicationContext<PixelEdgeApplication>()
        val container = app.container

        val sampleFile = File(app.cacheDir, "editor_compose_smoke.png")
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF4488CC.toInt())
        FileOutputStream(sampleFile).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()

        val uriString = Uri.fromFile(sampleFile).toString()
        val savedState = SavedStateHandle(mapOf(PixelEdgeRoutes.ARG_PHOTO_URI to uriString))
        val viewModel = EditorViewModel(
            pyramidProxyGenerator = container.pyramidProxyGenerator,
            fullResExportEngine = container.fullResExportEngine,
            batchExportEngine = container.batchExportEngine,
            mediaRepository = container.mediaRepository,
            projectDraftRepository = container.projectDraftRepository,
            settingsRepository = container.settingsRepository,
            exportHistoryRepository = container.exportHistoryRepository,
            customPresetRepository = container.customPresetRepository,
            presetDocumentStorage = container.presetDocumentStorage,
            hardwareProfileInspector = container.hardwareProfileInspector,
            aiRuntimeManager = container.aiRuntimeManager,
            memoryPressureEvents = container.memoryPressureEvents,
            savedStateHandle = savedState
        )

        composeRule.setContent {
            PixelEdgeTheme {
                EditorScreen(
                    viewModel = viewModel,
                    onNavigateBack = {}
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag("editor_preview_canvas").fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithTag("editor_error_state").fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithTag("editor_loading_state").fetchSemanticsNodes().isNotEmpty()
        }

        val ready = composeRule.onAllNodesWithTag("editor_preview_canvas").fetchSemanticsNodes().isNotEmpty()
        if (ready) {
            composeRule.onNodeWithTag("editor_preview_canvas").assertIsDisplayed()
        } else {
            val loading = composeRule.onAllNodesWithTag("editor_loading_state").fetchSemanticsNodes().isNotEmpty()
            val tag = if (loading) "editor_loading_state" else "editor_error_state"
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
        }

        sampleFile.delete()
    }
}
