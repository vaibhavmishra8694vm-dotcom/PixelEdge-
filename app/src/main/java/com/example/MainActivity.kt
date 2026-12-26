package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.common.AppLocaleManager
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.ui.navigation.PixelEdgeApp
import com.example.ui.theme.PixelEdgeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class MainActivity : ComponentActivity() {

    private val incomingExternalUri = MutableStateFlow<Uri?>(null)
    private val launchedWithExternalPhoto = MutableStateFlow(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && resources.configuration.isScreenWideColorGamut) {
            window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
        }

        val appContainer = (application as PixelEdgeApplication).container
        if (savedInstanceState != null) {
            launchedWithExternalPhoto.value = savedInstanceState.getBoolean(KEY_LAUNCHED_EXTERNAL_PHOTO, false)
        } else {
            extractExternalUri(intent, appContainer)
        }

        setContent {
            val settings by appContainer.settingsRepository.settings
                .collectAsStateWithLifecycle(initialValue = AppSettings())
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (settings.themeMode) {
                AppThemeMode.SYSTEM -> systemDark
                AppThemeMode.LIGHT -> false
                AppThemeMode.DARK -> true
            }

            PixelEdgeTheme(darkTheme = darkTheme) {
                PixelEdgeApp(
                    container = appContainer,
                    incomingExternalUriFlow = incomingExternalUri.asStateFlow(),
                    launchedWithExternalPhotoFlow = launchedWithExternalPhoto.asStateFlow(),
                    onConsumeExternalUri = { incomingExternalUri.value = null }
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_LAUNCHED_EXTERNAL_PHOTO, launchedWithExternalPhoto.value)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val appContainer = (application as PixelEdgeApplication).container
        extractExternalUri(intent, appContainer)
    }

    private fun extractExternalUri(intent: Intent?, container: PixelEdgeContainer) {
        val uri = container.safDocumentHelper.extractExternalImageUri(intent)
        if (uri != null) {
            launchedWithExternalPhoto.value = true
            incomingExternalUri.value = uri
        }
    }

    companion object {
        private const val KEY_LAUNCHED_EXTERNAL_PHOTO = "launched_with_external_photo"
    }
}
