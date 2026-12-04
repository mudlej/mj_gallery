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
import androidx.activity.result.contract.ActivityResultContracts
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.MjSnackbarHost
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.feature.editor.editable
import com.mudlej.mjgallery.feature.editor.toEditorResult
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.feature.editor.R as EditorR
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.integration.toMjPalette
import com.mudlej.mjgallery.integration.toMjThemeMode
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.integration.DRAW_GATE_LIMIT_MS
import com.mudlej.mjgallery.integration.HiddenAccess
import com.mudlej.mjgallery.integration.secureForHidden
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.feature.viewer.ViewerScreen
import com.mudlej.mjgallery.feature.viewer.ViewerViewModel
import com.mudlej.mjgallery.feature.viewer.ViewerState
import com.mudlej.mjgallery.feature.viewer.ViewerStillState
import com.mudlej.mjgallery.feature.viewer.toViewerBundle
import com.mudlej.mjgallery.feature.viewer.viewerRequest
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StillZoomRenderer
import com.mudlej.mjgallery.media.ViewerFrame
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class ViewerActivity : AppCompatActivity() {
    private val mediaManagement: com.mudlej.mjgallery.feature.browse.MediaManagementViewModel by viewModels()
    @Inject lateinit var images: PreviewLoader
    @Inject lateinit var stills: StillZoomRenderer
    private val model: ViewerViewModel by viewModels()
    private val sharing: com.mudlej.mjgallery.feature.browse.MediaShareViewModel by viewModels()
    private val details: com.mudlej.mjgallery.feature.browse.MediaDetailsViewModel by viewModels()
    private val mutations: com.mudlej.mjgallery.feature.browse.MediaMutationViewModel by viewModels()
    private val transfers: com.mudlej.mjgallery.feature.browse.MediaTransferViewModel by viewModels()
    @Inject lateinit var previews: com.mudlej.mjgallery.media.PreviewRenderer
    @Inject lateinit var hiddenAccess: HiddenAccess
    @Inject lateinit var shareLock: com.mudlej.mjgallery.library.ShareLockStore
    @Inject lateinit var shareLocking: com.mudlej.mjgallery.integration.ShareLocking
    @Inject lateinit var hideTips: com.mudlej.mjgallery.feature.browse.HideTipRequests
    @Inject lateinit var eligibility: com.mudlej.mjgallery.feature.editor.EditorEligibility
    @Inject lateinit var preferenceStore: PreferenceStore
    private var palette by mutableStateOf(MjPalette.DYNAMIC)
    private var themeMode by mutableStateOf(MjThemeMode.SYSTEM)
    private var chromeVisible = true
    private var handoff: ViewerFrame? = null
    private var firstDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var presented: Pair<ViewerState, ViewerStillState>? = null
    private val snackbar = SnackbarHostState()
    private var editing = false
    private val editor = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { outcome ->
        editing = false
        if (outcome.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val result = outcome.data?.getBundleExtra(EditorActivity.EXTRA_RESULT)?.toEditorResult() ?: return@registerForActivityResult
        val original = model.state.value.request?.item?.key
        val converted = result.key
        if (result.originalRemoved && original != null && converted != null) model.replaced(original, converted)
        val kept = result.mode == EditCommitMode.CONVERT && !result.originalRemoved
        val message = getString(when {
            result.mode == EditCommitMode.SAVE_COPY -> EditorR.string.editor_saved_copy
            kept -> EditorR.string.editor_converted_kept
            else -> EditorR.string.editor_replaced
        })
        lifecycleScope.launch { snackbar.show(message, if (kept) MessageLength.MEDIUM else MessageLength.SHORT) }
    }

    private fun lock(item: MediaTile) {
        lifecycleScope.launch {
            val refused = shareLocking.lock(com.mudlej.mjgallery.domain.media.ShareLock.Items(listOf(item.key)))
            if (refused == null) openLocked() else snackbar.show(getString(refused), MessageLength.MEDIUM)
        }
    }

    private fun edit(item: MediaTile) {
        if (editing) return
        editing = true
        editor.launch(EditorActivity.intent(this, item))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        editing = savedInstanceState?.getBoolean(EDITING) == true
        if (Build.VERSION.SDK_INT >= 34) window.colorMode = ActivityInfo.COLOR_MODE_HDR
        if (Build.VERSION.SDK_INT >= 35) window.setDesiredHdrHeadroom(0f)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        val request = intent.getBundleExtra(EXTRA_REQUEST)?.viewerRequest()
        val locked = request?.collection?.membership == MediaCollectionMembership.Locked
        if (request == null || !hiddenAccess.allows(request.collection) || locked != shareLock.active.value) { finish(); return }
        lifecycleScope.launch { shareLock.active.first { it != locked }; finish() }
        val hidden = request.collection.membership is MediaCollectionMembership.Hidden
        if (hidden) {
            window.secureForHidden()
            lifecycleScope.launch { hiddenAccess.unlocked.first { !it }; finish() }
        }
        enableEdgeToEdge()
        chrome(true)
        model.open(request)
        val selected = checkNotNull(model.state.value.request)
        handoff = images.takeOpening(intent.getStringExtra(EXTRA_HANDOFF), selected.item)
        val transferred = handoff
        onBackPressedDispatcher.addCallback(this) { closeViewer(checkNotNull(model.state.value.request)) }
        lifecycleScope.launch {
            val loaded = preferenceStore.state.first { it !is PreferenceLoadState.Loading }
            if (loaded is PreferenceLoadState.Ready) {
                palette = loaded.preferences.palette.toMjPalette()
                themeMode = loaded.preferences.theme.toMjThemeMode()
            }
        }
        lifecycleScope.launch { model.settings.collect { chrome(chromeVisible) } }
        setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = palette) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    com.mudlej.mjgallery.feature.browse.MediaManagementGate(mediaManagement,
                        contentRegion = { w, h -> com.mudlej.mjgallery.integration.hingeSafeContentRegion(this@ViewerActivity, w, h) }) {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f)) {
                                ViewerScreen(model, images, stills, ::chrome, ::closeViewer, initialFrame = transferred,
                                    onPresented = { state, fit -> presented = state to fit },
                                    onShare = { sharing.review(listOf(it), hiddenAccess.unlocked.takeIf { hidden }) },
                                    onMutation = { action, item -> mutations.review(action, listOf(item)) },
                                    onTransfer = { action, item -> transfers.begin(action, listOf(item)) },
                                    onDetails = details::show,
                                    onEdit = ::edit,
                                    onLock = ::lock,
                                    editable = ::editable,
                                    animatedEditable = eligibility::canEdit)
                                MjSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
                            }
                            com.mudlej.mjgallery.feature.browse.MediaTransferBar(transfers, destination = null)
                        }
                        com.mudlej.mjgallery.feature.browse.MediaShareDialogs(sharing)
                        MjGalleryTheme(themeMode = themeMode, palette = palette) {
                            com.mudlej.mjgallery.feature.browse.MediaDetailsSheet(details)
                        }
                        com.mudlej.mjgallery.feature.browse.MediaMutationDialogs(mutations, previews,
                            onCompleted = model::mutationCompleted)
                        com.mudlej.mjgallery.feature.browse.MediaTransferFeedback(transfers, snackbar = snackbar)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hiddenAccess.hostStarted(taskId)
        mediaManagement.refresh()
        val decor = window.decorView
        openDrawGate()
        presented = null
        if (model.state.value.request?.item?.key?.kind == MediaKind.IMAGE) {
            firstDraw = ViewTreeObserver.OnPreDrawListener {
                (mediaManagement.state.value.required ||
                    model.canExpose() && presented == (model.state.value to model.stillState.value)).also { ready ->
                    if (ready) openDrawGate()
                }
            }.also(decor.viewTreeObserver::addOnPreDrawListener)
            decor.postDelayed(drawGateLimit, DRAW_GATE_LIMIT_MS)
        }
        val bounds = windowManager.currentWindowMetrics.bounds
        model.attach(bounds.width(), bounds.height(), handoff)
        handoff = null
    }

    override fun onStop() {
        model.detach(isChangingConfigurations)
        hiddenAccess.hostStopped(taskId, isChangingConfigurations)
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) model.trimMemory()
    }

    override fun onDestroy() {
        openDrawGate()
        super.onDestroy()
    }

    private val drawGateLimit = Runnable { if (firstDraw != null) { openDrawGate(); window.decorView.invalidate() } }

    private fun openDrawGate() {
        val decor = window.decorView
        decor.removeCallbacks(drawGateLimit)
        firstDraw?.let(decor.viewTreeObserver::removeOnPreDrawListener)
        firstDraw = null
    }

    private fun chrome(visible: Boolean) {
        chromeVisible = visible
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            show(WindowInsetsCompat.Type.navigationBars())
            if (model.settings.value.statusBarVisible(visible)) show(WindowInsetsCompat.Type.statusBars())
            else hide(WindowInsetsCompat.Type.statusBars())
        }
    }

    private fun closeViewer(request: MediaViewingRequest) {
        model.close()
        if (model.closedByHide) hideTips.request()
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_REQUEST, request.toViewerBundle()))
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(EDITING, editing)
    }

    companion object {
        private const val EDITING = "com.mudlej.mjgallery.VIEWER_EDITING"
        const val EXTRA_REQUEST = "com.mudlej.mjgallery.VIEWER_REQUEST"
        private const val EXTRA_HANDOFF = "com.mudlej.mjgallery.VIEWER_FRAME"
        fun intent(context: Context, request: MediaViewingRequest, handoff: String? = null): Intent =
            Intent(context, ViewerActivity::class.java).putExtra(EXTRA_REQUEST, request.toViewerBundle())
                .putExtra(EXTRA_HANDOFF, handoff)
    }
}
