package com.mudlej.mjgallery

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityManager
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.feature.browse.MediaShareDialogs
import com.mudlej.mjgallery.feature.browse.MediaShareViewModel
import com.mudlej.mjgallery.feature.memories.MemoryStoryLaunch
import com.mudlej.mjgallery.feature.memories.MemoryStoryRoute
import com.mudlej.mjgallery.feature.memories.MemoryStoryViewModel
import com.mudlej.mjgallery.media.PreviewLoader
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MemoryStoryActivity : AppCompatActivity() {
    @Inject lateinit var images: PreviewLoader
    private val model: MemoryStoryViewModel by viewModels()
    private val sharing: MediaShareViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) window.colorMode = ActivityInfo.COLOR_MODE_HDR
        if (Build.VERSION.SDK_INT >= 35) window.setDesiredHdrHeadroom(0f)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            show(WindowInsetsCompat.Type.navigationBars())
            hide(WindowInsetsCompat.Type.statusBars())
        }
        if (savedInstanceState == null && getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true) {
            model.startPaused()
        }
        onBackPressedDispatcher.addCallback(this) { model.close() }
        setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                MaterialTheme(colorScheme = darkColorScheme(), typography = MaterialTheme.typography) {
                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                        MemoryStoryRoute(
                            model = model,
                            images = images,
                            onShare = { sharing.review(listOf(it)) },
                            onOpenInViewer = ::openInViewer,
                            onExited = ::exit,
                        )
                        MediaShareDialogs(sharing)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val bounds = windowManager.currentWindowMetrics.bounds
        model.hostStarted(bounds.width(), bounds.height())
    }

    override fun onStop() {
        model.hostStopped(isChangingConfigurations)
        super.onStop()
    }

    private fun openInViewer(item: MediaTile) {
        startActivity(ViewerActivity.intent(this, MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), item)))
    }

    private fun exit() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        fun intent(context: Context, launch: MemoryStoryLaunch): Intent =
            Intent(context, MemoryStoryActivity::class.java).putExtras(launch.toExtras())
    }
}
