package com.mudlej.mjgallery

import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.view.KeyEvent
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
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class PickImageActivity : AppCompatActivity() {
    private val mediaManagement: MediaManagementViewModel by viewModels()
    @Inject lateinit var preferenceStore: PreferenceStore
    @Inject lateinit var previewRenderer: PreviewRenderer
    @Inject lateinit var previewPrefetchLifecycle: PreviewPrefetchLifecycle
    @Inject lateinit var shareLock: com.mudlej.mjgallery.library.ShareLockStore

    private var chosen by mutableStateOf<List<MediaKey>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setResult(RESULT_CANCELED)
        if (closedForShareLock(shareLock)) return
        chosen = savedInstanceState?.getStringArrayList(CHOSEN).orEmpty().mapNotNull { MediaKeyCodec().decode(Base64.decode(it, Base64.NO_WRAP)).getOrNull() }
        lifecycleScope.launch {
            val type = intent.type ?: withContext(Dispatchers.IO) { runCatching { intent.resolveType(contentResolver) }.getOrNull() }
            val request = PickRequest.of(intent.action, type, intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
                intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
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
                                chosen = if (tile.key in chosen) chosen - tile.key else chosen + tile.key
                            },
                            onPick = { tile -> deliver(request, listOf(tile.key)) },
                            onDone = { deliver(request, chosen) },
                            onClose = ::finish,
                        )
                    }
                }
            }
        }
    }

    private fun deliver(request: PickRequest, keys: List<MediaKey>) {
        if (keys.isEmpty()) return
        val uris = keys.map(::editResultUri)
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(CHOSEN, ArrayList(chosen.map { Base64.encodeToString(MediaKeyCodec().encode(it), Base64.NO_WRAP) }))
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        dispatchEscapeAsBack(event) || super.dispatchKeyEvent(event)

    override fun onStart() {
        super.onStart()
        mediaManagement.refresh()
    }

    private companion object {
        const val CHOSEN = "pick.chosen"
    }
}
