package com.example.ui.navigation

import android.net.Uri

object PixelEdgeRoutes {
    const val ROUTE_GALLERY = "gallery"
    const val ROUTE_SETTINGS = "settings"
    const val ARG_PHOTO_URI = "uri"
    const val ROUTE_EDITOR_PATTERN = "editor?$ARG_PHOTO_URI={$ARG_PHOTO_URI}"

    fun editorRoute(photoUri: String): String =
        "editor?$ARG_PHOTO_URI=${Uri.encode(photoUri)}"
}
