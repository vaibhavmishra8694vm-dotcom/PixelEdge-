package com.example.ui.navigation

import android.net.Uri

object PixelEdgeRoutes {
    const val ROUTE_HOME = "home"
    const val ROUTE_GALLERY = "gallery"
    const val ROUTE_PIXELEDGE = "pixeledge"
    const val ROUTE_SETTINGS = "settings"
    const val ROUTE_OPEN_SOURCE_LICENSES = "open_source_licenses"
    const val ROUTE_TIPS = "tips"
    const val ARG_PHOTO_URI = "uri"
    const val ROUTE_EDITOR_PATTERN = "editor?$ARG_PHOTO_URI={$ARG_PHOTO_URI}"
    const val ROUTE_EXPORT_VIEWER_PATTERN = "export_viewer?$ARG_PHOTO_URI={$ARG_PHOTO_URI}"

    fun editorRoute(photoUri: String): String =
        "editor?$ARG_PHOTO_URI=${Uri.encode(photoUri)}"

    fun exportViewerRoute(photoUri: String): String =
        "export_viewer?$ARG_PHOTO_URI=${Uri.encode(photoUri)}"
}

/**
 * Pure navigation policy rules kept Android-UI-free for fast unit testing.
 */
object PixelEdgeNavPolicy {
    const val START_ROUTE: String = PixelEdgeRoutes.ROUTE_HOME

    val TOP_LEVEL_ROUTES: Set<String> = setOf(
        PixelEdgeRoutes.ROUTE_HOME,
        PixelEdgeRoutes.ROUTE_GALLERY,
        PixelEdgeRoutes.ROUTE_PIXELEDGE
    )

    fun shouldShowBottomBar(currentRoute: String?): Boolean =
        currentRoute != null && currentRoute in TOP_LEVEL_ROUTES

    fun resolveBackTarget(currentRoute: String?): String? = when (currentRoute) {
        PixelEdgeRoutes.ROUTE_GALLERY,
        PixelEdgeRoutes.ROUTE_PIXELEDGE -> PixelEdgeRoutes.ROUTE_HOME
        else -> null
    }

    fun resolveExternalIntentRoute(rawUri: String): String =
        PixelEdgeRoutes.editorRoute(rawUri)
}
