package com.example.ui.navigation

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.PixelEdgeContainer
import com.example.R
import com.example.ui.editor.EditorScreen
import com.example.ui.editor.EditorViewModel
import com.example.ui.editor.EditorWindowLayout
import com.example.ui.exports.ExportedPhotoViewerScreen
import com.example.ui.exports.ExportsViewModel
import com.example.ui.exports.PixelEdgeExportsScreen
import com.example.ui.gallery.GalleryScreen
import com.example.ui.gallery.GalleryViewModel
import com.example.ui.home.HomeScreen
import com.example.ui.settings.OpenSourceLicensesScreen
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.welcome.WelcomeWizardPolicy
import com.example.ui.welcome.WelcomeWizardScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private data class TopLevelTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val TOP_LEVEL_TABS = listOf(
    TopLevelTab(
        route = PixelEdgeRoutes.ROUTE_HOME,
        labelRes = R.string.nav_home,
        selectedIcon = Icons.Rounded.Home,
        unselectedIcon = Icons.Outlined.Home,
        testTag = "nav_tab_home"
    ),
    TopLevelTab(
        route = PixelEdgeRoutes.ROUTE_GALLERY,
        labelRes = R.string.nav_gallery,
        selectedIcon = Icons.Rounded.Collections,
        unselectedIcon = Icons.Outlined.Collections,
        testTag = "nav_tab_gallery"
    ),
    TopLevelTab(
        route = PixelEdgeRoutes.ROUTE_PIXELEDGE,
        labelRes = R.string.nav_pixeledge,
        selectedIcon = Icons.Rounded.PhotoLibrary,
        unselectedIcon = Icons.Outlined.PhotoLibrary,
        testTag = "nav_tab_pixeledge"
    )
)

