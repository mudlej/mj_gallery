package com.mudlej.mjgallery

import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaTile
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
    @Inject lateinit var shareLock: com.mudlej.mjgallery.library.ShareLockStore

    private var chosen by mutableStateOf<List<MediaTile>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setResult(RESULT_CANCELED)
        if (closedForShareLock(shareLock)) return
        val request = PickRequest.of(intent.action, intent.type, intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
            intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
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
                            request = request,
                            chosen = chosen,
                            onToggle = { tile ->
                                chosen = if (chosen.any { it.key == tile.key }) chosen.filter { it.key != tile.key } else chosen + tile
                            },
                            onPick = { tile -> deliver(request, listOf(tile)) },
                            onDone = { deliver(request, chosen) },
                            onClose = ::finish,
                        )
                    }
                }
            }
        }
    }

    private fun deliver(request: PickRequest, tiles: List<MediaTile>) {
        if (tiles.isEmpty()) return
        val uris = tiles.map { editResultUri(it.key) }
        if (!request.external) {
            setResult(RESULT_OK, Intent().setData(uris.first()))
        } else {
            val result = Intent().setData(uris.first()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (uris.size > 1 || request.multiple) {
                val clip = ClipData.newRawUri(null, uris.first())
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                result.clipData = clip
            }
            setResult(RESULT_OK, result)
        }
        finish()
    }

    override fun onStart() {
        super.onStart()
        mediaManagement.refresh()
    }
}
