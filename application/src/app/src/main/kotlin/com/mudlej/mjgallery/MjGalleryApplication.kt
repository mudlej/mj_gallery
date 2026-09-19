package com.mudlej.mjgallery

import android.app.Application
import com.mudlej.mjgallery.diagnostics.DiagnosticCapability
import com.mudlej.mjgallery.di.ApplicationScope
import dagger.hilt.android.HiltAndroidApp
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.MediaPermissionGateway
import com.mudlej.mjgallery.media.PreviewCacheController
import javax.inject.Inject

import kotlinx.coroutines.CoroutineScope
@HiltAndroidApp
class MjGalleryApplication : Application() {
    @Inject
    lateinit var diagnostics: DiagnosticCapability

    @Inject
    lateinit var libraryCoordinator: LibraryCoordinator

    @Inject
    lateinit var mediaPermissions: MediaPermissionGateway

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject
    lateinit var previewCacheController: PreviewCacheController

    override fun onCreate() {
        super.onCreate()
        libraryCoordinator.start(applicationScope)
        registerActivityLifecycleCallbacks(
            LibraryForegroundRefresh(mediaPermissions, libraryCoordinator::requestRefresh),
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        previewCacheController.onTrimMemory(level)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        previewCacheController.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }
}
