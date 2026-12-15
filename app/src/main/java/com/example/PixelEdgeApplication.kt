package com.example

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import kotlinx.coroutines.launch

class PixelEdgeApplication : Application(), ImageLoaderFactory {

    lateinit var container: PixelEdgeContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = PixelEdgeContainer(applicationContext)
        container.appScope.launch {
            container.hardwareProfileInspector.ensureProbed()
        }
    }

    override fun newImageLoader(): ImageLoader = container.thumbnailImageLoader
}
