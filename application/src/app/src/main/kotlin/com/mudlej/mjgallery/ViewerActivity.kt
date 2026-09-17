package com.mudlej.mjgallery

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.feature.viewer.ViewerScreen
import com.mudlej.mjgallery.feature.viewer.ViewerViewModel
import com.mudlej.mjgallery.feature.viewer.ViewerState
import com.mudlej.mjgallery.feature.viewer.ViewerStillState
import com.mudlej.mjgallery.feature.viewer.toViewerBundle
import com.mudlej.mjgallery.feature.viewer.viewerRequest
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.RefreshTrigger
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StillZoomRenderer
import com.mudlej.mjgallery.media.ViewerFrame
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class ViewerActivity : AppCompatActivity() {
    @Inject lateinit var images: PreviewLoader
    @Inject lateinit var stills: StillZoomRenderer
    @Inject lateinit var library: LibraryCoordinator
    private val model: ViewerViewModel by viewModels()
    private var handoff: ViewerFrame? = null
    private var firstDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var presented: Pair<ViewerState, ViewerStillState>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) window.colorMode = ActivityInfo.COLOR_MODE_HDR
        if (Build.VERSION.SDK_INT >= 35) window.setDesiredHdrHeadroom(0f)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        val request = intent.getBundleExtra(EXTRA_REQUEST)?.viewerRequest()
        if (request == null) { finish(); return }
        enableEdgeToEdge()
        chrome(true)
        model.open(request)
        val selected = checkNotNull(model.state.value.request)
        handoff = images.takeOpening(intent.getStringExtra(EXTRA_HANDOFF), selected.item)
        val transferred = handoff
        onBackPressedDispatcher.addCallback(this) { closeViewer(checkNotNull(model.state.value.request)) }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    ViewerScreen(model, images, stills, ::chrome, ::closeViewer, initialFrame = transferred,
                        onPresented = { state, fit -> presented = state to fit })
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val decor = window.decorView
        firstDraw?.let(decor.viewTreeObserver::removeOnPreDrawListener)
        firstDraw = null
        presented = null
        if (model.state.value.request?.item?.key?.kind == MediaKind.IMAGE) {
            firstDraw = ViewTreeObserver.OnPreDrawListener {
                (model.canExpose() && presented == (model.state.value to model.stillState.value)).also { ready ->
                    if (ready) {
                        firstDraw?.let(decor.viewTreeObserver::removeOnPreDrawListener)
                        firstDraw = null
                    }
                }
            }.also(decor.viewTreeObserver::addOnPreDrawListener)
        }
        val bounds = windowManager.currentWindowMetrics.bounds
        model.attach(bounds.width(), bounds.height(), handoff)
        handoff = null
    }

    override fun onStop() { model.detach(); super.onStop() }

    override fun onDestroy() {
        firstDraw?.let(window.decorView.viewTreeObserver::removeOnPreDrawListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        library.requestRefresh(RefreshTrigger.RESUME)
    }

    private fun chrome(visible: Boolean) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            show(WindowInsetsCompat.Type.navigationBars())
            if (visible) show(WindowInsetsCompat.Type.statusBars()) else hide(WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun closeViewer(request: MediaViewingRequest) {
        model.close()
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_REQUEST, request.toViewerBundle()))
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_REQUEST = "com.mudlej.mjgallery.VIEWER_REQUEST"
        private const val EXTRA_HANDOFF = "com.mudlej.mjgallery.VIEWER_FRAME"
        fun intent(context: Context, request: MediaViewingRequest, handoff: String? = null): Intent =
            Intent(context, ViewerActivity::class.java).putExtra(EXTRA_REQUEST, request.toViewerBundle())
                .putExtra(EXTRA_HANDOFF, handoff)
    }
}
