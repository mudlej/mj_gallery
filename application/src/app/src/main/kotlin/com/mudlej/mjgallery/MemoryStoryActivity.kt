package com.mudlej.mjgallery

import android.app.Activity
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjSnackbarHost
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.feature.browse.MediaDetailsSheet
import com.mudlej.mjgallery.feature.browse.MediaDetailsViewModel
import com.mudlej.mjgallery.feature.browse.MediaFavoriteFeedback
import com.mudlej.mjgallery.feature.browse.MediaFavoriteViewModel
import com.mudlej.mjgallery.feature.browse.MediaHideFeedback
import com.mudlej.mjgallery.feature.browse.MediaHideViewModel
import com.mudlej.mjgallery.feature.browse.MediaManagementGate
import com.mudlej.mjgallery.feature.browse.MediaManagementViewModel
import com.mudlej.mjgallery.feature.browse.MediaMutationDialogs
import com.mudlej.mjgallery.feature.browse.MediaMutationViewModel
import com.mudlej.mjgallery.feature.browse.MediaShareDialogs
import com.mudlej.mjgallery.feature.browse.MediaShareViewModel
import com.mudlej.mjgallery.feature.browse.PinGuardDialog
import com.mudlej.mjgallery.feature.browse.PinGuardViewModel
import com.mudlej.mjgallery.feature.browse.PinRemoval
import com.mudlej.mjgallery.feature.browse.UnpinAfterTrash
import com.mudlej.mjgallery.feature.browse.mediaFlowsBusy
import com.mudlej.mjgallery.feature.memories.MemoryStoryLaunch
import com.mudlej.mjgallery.feature.memories.MemoryStoryMenuAction
import com.mudlej.mjgallery.feature.memories.MemoryStoryRoute
import com.mudlej.mjgallery.feature.memories.MemoryStoryViewModel
import com.mudlej.mjgallery.integration.ALBUM_OPEN_EXTRA
import com.mudlej.mjgallery.integration.encodeAlbumOpen
import com.mudlej.mjgallery.integration.hingeSafeContentRegion
import com.mudlej.mjgallery.integration.setAsWallpaper
import com.mudlej.mjgallery.integration.toMjPalette
import com.mudlej.mjgallery.integration.toMjThemeMode
import com.mudlej.mjgallery.library.AlbumPlacement
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.MutationItemStatus
import com.mudlej.mjgallery.library.MutationOperation
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.PreviewRenderer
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
    @Inject lateinit var previews: PreviewRenderer
    @Inject lateinit var placement: AlbumPlacement
    @Inject lateinit var preferences: PreferenceStore
    @Inject lateinit var appearance: AppAppearance
    @Inject lateinit var shareLock: com.mudlej.mjgallery.library.ShareLockStore
    private val model: MemoryStoryViewModel by viewModels()
    private val sharing: MediaShareViewModel by viewModels()
    private val favoriteModel: MediaFavoriteViewModel by viewModels()
    private val details: MediaDetailsViewModel by viewModels()
    private val hiding: MediaHideViewModel by viewModels()
    private val mutations: MediaMutationViewModel by viewModels()
    private val pinGuard: PinGuardViewModel by viewModels()
    private val mediaManagement: MediaManagementViewModel by viewModels()
    private val snackbar = SnackbarHostState()
    private var albumUnavailable by mutableStateOf(false)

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
            val appTheme by remember {
                preferences.state.mapNotNull { (it as? PreferenceLoadState.Ready)?.preferences?.theme?.toMjThemeMode() }
            }.collectAsStateWithLifecycle(appearance.latest?.theme?.toMjThemeMode() ?: MjThemeMode.SYSTEM)
            val storyState by model.state.collectAsStateWithLifecycle()
            val favoriteKey = storyState.item?.key
            var favoriteState by remember { mutableStateOf<Pair<MediaKey, Boolean>?>(null) }
            LaunchedEffect(favoriteKey) {
                val key = favoriteKey ?: return@LaunchedEffect
                favoriteModel.favorite(key).collect { favoriteState = key to it }
            }
            val favorite = favoriteKey?.let { key -> favoriteState?.takeIf { it.first == key }?.second }
            val busy = mediaFlowsBusy(details, pinGuard, mutations, hiding, favoriteModel) || albumUnavailable
            LaunchedEffect(busy) { model.overlayShown(busy) }
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = palette) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    MediaManagementGate(mediaManagement,
                        contentRegion = { width, height -> hingeSafeContentRegion(this@MemoryStoryActivity, width, height) }) {
                        Box(Modifier.fillMaxSize()) {
                            MemoryStoryRoute(
                                model = model,
                                images = images,
                                zoom = zoom,
                                onShare = { sharing.review(listOf(it)) },
                                onOpenInViewer = ::openInViewer,
                                onExited = ::exit,
                                favorite = favorite,
                                onMenuAction = ::onMenuAction,
                            )
                            MjSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
                        }
                        MediaShareDialogs(sharing)
                        MjGalleryTheme(themeMode = appTheme, palette = palette) {
                            MediaDetailsSheet(details)
                        }
                        PinGuardDialog(pinGuard, snackbar)
                        MediaFavoriteFeedback(favoriteModel, snackbar, offersView = false)
                        UnpinAfterTrash(pinGuard, mutations)
                        MediaMutationDialogs(mutations, previews, onCompleted = ::mutationCompleted)
                        MediaHideFeedback(hiding, snackbar)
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

    private fun onMenuAction(action: MemoryStoryMenuAction, item: MediaTile) {
        when (action) {
            MemoryStoryMenuAction.FAVORITE, MemoryStoryMenuAction.UNFAVORITE -> {
                val favorite = action == MemoryStoryMenuAction.FAVORITE
                favoriteModel.set(listOf(item.key), favorite) {
                    if (model.state.value.favorites && !favorite) model.leave(item.key)
                }
            }
            MemoryStoryMenuAction.DETAILS -> details.show(item)
            MemoryStoryMenuAction.WALLPAPER -> {
                model.interrupted()
                setAsWallpaper(this, item)
            }
            MemoryStoryMenuAction.HIDE -> pinGuard.items(listOf(item.key)) { removal ->
                hiding.hide(listOf(item)) { hidden ->
                    if (item.key in hidden) model.leave(item.key)
                    (removal as? PinRemoval.Items)?.limitedTo(hidden)?.let(pinGuard::removePins)
                }
            }
            MemoryStoryMenuAction.TRASH -> pinGuard.items(listOf(item.key)) { removal ->
                mutations.review(MutationAction.TRASH, listOf(item), unpinChanged = removal != null)
            }
            MemoryStoryMenuAction.OPEN_IN_ALBUM -> lifecycleScope.launch {
                val place = placement.find(item.key)
                if (place != null) {
                    setResult(Activity.RESULT_OK, Intent().putExtras(Bundle().apply {
                        putStringArrayList(ALBUM_OPEN_EXTRA, encodeAlbumOpen(place.album, place.position))
                    }))
                    model.close()
                } else {
                    albumUnavailable = true
                    snackbar.show(
                        getString(com.mudlej.mjgallery.feature.memories.R.string.memories_story_album_unavailable),
                        MessageLength.MEDIUM,
                    )
                    albumUnavailable = false
                }
            }
        }
    }

    private fun mutationCompleted(operation: MutationOperation) {
        if (operation.action != MutationAction.TRASH || !operation.terminal) return
        operation.items.filter { it.status == MutationItemStatus.CHANGED }.forEach { model.leave(it.key) }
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
