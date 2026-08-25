package com.mudlej.mjgallery

import android.app.Application
import com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorder
import com.mudlej.mjgallery.di.ApplicationScope
import dagger.hilt.android.HiltAndroidApp
import com.mudlej.mjgallery.library.LibraryCoordinator
import javax.inject.Inject

import kotlinx.coroutines.CoroutineScope
@HiltAndroidApp
class MjGalleryApplication : Application() {
    @Inject
    lateinit var localDiagnosticRecorder: LocalDiagnosticRecorder

    @Inject
    lateinit var libraryCoordinator: LibraryCoordinator

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        libraryCoordinator.start(applicationScope)
    }
}
