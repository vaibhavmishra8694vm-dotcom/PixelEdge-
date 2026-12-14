package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.ui.navigation.PixelEdgeApp
import com.example.ui.theme.PixelEdgeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class MainActivity : ComponentActivity() {

    private val incomingExternalUri = MutableStateFlow<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val appContainer = (application as PixelEdgeApplication).container
        if (savedInstanceState == null) {
            extractExternalUri(intent, appContainer)
        }

        setContent {
            PixelEdgeTheme {
                PixelEdgeApp(
                    container = appContainer,
                    incomingExternalUriFlow = incomingExternalUri.asStateFlow(),
                    onConsumeExternalUri = { incomingExternalUri.value = null }
                )
            }
        }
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
            incomingExternalUri.value = uri
        }
    }
}
