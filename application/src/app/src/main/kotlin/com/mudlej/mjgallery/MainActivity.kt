package com.mudlej.mjgallery

import android.os.Bundle
import android.text.BidiFormatter
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.diagnostics.ProcessSummaryController
import com.mudlej.mjgallery.integration.AppShell
import com.mudlej.mjgallery.feature.browse.StartupBrowsePreviewWarmup
import com.mudlej.mjgallery.library.AlbumReader
import com.mudlej.mjgallery.library.FolderReader
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewPerformanceCounters
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.preferences.AppLocaleAdapter
import com.mudlej.mjgallery.preferences.LocaleStartupResult
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.reconcileLocaleAtStartup
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    @Inject lateinit var preferenceStore: PreferenceStore
    @Inject lateinit var appLocaleAdapter: AppLocaleAdapter
    @Inject lateinit var processSummaryController: ProcessSummaryController
    @Inject lateinit var previewRenderer: PreviewRenderer
    @Inject lateinit var previewPrefetchLifecycle: PreviewPrefetchLifecycle
    @Inject lateinit var previewPerformanceCounters: PreviewPerformanceCounters
    @Inject lateinit var libraryCoordinator: LibraryCoordinator
    @Inject lateinit var albumReader: AlbumReader
    @Inject lateinit var folderReader: FolderReader


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.BUILD_TYPE == "benchmark") {
            previewPerformanceCounters.setEnabled(true)
        }
        enableEdgeToEdge()
        launchLocaleGate()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (
            event.keyCode == KeyEvent.KEYCODE_ESCAPE &&
            event.action == KeyEvent.ACTION_UP &&
            event.repeatCount == 0 &&
            !event.isCanceled &&
            onBackPressedDispatcher.hasEnabledCallbacks()
        ) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun launchLocaleGate() {
        lifecycleScope.launch {
            when (val loaded = preferenceStore.state.first { it !is PreferenceLoadState.Loading }) {
                is PreferenceLoadState.Failed -> showPreferenceFailure(loaded)
                PreferenceLoadState.Loading -> Unit
                is PreferenceLoadState.Ready -> exposeShellAfterLocaleReconciliation(loaded)
            }
        }
    }

    private suspend fun exposeShellAfterLocaleReconciliation(loaded: PreferenceLoadState.Ready) {
        val initial = when (
            val reconciled = reconcileLocaleAtStartup(
                stored = loaded.preferences,
                store = preferenceStore,
                adapter = appLocaleAdapter,
            )
        ) {
            is LocaleStartupResult.Ready -> reconciled.preferences
            LocaleStartupResult.RecreationRequested -> return
            is LocaleStartupResult.Failed -> {
                showPreferenceUpdateFailure()
                return
            }
        }
        setContent {
            val library by libraryCoordinator.state.collectAsStateWithLifecycle()
            val loadedPreferences by preferenceStore.state.collectAsStateWithLifecycle(PreferenceLoadState.Ready(initial))
            val currentPreferences = (loadedPreferences as? PreferenceLoadState.Ready)?.preferences ?: initial
            StartupBrowsePreviewWarmup(library, currentPreferences.selectedRoot,
                currentPreferences.secondaryRoutes.isEmpty(), albumReader, folderReader, previewPrefetchLifecycle)
            AppShell(
                activity = this,
                hiltViewModelFactory = defaultViewModelProviderFactory,
                initialPreferences = initial,
                preferenceStore = preferenceStore,
                processSummaryController = processSummaryController,
                libraryCoordinator = libraryCoordinator,
                previewRenderer = previewRenderer,
                previewPrefetchLifecycle = previewPrefetchLifecycle,
            )
        }
    }

    private fun showPreferenceFailure(failure: PreferenceLoadState.Failed) {
        val message = getString(
            R.string.mj_preference_load_failed,
            BidiFormatter.getInstance().unicodeWrap(failure.failure.diagnosticId.value),
        )
        setContent {
            MjGalleryTheme {
                MjErrorState(message = message, onRetry = ::launchLocaleGate)
            }
        }
    }

    private fun showPreferenceUpdateFailure() {
        setContent {
            MjGalleryTheme {
                MjErrorState(message = getString(R.string.mj_preference_update_failed), onRetry = ::launchLocaleGate)
            }
        }
    }

}
