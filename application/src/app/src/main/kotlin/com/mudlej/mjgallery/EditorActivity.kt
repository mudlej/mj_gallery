package com.mudlej.mjgallery

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.feature.editor.EditorRoute
import com.mudlej.mjgallery.feature.editor.EditorViewModel
import com.mudlej.mjgallery.feature.editor.toBundle
import com.mudlej.mjgallery.feature.editor.toEditorBundle
import com.mudlej.mjgallery.feature.editor.toEditorItem
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@AndroidEntryPoint
class EditorActivity : AppCompatActivity() {
    private val model: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val item = intent.getBundleExtra(EXTRA_ITEM)?.toEditorItem()
        if (item == null) { finish(); return }
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        model.open(item)
        lifecycleScope.launch {
            model.state.map { it.busy }.distinctUntilChanged().collect { busy ->
                if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    EditorRoute(model) { result ->
                        if (result == null) setResult(Activity.RESULT_CANCELED)
                        else setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_RESULT, result.toBundle()))
                        finish()
                    }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_ITEM = "com.mudlej.mjgallery.EDITOR_ITEM"
        const val EXTRA_RESULT = "com.mudlej.mjgallery.EDITOR_RESULT"
        fun intent(context: Context, item: MediaTile): Intent =
            Intent(context, EditorActivity::class.java).putExtra(EXTRA_ITEM, item.toEditorBundle())
    }
}