@Composable
fun PixelEdgeApp(
    container: PixelEdgeContainer,
    incomingExternalUriFlow: StateFlow<Uri?>,
    launchedWithExternalPhotoFlow: StateFlow<Boolean> = MutableStateFlow(false),
    onConsumeExternalUri: () -> Unit
) {
    val navController = rememberNavController()
    val pendingExternalUri by incomingExternalUriFlow.collectAsStateWithLifecycle()
    val launchedWithExternalPhoto by launchedWithExternalPhotoFlow.collectAsStateWithLifecycle()
    val loadedSettings by container.settingsRepository.settings
        .collectAsStateWithLifecycle(initialValue = null)
    val coroutineScope = rememberCoroutineScope()
    var dismissedFirstRunWelcome by rememberSaveable { mutableStateOf(false) }

    val showFirstRunWizard = WelcomeWizardPolicy.shouldShowFirstRunWizard(
        welcomeSeen = loadedSettings?.welcomeSeen,
        launchedWithExternalPhoto = launchedWithExternalPhoto,
        dismissedThisSession = dismissedFirstRunWelcome
    )

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val currentRoute = currentDestination?.route
    val showBottomBar = PixelEdgeNavPolicy.shouldShowBottomBar(currentRoute)

    // Share Gallery & Exports ViewModels across top-level tabs so switching tabs
    // is instant and preserves scroll position, filters, and selection state.
    val sharedGalleryViewModel: GalleryViewModel = viewModel(
        factory = GalleryViewModel.provideFactory(
            mediaRepository = container.mediaRepository,
            settingsRepository = container.settingsRepository,
            projectDraftRepository = container.projectDraftRepository,
            exportHistoryRepository = container.exportHistoryRepository,
            batchExportEngine = container.batchExportEngine,
            hardwareProfileInspector = container.hardwareProfileInspector,
            dispatchers = container.dispatchers,
            libraryOrganizationRepository = container.libraryOrganizationRepository,
            customPresetRepository = container.customPresetRepository
        )
    )
    val sharedExportsViewModel: ExportsViewModel = viewModel(
        factory = ExportsViewModel.provideFactory(
            mediaRepository = container.mediaRepository,
            exportHistoryRepository = container.exportHistoryRepository,
            projectDraftRepository = container.projectDraftRepository,
            dispatchers = container.dispatchers
        )
    )

    val navigateToTopLevelTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(pendingExternalUri) {
        val uri = pendingExternalUri ?: return@LaunchedEffect
        onConsumeExternalUri()
        navController.navigate(PixelEdgeNavPolicy.resolveExternalIntentRoute(uri.toString())) {
            launchSingleTop = true
        }
    }

    if (showFirstRunWizard) {
        WelcomeWizardScreen(
            isReplay = false,
            onComplete = {
                dismissedFirstRunWelcome = true
                coroutineScope.launch {
                    container.settingsRepository.setWelcomeSeen(true)
                }
            }
        )
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = EditorWindowLayout.shouldUseNavigationRail(maxWidth.value)
        val navRailDesc = stringResource(R.string.nav_rail_content_desc)

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (showBottomBar && !useNavigationRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.testTag("main_bottom_navigation_bar")
                    ) {
                        TOP_LEVEL_TABS.forEach { tab ->
                            val selected = currentDestination?.hierarchy?.any { it.route == tab.route } == true
                            val label = stringResource(tab.labelRes)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTopLevelTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { outerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(outerPadding)
                    .consumeWindowInsets(outerPadding)
            ) {
                if (showBottomBar && useNavigationRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        windowInsets = NavigationRailDefaults.windowInsets,
                        modifier = Modifier
                            .fillMaxHeight()
                            .semantics { contentDescription = navRailDesc }
                            .testTag("main_navigation_rail")
                    ) {
                        TOP_LEVEL_TABS.forEach { tab ->
                            val selected = currentDestination?.hierarchy?.any { it.route == tab.route } == true
                            val label = stringResource(tab.labelRes)
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTopLevelTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    NavHost(
                navController = navController,
                startDestination = PixelEdgeNavPolicy.START_ROUTE
            ) {
                composable(route = PixelEdgeRoutes.ROUTE_HOME) {
                    HomeScreen(
                        galleryViewModel = sharedGalleryViewModel,
                        customPresetRepository = container.customPresetRepository,
                        presetDocumentStorage = container.presetDocumentStorage,
                        onOpenEditor = { uriString ->
                            navController.navigate(PixelEdgeRoutes.editorRoute(uriString))
                        },
                        onOpenGalleryTab = {
                            navigateToTopLevelTab(PixelEdgeRoutes.ROUTE_GALLERY)
                        },
                        onOpenRawInGallery = {
                            sharedGalleryViewModel.openRawAlbum()
                            navigateToTopLevelTab(PixelEdgeRoutes.ROUTE_GALLERY)
                        },
                        onOpenSettings = {
                            navController.navigate(PixelEdgeRoutes.ROUTE_SETTINGS)
                        }
                    )
                }

                composable(route = PixelEdgeRoutes.ROUTE_GALLERY) {
                    GalleryScreen(
                        viewModel = sharedGalleryViewModel,
                        onOpenEditor = { uriString ->
                            navController.navigate(PixelEdgeRoutes.editorRoute(uriString))
                        },
                        onOpenSettings = {
                            navController.navigate(PixelEdgeRoutes.ROUTE_SETTINGS)
                        }
                    )
                }

                composable(route = PixelEdgeRoutes.ROUTE_PIXELEDGE) {
                    PixelEdgeExportsScreen(
                        viewModel = sharedExportsViewModel,
                        onOpenViewer = { uriString ->
                            navController.navigate(PixelEdgeRoutes.exportViewerRoute(uriString))
                        },
                        onOpenPhotoInEditor = { uriString ->
                            navController.navigate(PixelEdgeRoutes.editorRoute(uriString))
                        }
                    )
                }

                composable(
                    route = PixelEdgeRoutes.ROUTE_EXPORT_VIEWER_PATTERN,
                    arguments = listOf(
                        navArgument(PixelEdgeRoutes.ARG_PHOTO_URI) {
                            type = NavType.StringType
                            defaultValue = ""
                        }
                    )
                ) { entry ->
                    val uri = entry.arguments?.getString(PixelEdgeRoutes.ARG_PHOTO_URI).orEmpty()
                    ExportedPhotoViewerScreen(
                        photoUri = uri,
                        viewModel = sharedExportsViewModel,
                        onNavigateBack = { navController.popBackStack() },
                        onEditPhoto = { targetUri ->
                            navController.navigate(PixelEdgeRoutes.editorRoute(targetUri))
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
                            memoryPressureEvents = container.memoryPressureEvents,
                            restoreDerivedAssetStore = container.restoreDerivedAssetStore,
                            lensProfileRepository = container.lensProfileRepository
                        )
                    )
                    EditorScreen(
                        viewModel = editorViewModel,
                        onNavigateBack = {
                            if (!navController.popBackStack()) {
                                navController.navigate(PixelEdgeRoutes.ROUTE_HOME) {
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
                            hardwareProfileInspector = container.hardwareProfileInspector,
                            libraryOrganizationRepository = container.libraryOrganizationRepository,
                            aiRuntimeManager = container.aiRuntimeManager
                        )
                    )
                    SettingsScreen(
                        viewModel = settingsViewModel,
                        onNavigateBack = { navController.popBackStack() },
                        onOpenLicenses = {
                            navController.navigate(PixelEdgeRoutes.ROUTE_OPEN_SOURCE_LICENSES)
                        },
                        onOpenTips = {
                            navController.navigate(PixelEdgeRoutes.ROUTE_TIPS)
                        }
                    )
                }

                composable(route = PixelEdgeRoutes.ROUTE_TIPS) {
                    WelcomeWizardScreen(
                        isReplay = true,
                        onComplete = {
                            coroutineScope.launch {
                                container.settingsRepository.setWelcomeSeen(true)
                            }
                            navController.popBackStack()
                        },
                        onNavigateBackFromFirstPage = {
                            navController.popBackStack()
                        }
                    )
                }

                composable(route = PixelEdgeRoutes.ROUTE_OPEN_SOURCE_LICENSES) {
                    OpenSourceLicensesScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
            }
                }
            }
        }
    }
}
