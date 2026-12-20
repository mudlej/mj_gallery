package com.mudlej.mjgallery

import android.app.Application
import com.mudlej.mjgallery.diagnostics.DiagnosticCapability
import com.mudlej.mjgallery.di.ApplicationScope
import dagger.hilt.android.HiltAndroidApp
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.MediaPermissionGateway
import com.mudlej.mjgallery.media.PreviewCacheController
import com.mudlej.mjgallery.media.edit.sweepEditStaging
import javax.inject.Inject

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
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

    @Inject lateinit var captureDates: com.mudlej.mjgallery.library.CaptureDateResolver
    @Inject lateinit var nameSortKeys: com.mudlej.mjgallery.library.NameSortKeyFill
    @Inject lateinit var libraryObservation: com.mudlej.mjgallery.library.LibraryObservation
    @Inject lateinit var mutations: com.mudlej.mjgallery.library.MutationCoordinator
    @Inject lateinit var transfers: com.mudlej.mjgallery.library.MediaTransferCoordinator
    @Inject lateinit var editCommits: com.mudlej.mjgallery.library.EditCommitCoordinator
    @Inject lateinit var editKeepAlive: com.mudlej.mjgallery.media.edit.EditKeepAlive
    @Inject lateinit var privateShare: com.mudlej.mjgallery.media.privacy.PrivateShareExporter
    @Inject lateinit var appearance: AppAppearance

    override fun onCreate() {
        super.onCreate()
        libraryObservation.start(applicationScope)
        libraryCoordinator.start(applicationScope)
        captureDates.start(applicationScope)
        nameSortKeys.start(applicationScope)
        mutations.start(applicationScope)
        transfers.start(applicationScope)
        editCommits.start(applicationScope)
        applicationScope.launch {
            var hold: AutoCloseable? = null
            editCommits.working().distinctUntilChanged().collect { working ->
                if (working && hold == null) hold = editKeepAlive.acquire()
                if (!working) {
                    hold?.close()
                    hold = null
                }
            }
        }
        applicationScope.launch { privateShare.cleanup() }
        applicationScope.launch(Dispatchers.IO) { sweepEditStaging(noBackupFilesDir) }
        appearance.start(applicationScope)
        registerActivityLifecycleCallbacks(appearance)
        registerActivityLifecycleCallbacks(TransferForeground(transfers))
        registerActivityLifecycleCallbacks(
            LibraryForegroundRefresh(mediaPermissions) { trigger ->
                libraryCoordinator.requestRefresh(trigger)
                if (trigger == com.mudlej.mjgallery.library.RefreshTrigger.RESUME) {
                    captureDates.applyNow()
                    applicationScope.launch { privateShare.cleanup() }
                }
            },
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
