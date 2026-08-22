package com.mudlej.mjgallery

import android.app.Application
import com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorder
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class MjGalleryApplication : Application() {
    @Inject
    lateinit var localDiagnosticRecorder: LocalDiagnosticRecorder
}
