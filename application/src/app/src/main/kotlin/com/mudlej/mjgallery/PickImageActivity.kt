package com.mudlej.mjgallery

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.feature.browse.MediaManagementGate
import com.mudlej.mjgallery.feature.browse.MediaManagementViewModel
import com.mudlej.mjgallery.integration.ApplySystemBarAppearance
import com.mudlej.mjgallery.integration.PickImageShell
import com.mudlej.mjgallery.integration.toMjPalette
import com.mudlej.mjgallery.integration.toMjThemeMode
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@AndroidEntryPoint
class PickImageActivity : AppCompatActivity() {
    private val mediaManagement: MediaManagementViewModel by viewModels()
    @Inject lateinit var preferenceStore: PreferenceStore
    @Inject lateinit var previewRenderer: PreviewRenderer
    @Inject lateinit var previewPrefetchLifecycle: PreviewPrefetchLifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setResult(RESULT_CANCELED)
        lifecycleScope.launch {
            val loaded = preferenceStore.state.first { it !is PreferenceLoadState.Loading }
            val initial = (loaded as? PreferenceLoadState.Ready)?.preferences
            if (initial == null) { finish(); return@launch }
            setContent {
                val state by preferenceStore.state.collectAsStateWithLifecycle(PreferenceLoadState.Ready(initial))
                val preferences = (state as? PreferenceLoadState.Ready)?.preferences ?: initial
                MjGalleryTheme(themeMode = preferences.theme.toMjThemeMode(), palette = preferences.palette.toMjPalette()) {
                    ApplySystemBarAppearance(this@PickImageActivity)
                    MediaManagementGate(mediaManagement) {
                        PickImageShell(
                            hiltViewModelFactory = defaultViewModelProviderFactory,
                            preferences = preferences,
                            preferenceStore = preferenceStore,
                            previewRenderer = previewRenderer,
                            previewPrefetchLifecycle = previewPrefetchLifecycle,
                            onPick = { tile ->
                                setResult(RESULT_OK, Intent().setData(editResultUri(tile.key)))
                                finish()
                            },
                            onClose = ::finish,
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        mediaManagement.refresh()
    }
}
