package com.mudlej.mjgallery

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.di.ApplicationScope
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.feature.editor.AnimatedEditorRoute
import com.mudlej.mjgallery.feature.editor.AnimatedEditorViewModel
import com.mudlej.mjgallery.feature.editor.EditorEligibility
import com.mudlej.mjgallery.feature.editor.EditorResult
import com.mudlej.mjgallery.feature.editor.EditorRoute
import com.mudlej.mjgallery.feature.editor.EditorViewModel
import com.mudlej.mjgallery.feature.editor.LocalPicturePicker
import com.mudlej.mjgallery.feature.editor.PicturePicker
import com.mudlej.mjgallery.feature.editor.VideoEditorRoute
import com.mudlej.mjgallery.feature.editor.VideoEditorViewModel
import com.mudlej.mjgallery.integration.toMjPalette
import com.mudlej.mjgallery.media.edit.EditInbox
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.feature.editor.toBundle
import com.mudlej.mjgallery.feature.editor.toEditorBundle
import com.mudlej.mjgallery.feature.editor.toEditorItem
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@AndroidEntryPoint
class EditorActivity : AppCompatActivity() {
    private val photo: EditorViewModel by viewModels()
    private val video: VideoEditorViewModel by viewModels()
    private val animated: AnimatedEditorViewModel by viewModels()
    @Inject lateinit var eligibility: EditorEligibility
    @Inject lateinit var inbox: EditInbox
    @Inject lateinit var preferences: PreferenceStore
    @Inject lateinit var appearance: AppAppearance
    @Inject lateinit var shareLock: com.mudlej.mjgallery.library.ShareLockStore
    @Inject @field:ApplicationScope lateinit var applicationScope: CoroutineScope
    private var palette by mutableStateOf(MjPalette.DYNAMIC)
    private var subject: EditSubject? = null
    private val pickPicture = registerForActivityResult(PickImage()) { uri -> uri?.let(photo::addPicture) }
    private val picturePicker = PicturePicker { pickPicture.launch(Unit) }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        dispatchEscapeAsBack(event) || super.dispatchKeyEvent(event)

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) subject?.let(::discardImported)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val item = intent.getBundleExtra(EXTRA_ITEM)?.toEditorItem().also { subject = it }
        if (closedForShareLock(shareLock)) return
        if (item == null) { finish(); return }
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        lifecycleScope.launch {
            inbox.touch(item)
            inbox.sweep(keep = item)
        }
        lifecycleScope.launch {
            val isAnimated = item.kind == MediaKind.IMAGE && eligibility.animatedEditor(item)
            show(item, isAnimated)
        }
    }

    private fun show(item: EditSubject, isAnimated: Boolean) {
        val isVideo = item.kind == MediaKind.VIDEO
        when {
            isVideo -> video.open(item)
            isAnimated -> animated.open(item)
            else -> photo.open(item)
        }
        val busy = when {
            isVideo -> video.state.map { it.busy }
            isAnimated -> animated.state.map { it.busy }
            else -> photo.state.map { it.busy }
        }
        lifecycleScope.launch {
            busy.distinctUntilChanged().collect { busy ->
                if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        appearance.latest?.let { palette = it.palette.toMjPalette() }
        lifecycleScope.launch {
            val loaded = preferences.state.first { it !is PreferenceLoadState.Loading }
            if (loaded is PreferenceLoadState.Ready) palette = loaded.preferences.palette.toMjPalette()
        }
        setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = palette) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                    LocalPicturePicker provides picturePicker) {
                    val close: (EditorResult?) -> Unit = { result ->
                        if (result == null) setResult(Activity.RESULT_CANCELED)
                        else setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_RESULT, result.toBundle()))
                        finish()
                    }
                    when {
                        isVideo -> VideoEditorRoute(video, close)
                        isAnimated -> AnimatedEditorRoute(animated, close)
                        else -> EditorRoute(photo, close)
                    }
                }
            }
        }
    }

    private fun discardImported(item: EditSubject) {
        val slot = (item as? EditSubject.Imported)?.let(inbox::slotOf) ?: return
        applicationScope.launch { inbox.discard(slot) }
    }

    companion object {
        private const val EXTRA_ITEM = "com.mudlej.mjgallery.EDITOR_ITEM"
        const val EXTRA_RESULT = "com.mudlej.mjgallery.EDITOR_RESULT"
        fun intent(context: Context, item: MediaTile): Intent = intent(context, EditSubject.Library(item))

        fun intent(context: Context, subject: EditSubject): Intent =
            Intent(context, EditorActivity::class.java).putExtra(EXTRA_ITEM, subject.toEditorBundle())
    }
}
