package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import coil.ImageLoader
import coil.ImageLoaderFactory
import kotlinx.coroutines.launch

class PixelEdgeApplication : Application(), ImageLoaderFactory {

    lateinit var container: PixelEdgeContainer
        private set

    override fun onCreate() {
        super.onCreate()
        com.example.core.imaging.StudioLookCatalog.initialize(applicationContext)
        container = PixelEdgeContainer(applicationContext)
        container.appScope.launch {
            container.hardwareProfileInspector.ensureProbed()
            container.mediaRepository.pruneStaleTempFilesOnStartup()
        }
    }

    override fun newImageLoader(): ImageLoader = container.thumbnailImageLoader

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized) {
            container.onTrimMemory(level)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (::container.isInitialized) {
            container.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        }
    }
}
