package com.mudlej.mjgallery

import android.os.Build
import android.os.Bundle
import android.text.BidiFormatter
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.lifecycleScope
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorder
import com.mudlej.mjgallery.diagnostics.LocalProcessSummaryController
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticStore
import com.mudlej.mjgallery.domain.preferences.AppLocale
import com.mudlej.mjgallery.domain.preferences.AppPreferences
import com.mudlej.mjgallery.domain.preferences.PreferenceLoadState
import com.mudlej.mjgallery.domain.preferences.PreferenceStore
import com.mudlej.mjgallery.integration.AppShell
import com.mudlej.mjgallery.integration.TimelineViewModel
import com.mudlej.mjgallery.integration.PackagedLicenseInventory
import com.mudlej.mjgallery.integration.ShellEscapeHandler
import com.mudlej.mjgallery.integration.ShellEscapeHost
import com.mudlej.mjgallery.media.PreviewRenderer
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : AppCompatActivity(), ShellEscapeHost {
    @Inject lateinit var preferenceStore: PreferenceStore
    @Inject lateinit var diagnosticStore: DiagnosticStore
    @Inject lateinit var diagnosticRecorder: LocalDiagnosticRecorder
    @Inject lateinit var licenseInventory: PackagedLicenseInventory
    @Inject lateinit var processSummaryController: LocalProcessSummaryController
    @Inject lateinit var previewRenderer: PreviewRenderer

    private val timelineViewModel: TimelineViewModel by viewModels()

    override var shellEscapeHandler: ShellEscapeHandler? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        launchLocaleGate()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (
            event.keyCode == KeyEvent.KEYCODE_ESCAPE &&
            event.action == KeyEvent.ACTION_UP &&
            event.repeatCount == 0 &&
            !event.isCanceled &&
            shellEscapeHandler?.onEscape() == true
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun launchLocaleGate() {
        lifecycleScope.launch {
            when (val loaded = preferenceStore.state.first { it !is PreferenceLoadState.Loading }) {
                is PreferenceLoadState.Failed -> showPreferenceFailure(loaded)
                PreferenceLoadState.Loading -> Unit
                is PreferenceLoadState.Ready -> exposeShellAfterLocaleReconciliation(loaded.preferences)
            }
        }
    }

    private suspend fun exposeShellAfterLocaleReconciliation(stored: AppPreferences) {
        val currentLocale = AppCompatDelegate.getApplicationLocales().toDomainLocale()
        val initial = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (currentLocale != stored.locale) {
                when (preferenceStore.updateLocale(currentLocale)) {
                    is arrow.core.Either.Right -> stored.copy(locale = currentLocale)
                    is arrow.core.Either.Left -> {
                        showPreferenceUpdateFailure()
                        return
                    }
                }
            } else {
                stored
            }
        } else {
            if (currentLocale != stored.locale) {
                AppCompatDelegate.setApplicationLocales(stored.locale.toLocaleList())
                return
            }
            stored
        }
        setContent {
            AppShell(
                activity = this,
                initialPreferences = initial,
                preferenceStore = preferenceStore,
                diagnosticStore = diagnosticStore,
                diagnosticRecorder = diagnosticRecorder,
                licenseInventory = licenseInventory,
                processSummaryController = processSummaryController,
                timelineViewModel = timelineViewModel,
                previewRenderer = previewRenderer,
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

private fun LocaleListCompat.toDomainLocale(): AppLocale {
    if (isEmpty) return AppLocale.SYSTEM
    return when (get(0)?.language) {
        "ar" -> AppLocale.ARABIC
        "en" -> AppLocale.ENGLISH
        else -> AppLocale.SYSTEM
    }
}

private fun AppLocale.toLocaleList(): LocaleListCompat = LocaleListCompat.forLanguageTags(
    when (this) {
        AppLocale.SYSTEM -> ""
        AppLocale.ENGLISH -> "en"
        AppLocale.ARABIC -> "ar"
    },
)
