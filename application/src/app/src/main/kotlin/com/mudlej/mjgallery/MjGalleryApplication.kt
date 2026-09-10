package com.mudlej.mjgallery

import android.app.Application
import com.mudlej.mjgallery.diagnostics.DiagnosticCapability
import com.mudlej.mjgallery.di.ApplicationScope
import dagger.hilt.android.HiltAndroidApp
import com.mudlej.mjgallery.library.LibraryCoordinator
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
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject
    lateinit var previewCacheController: PreviewCacheController

    override fun onCreate() {
        super.onCreate()
        libraryCoordinator.start(applicationScope)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        previewCacheController.onTrimMemory(level)
    }
}
