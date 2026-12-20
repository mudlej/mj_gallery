package com.mudlej.mjgallery

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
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
import com.mudlej.mjgallery.integration.toMjPalette
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StoryZoomRenderer
import com.mudlej.mjgallery.preferences.AppToggle
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MemoryStoryActivity : AppCompatActivity() {
    @Inject lateinit var images: PreviewLoader
    @Inject lateinit var zoom: StoryZoomRenderer
    @Inject lateinit var preferences: PreferenceStore
    @Inject lateinit var appearance: AppAppearance
    @Inject lateinit var shareLock: com.mudlej.mjgallery.library.ShareLockStore
    private val model: MemoryStoryViewModel by viewModels()
    private val sharing: MediaShareViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (closedForShareLock(shareLock)) return
        if (Build.VERSION.SDK_INT >= 34) window.colorMode = ActivityInfo.COLOR_MODE_HDR
        if (Build.VERSION.SDK_INT >= 35) window.setDesiredHdrHeadroom(0f)
        val switchedDay = savedInstanceState == null && model.state.value.plainDay
        @Suppress("DEPRECATION")
        if (switchedDay) overridePendingTransition(R.anim.mj_story_day_enter, R.anim.mj_story_day_hold) else overridePendingTransition(0, 0)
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
        lifecycleScope.launch {
            val stored = preferences.state.mapNotNull { (it as? PreferenceLoadState.Ready)?.preferences }.first()
            model.settings(stored.memoryPhotoTime.seconds, stored.isOn(AppToggle.MEMORY_VIDEOS_MUTED))
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.dayLaunch.filterNotNull().collect { launch ->
                    model.dayLaunched()
                    switchDay(launch)
                }
            }
        }
        if (switchedDay) holdFirstDrawUntilShown()
        setContent {
            val palette by remember {
                preferences.state.mapNotNull { (it as? PreferenceLoadState.Ready)?.preferences?.palette?.toMjPalette() }
            }.collectAsStateWithLifecycle(appearance.latest?.palette?.toMjPalette() ?: MjPalette.DYNAMIC)
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = palette) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    MemoryStoryRoute(
                        model = model,
                        images = images,
                        zoom = zoom,
                        onShare = { sharing.review(listOf(it)) },
                        onOpenInViewer = ::openInViewer,
                        onExited = ::exit,
                    )
                    MediaShareDialogs(sharing)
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
        startActivity(ViewerActivity.intent(this, MediaViewingRequest(MediaCollection(memoryStoryMembership(model.state.value.favorites)), item)))
    }

    private fun exit() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun switchDay(launch: MemoryStoryLaunch) {
        startActivity(intent(this, launch).addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT))
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.mj_story_day_enter, R.anim.mj_story_day_hold)
    }

    private fun holdFirstDrawUntilShown() {
        val content = findViewById<View>(android.R.id.content)
        val since = SystemClock.uptimeMillis()
        var readyFrames = 0
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val shown = model.state.value.let { it.frame != null || it.unavailable || it.closed }
                if (shown) readyFrames++
                val ready = readyFrames > 1 || SystemClock.uptimeMillis() - since > FIRST_DRAW_LIMIT_MILLIS
                if (ready) content.viewTreeObserver.removeOnPreDrawListener(this)
                return ready
            }
        })
    }

    companion object {
        private const val FIRST_DRAW_LIMIT_MILLIS = 300L

        fun intent(context: Context, launch: MemoryStoryLaunch): Intent =
            Intent(context, MemoryStoryActivity::class.java).putExtras(launch.toExtras())
    }
}

internal fun memoryStoryMembership(favorites: Boolean): MediaCollectionMembership =
    if (favorites) MediaCollectionMembership.Favorites else MediaCollectionMembership.Timeline
