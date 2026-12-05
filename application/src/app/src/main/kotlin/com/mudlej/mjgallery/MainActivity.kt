package com.mudlej.mjgallery

import android.os.Bundle
import android.text.BidiFormatter
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.diagnostics.ProcessSummaryController
import com.mudlej.mjgallery.integration.AppShell
import com.mudlej.mjgallery.integration.HiddenAccess
import com.mudlej.mjgallery.integration.secureForHidden
import com.mudlej.mjgallery.integration.ApplySystemBarAppearance
import com.mudlej.mjgallery.integration.hingeSafeContentRegion
import com.mudlej.mjgallery.integration.rememberFoldingFeature
import com.mudlej.mjgallery.feature.browse.StartupBrowsePreviewWarmup
import com.mudlej.mjgallery.feature.browse.MediaManagementGate
import com.mudlej.mjgallery.feature.browse.MediaManagementViewModel
import com.mudlej.mjgallery.integration.toMjThemeMode
import com.mudlej.mjgallery.integration.toMjPalette
import com.mudlej.mjgallery.library.StartupPreviewWarmupReader
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewPerformanceCounters
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.preferences.AppLocaleAdapter
import com.mudlej.mjgallery.preferences.LastViewedMediaStore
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
    private val mediaManagement: MediaManagementViewModel by viewModels()
    @Inject lateinit var preferenceStore: PreferenceStore
    @Inject lateinit var lastViewed: LastViewedMediaStore
    @Inject lateinit var appLocaleAdapter: AppLocaleAdapter
    @Inject lateinit var processSummaryController: ProcessSummaryController
    @Inject lateinit var previewRenderer: PreviewRenderer
    @Inject lateinit var previewPrefetchLifecycle: PreviewPrefetchLifecycle
    @Inject lateinit var previewPerformanceCounters: PreviewPerformanceCounters
    @Inject lateinit var libraryCoordinator: LibraryCoordinator
    @Inject lateinit var warmupReader: StartupPreviewWarmupReader
    @Inject lateinit var hiddenAccess: HiddenAccess
    @Inject lateinit var shareLock: com.mudlej.mjgallery.library.ShareLockStore
    @Inject lateinit var shareLocking: com.mudlej.mjgallery.integration.ShareLocking
    private var sessionRestored = false
    private var shellShown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (closedForShareLock(shareLock)) return
        sessionRestored = savedInstanceState?.getBoolean(SHELL_SHOWN) == true
        if (BuildConfig.BUILD_TYPE == "benchmark") {
            previewPerformanceCounters.setEnabled(true)
        }
        enableEdgeToEdge()
        if (hiddenAccess.unlocked.value) window.secureForHidden()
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(SHELL_SHOWN, sessionRestored || shellShown)
    }

    override fun onStart() {
        super.onStart()
        hiddenAccess.hostStarted(taskId)
        mediaManagement.refresh()
    }

    override fun onStop() {
        hiddenAccess.hostStopped(taskId, isChangingConfigurations)
        super.onStop()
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
        shellShown = true
        setContent {
            val loaded by preferenceStore.state.collectAsStateWithLifecycle(PreferenceLoadState.Ready(initial))
            var preferences by remember { mutableStateOf(initial) }
            LaunchedEffect(loaded) {
                (loaded as? PreferenceLoadState.Ready)?.let { preferences = it.preferences }
            }
            val foldingFeature = rememberFoldingFeature(this)
            MjGalleryTheme(themeMode = preferences.theme.toMjThemeMode(), palette = preferences.palette.toMjPalette()) {
                ApplySystemBarAppearance(this)
                MediaManagementGate(mediaManagement, contentRegion = { w, h -> hingeSafeContentRegion(this@MainActivity, w, h) }) {
                    val library by libraryCoordinator.state.collectAsStateWithLifecycle()
                    AppShell(
                        activity = this@MainActivity,
                        hiltViewModelFactory = defaultViewModelProviderFactory,
                        initialPreferences = initial,
                        freshLaunch = !sessionRestored,
                        preferences = preferences,
                        preferenceLoadState = loaded,
                        preferenceStore = preferenceStore,
                        lastViewed = lastViewed,
                        processSummaryController = processSummaryController,
                        libraryCoordinator = libraryCoordinator,
                        previewRenderer = previewRenderer,
                        previewPrefetchLifecycle = previewPrefetchLifecycle,
                        hiddenAccess = hiddenAccess,
                        shareLocking = shareLocking,
                        foldingFeature = foldingFeature,
                        startupWarmup = { preferences, rootWidthPx, rootHeightPx ->
                            StartupBrowsePreviewWarmup(library, preferences, rootWidthPx, rootHeightPx, warmupReader, previewPrefetchLifecycle)
                        },
                    )
                }
            }
        }
    }

    private fun showPreferenceFailure(failure: PreferenceLoadState.Failed) {
        val message = getString(
            R.string.mj_preference_load_failed,
            BidiFormatter.getInstance().unicodeWrap(failure.failure.diagnosticId.value),
        )
        setContent {
            MjGalleryTheme {
                ApplySystemBarAppearance(this)
                MjErrorState(message = message, onRetry = ::launchLocaleGate)
            }
        }
    }

    private fun showPreferenceUpdateFailure() {
        setContent {
            MjGalleryTheme {
                ApplySystemBarAppearance(this)
                MjErrorState(message = getString(R.string.mj_preference_update_failed), onRetry = ::launchLocaleGate)
            }
        }
    }

    private companion object {
        const val SHELL_SHOWN = "mj.shell.shown"
    }
}
