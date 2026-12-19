package com.example.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.PixelEdgeContainer
import com.example.ui.editor.EditorScreen
import com.example.ui.editor.EditorViewModel
import com.example.ui.gallery.GalleryScreen
import com.example.ui.gallery.GalleryViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import kotlinx.coroutines.flow.StateFlow

@Composable
fun PixelEdgeApp(
    container: PixelEdgeContainer,
    incomingExternalUriFlow: StateFlow<Uri?>,
    onConsumeExternalUri: () -> Unit
) {
    val navController = rememberNavController()
    val pendingExternalUri by incomingExternalUriFlow.collectAsStateWithLifecycle()

    LaunchedEffect(pendingExternalUri) {
        val uri = pendingExternalUri ?: return@LaunchedEffect
        onConsumeExternalUri()
        navController.navigate(PixelEdgeRoutes.editorRoute(uri.toString())) {
            launchSingleTop = true
        }
    }

    NavHost(
        navController = navController,
        startDestination = PixelEdgeRoutes.ROUTE_GALLERY
    ) {
        composable(route = PixelEdgeRoutes.ROUTE_GALLERY) {
            val galleryViewModel: GalleryViewModel = viewModel(
                factory = GalleryViewModel.provideFactory(
                    mediaRepository = container.mediaRepository,
                    settingsRepository = container.settingsRepository,
                    projectDraftRepository = container.projectDraftRepository,
                    exportHistoryRepository = container.exportHistoryRepository,
                    batchExportEngine = container.batchExportEngine,
                    hardwareProfileInspector = container.hardwareProfileInspector,
                    dispatchers = container.dispatchers
                )
            )
            GalleryScreen(
                viewModel = galleryViewModel,
                onOpenEditor = { uriString ->
                    navController.navigate(PixelEdgeRoutes.editorRoute(uriString))
                },
                onOpenSettings = {
                    navController.navigate(PixelEdgeRoutes.ROUTE_SETTINGS)
                }
            )
        }

        composable(
            route = PixelEdgeRoutes.ROUTE_EDITOR_PATTERN,
            arguments = listOf(
                navArgument(PixelEdgeRoutes.ARG_PHOTO_URI) {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) {
            val editorViewModel: EditorViewModel = viewModel(
                factory = EditorViewModel.provideFactory(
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
                    memoryPressureEvents = container.memoryPressureEvents
                )
            )
            EditorScreen(
                viewModel = editorViewModel,
                onNavigateBack = {
                    if (!navController.popBackStack()) {
                        navController.navigate(PixelEdgeRoutes.ROUTE_GALLERY) {
                            popUpTo(0)
                        }
                    }
                }
            )
        }

        composable(route = PixelEdgeRoutes.ROUTE_SETTINGS) {
            val settingsViewModel: SettingsViewModel = viewModel(
                factory = SettingsViewModel.provideFactory(
                    settingsRepository = container.settingsRepository,
                    mediaRepository = container.mediaRepository,
                    projectDraftRepository = container.projectDraftRepository,
                    customPresetRepository = container.customPresetRepository,
                    presetDocumentStorage = container.presetDocumentStorage,
                    hardwareProfileInspector = container.hardwareProfileInspector
                )
            )
            SettingsScreen(
                viewModel = settingsViewModel,
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }
}
