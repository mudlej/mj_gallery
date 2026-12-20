package com.mudlej.mjgallery.feature.viewer

import android.text.BidiFormatter
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.design.MjSnackbarHost
import com.mudlej.mjgallery.design.MjOverlayPill
import com.mudlej.mjgallery.design.MjShape
import com.mudlej.mjgallery.design.MjShapeIcon
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StillZoomRenderer
import com.mudlej.mjgallery.media.LocalViewerZoomControl
import com.mudlej.mjgallery.media.ViewerGifState
import com.mudlej.mjgallery.media.ViewerVideoState
import com.mudlej.mjgallery.media.ViewerPreviewSession
import com.mudlej.mjgallery.media.ViewerZoomCommand
import com.mudlej.mjgallery.media.ViewerZoomControl
import com.mudlej.mjgallery.media.isGif
import com.mudlej.mjgallery.media.mayAnimate
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun ViewerScreen(
    model: ViewerViewModel,
    images: PreviewLoader,
    stills: StillZoomRenderer,
    onChrome: (Boolean) -> Unit,
    onClose: (MediaViewingRequest) -> Unit,
    initialFrame: ViewerFrame? = null,
    onPresented: (ViewerState, ViewerStillState) -> Unit = { _, _ -> },
    onShare: (com.mudlej.mjgallery.domain.media.MediaTile) -> Unit = {},
    onMutation: (com.mudlej.mjgallery.library.MutationAction, com.mudlej.mjgallery.domain.media.MediaTile) -> Unit = { _, _ -> },
    onTransfer: ((com.mudlej.mjgallery.library.TransferKind, com.mudlej.mjgallery.domain.media.MediaTile) -> Unit)? = null,
    onDetails: ((com.mudlej.mjgallery.domain.media.MediaTile) -> Unit)? = null,
    snackbar: SnackbarHostState? = null,
    onEdit: ((com.mudlej.mjgallery.domain.media.MediaTile) -> Unit)? = null,
    onLock: ((com.mudlej.mjgallery.domain.media.MediaTile) -> Unit)? = null,
    editable: (com.mudlej.mjgallery.domain.media.MediaTile) -> Boolean = { false },
    animatedEditable: suspend (com.mudlej.mjgallery.domain.media.MediaTile) -> Boolean = { false },
    pinned: Boolean? = null,
    onTogglePin: (() -> Unit)? = null,
    onWallpaper: ((com.mudlej.mjgallery.domain.media.MediaTile) -> Unit)? = null,
    favorite: Boolean? = null,
    onToggleFavorite: (() -> Unit)? = null,
    guardHide: (com.mudlej.mjgallery.domain.media.MediaTile, hide: (onHidden: () -> Unit) -> Unit) -> Unit = { _, hide -> hide {} },
) {
    val state by model.state.collectAsStateWithLifecycle()
    val stillState by model.stillState.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val request = state.request ?: return
    val presentation = state to stillState
    SideEffect { onPresented(presentation.first, presentation.second) }
    if (state.exitRequested) {
        LaunchedEffect(model) { model.close(); onClose(request) }
        return
    }
    var shown by remember { mutableStateOf(state) }
    var chrome by rememberSaveable { mutableStateOf(true) }
    var chromeItem by remember { mutableStateOf(request.item.key) }
    if (chromeItem != request.item.key) {
        chromeItem = request.item.key
        chrome = false
    }
    var retry by remember { mutableIntStateOf(0) }
    val currentFailed = state.failed || stillState.failed ||
        state.pages.any { it.media.key == request.item.key && it.availability == ViewerPageAvailability.UNAVAILABLE }
    LaunchedEffect(request.item.key, currentFailed) { if (currentFailed) chrome = true }
    val pager = rememberPagerState(
        initialPage = shown.pages.indexOfFirst { it.media.key == request.item.key }.coerceAtLeast(0),
        pageCount = { shown.pages.size },
    )
    val scope = rememberCoroutineScope()
    var exiting by remember { mutableStateOf(false) }
    val close = {
        exiting = true
        scope.cancel()
        model.close()
        onClose(checkNotNull(model.state.value.request))
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val onSelectedPage by remember {
        derivedStateOf { shown.pages.getOrNull(pager.settledPage)?.media?.key.let { it == null || it == state.request?.item?.key } }
    }
    val leaving by remember {
        derivedStateOf { pager.currentPage != pager.settledPage || abs(pager.currentPageOffsetFraction) > SWIPE_PAUSE_FRACTION }
    }
    val currentOnSelectedPage by rememberUpdatedState(onSelectedPage && !leaving)
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, _ ->
            model.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && currentOnSelectedPage)
        }
        lifecycle.addObserver(observer)
        model.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        onDispose { lifecycle.removeObserver(observer); model.setForeground(false) }
    }
    LaunchedEffect(state) {
        snapshotFlow { !pager.isScrollInProgress }.first { it }
        val settled = shown.pages.getOrNull(pager.settledPage)?.media?.key
        if (settled != null && settled != state.request?.item?.key && state.request?.item?.key == shown.request?.item?.key) {
            return@LaunchedEffect
        }
        val index = state.pages.indexOfFirst { it.media.key == state.request?.item?.key }
        Snapshot.withMutableSnapshot {
            shown = state
            if (index >= 0 && pager.currentPage != index) pager.requestScrollToPage(index)
        }
    }
    LaunchedEffect(onSelectedPage, leaving) {
        model.setForeground(onSelectedPage && !leaving && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), swiping = leaving)
    }
    LaunchedEffect(chrome) { onChrome(chrome) }
    val ownSnackbar = remember { SnackbarHostState() }
    val messages = snackbar ?: ownSnackbar
    ViewerMessages(model, messages)
    ViewerUnhideConfirmation(model)
    BackHandler { close() }
    val swipe = remember { ViewerSwipeState() }
    val zoomControl = remember { ViewerZoomControl() }
    val move: (Int) -> Unit = { delta ->
        if (!swipe.active) scope.launch { pager.animateScrollToPage((pager.currentPage + delta).coerceIn(0, shown.pages.lastIndex)) }
    }
    val toggleLabel = stringResource(if (chrome) R.string.viewer_hide_controls else R.string.viewer_show_controls)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).testTag("media-viewer")
        .semantics { testTagsAsResourceId = true }
        .onPreviewKeyEvent {
            if (it.type != KeyEventType.KeyUp) false else when (it.key) {
                Key.PageDown -> { move(1); true }
                Key.PageUp -> { move(-1); true }
                Key.Spacebar -> {
                    if (request.item.mayAnimate()) model.gif?.togglePlayback() else model.video?.togglePlayback()
                    true
                }
                Key.Escape -> { close(); true }
                else -> {
                    val command = viewerZoomCommand(it.key)
                    if (command != null && request.item.key.kind == MediaKind.IMAGE) {
                        zoomControl.dispatch(command)
                        true
                    } else false
                }
            }
        }) {
        val density = LocalDensity.current
        val width = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
        val height = with(density) { maxHeight.roundToPx() }.coerceAtLeast(1)
        val chromeInsets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
        SideEffect { swipe.extent = height.toFloat() }
        HorizontalPager(pager, key = { shown.pages[it].media.key.toString() }, beyondViewportPageCount = 1,
            userScrollEnabled = !swipe.closing, modifier = Modifier.fillMaxSize()) { index ->
            val shownPage = shown.pages[index]
            val page = if (shownPage.media.key == request.item.key)
                state.pages.firstOrNull { it.media.key == request.item.key } ?: shownPage else shownPage
            val selected = page.media.key == request.item.key
            val retainedStill = selected && page.media.key.kind == MediaKind.IMAGE
            key(page.media.key, page.media.generationModified, page.media.size) {
                val initial = remember(images) { initialFrame?.takeIf { it.matches(page.media) } ?: images.cached(page.media, width, height) }
                val preview = remember(images, scope) { ViewerPreviewSession(images, scope) }
                val previewState by preview.state.collectAsStateWithLifecycle()
                DisposableEffect(preview, width, height, retry, page.availability, exiting, lifecycle, retainedStill) {
                    fun start() {
                        if (page.availability != ViewerPageAvailability.UNAVAILABLE &&
                            page.availability != ViewerPageAvailability.REMOVED && !exiting && !retainedStill)
                            preview.load(page.media, width, height, preview.state.value.frame ?: initial)
                    }
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> start()
                            Lifecycle.Event.ON_STOP -> preview.cancel()
                            else -> Unit
                        }
                    }
                    lifecycle.addObserver(observer)
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) start()
                    onDispose { lifecycle.removeObserver(observer); preview.cancel() }
                }
                val ready = if (retainedStill) stillState.frame?.takeIf { (state.confirmed || stillState.ready) && it.matches(page.media) }
                    else previewState.frame ?: initial
                var fitted by remember(page.media.key) { mutableStateOf(false) }
                LaunchedEffect(selected) { if (!selected) fitted = false }
                val swipeReady = rememberUpdatedState(ready != null)
                val swipeable = if (!selected) Modifier else Modifier
                    .swipeToClose(swipe, scope,
                        enabled = { swipeCloseEligible(page.media.key.kind, swipeReady.value, fitted || zoomControl.fitted) &&
                            !exiting && !pager.isScrollInProgress },
                        onClose = close)
                    .graphicsLayer { translationY = swipe.offset; scaleX = swipe.scale; scaleY = swipe.scale }
                Box(Modifier.fillMaxSize().clipToBounds().then(swipeable).testTag("viewer-page:${page.media.key.mediaStoreId}")) {
                    LaunchedEffect(pager.isScrollInProgress, pager.settledPage, ready) {
                        if (!selected && shown.request?.item?.key == request.item.key &&
                            !pager.isScrollInProgress && pager.settledPage == index) {
                            model.select(page.media, ready)
                        }
                    }
                    when {
                        selected && state.resolvingRemoval -> ViewerLoading()
                        page.availability == ViewerPageAvailability.UNAVAILABLE ->
                            ViewerFailure(R.string.viewer_unavailable, { chrome = !chrome }, toggleLabel, null)
                        page.availability == ViewerPageAvailability.REMOVED -> ViewerLoading()
                        selected && state.failed ->
                            ViewerFailure(R.string.viewer_load_failed, { chrome = !chrome }, toggleLabel,
                                { retry++; model.retry() })
                        page.availability != ViewerPageAvailability.WAITING && retainedStill && stillState.failed ->
                            ViewerFailure(R.string.viewer_load_failed, { chrome = !chrome }, toggleLabel,
                                { retry++; model.retry() })
                        page.media.key.kind == MediaKind.IMAGE && ready == null &&
                            (page.availability == ViewerPageAvailability.WAITING || retainedStill || !previewState.failed) ->
                            ViewerLoading()
                        page.media.key.kind == MediaKind.IMAGE && ready == null ->
                            ViewerFailure(R.string.viewer_load_failed, { chrome = !chrome }, toggleLabel,
                                { retry++; model.retry() })
                        page.media.mayAnimate() -> {
                            val gif = model.gif
                            val playback = gif?.state?.collectAsStateWithLifecycle()?.value ?: ViewerGifState()
                            val duration = if (playback.durationMs > 0) DateUtils.formatElapsedTime(playback.durationMs / 1000)
                                else stringResource(R.string.viewer_duration_unknown)
                            val name = BidiFormatter.getInstance().unicodeWrap(page.media.displayName)
                            val description = if (!page.media.isGif() && playback.animated != true) {
                                stringResource(R.string.viewer_image_description, name, shown.firstOrdinal + index + 1, shown.count)
                            } else stringResource(if (page.media.isGif()) R.string.viewer_gif_description else R.string.viewer_webp_description,
                                name, shown.firstOrdinal + index + 1, shown.count, duration, stringResource(when {
                                    playback.ended -> R.string.viewer_finished
                                    playback.playing -> R.string.viewer_playing
                                    else -> R.string.viewer_paused
                                }))
                            if (selected && playback.animated == false) {
                                CompositionLocalProvider(LocalViewerZoomControl provides zoomControl) {
                                    stills.Still(checkNotNull(ready), Modifier.fillMaxSize(), toggleLabel, description,
                                        settings.doubleTapZoom, settings.doubleTapSteps, onFitted = { fitted = it }) { chrome = !chrome }
                                }
                            } else {
                                val animating = selected && state.confirmed && gif != null && playback.key == page.media.key &&
                                    playback.frameReady && playback.failure == null
                                if (!animating) images.Fit(checkNotNull(ready), Modifier.fillMaxSize())
                                if (selected && state.confirmed && gif != null) {
                                    CompositionLocalProvider(LocalViewerZoomControl provides zoomControl) {
                                        gif.Frame(page.media, width, height, toggleLabel, description,
                                            Modifier.fillMaxSize()) { chrome = !chrome }
                                    }
                                    if (playback.failure != null) MjOverlayPill(stringResource(R.string.viewer_animation_unavailable),
                                        Modifier.align(Alignment.Center))
                                    if (playback.animated == true && playback.failure == null && !pager.isScrollInProgress) {
                                        ViewerGifControls(gif, chrome, chromeInsets, Modifier.fillMaxSize(),
                                            webp = !page.media.isGif(), seekStepSeconds = settings.seekStepSeconds)
                                    }
                                }
                            }
                        }
                        page.media.key.kind == MediaKind.IMAGE -> {
                            val description = stringResource(R.string.viewer_image_description,
                                BidiFormatter.getInstance().unicodeWrap(page.media.displayName),
                                shown.firstOrdinal + index + 1, shown.count)
                            if (selected) CompositionLocalProvider(LocalViewerZoomControl provides zoomControl) {
                                stills.Still(checkNotNull(ready), Modifier.fillMaxSize(), toggleLabel, description,
                                    settings.doubleTapZoom, settings.doubleTapSteps, onFitted = { fitted = it }) { chrome = !chrome }
                            } else images.Fit(checkNotNull(ready), Modifier.fillMaxSize())
                        }
                        else -> {
                            val video = model.video
                            val playback = video?.state?.collectAsStateWithLifecycle()?.value ?: ViewerVideoState()
                            val posterModifier = Modifier.fillMaxSize().background(Color.Black)
                            val poster: @Composable () -> Unit = {
                                Box(posterModifier) { if (ready != null) images.Fit(ready, Modifier.fillMaxSize()) }
                            }
                            if (selected && state.confirmed && video != null) {
                                KeepScreenOn(settings.keepsScreenOn(playback))
                                video.Surface(Modifier.fillMaxSize(), poster)
                                if (!playback.playbackRequested) poster()
                            } else poster()
                            if (selected) {
                                val duration = if (playback.durationMs > 0) DateUtils.formatElapsedTime(playback.durationMs / 1000)
                                    else stringResource(R.string.viewer_duration_unknown)
                                val description = stringResource(R.string.viewer_video_description,
                                    BidiFormatter.getInstance().unicodeWrap(page.media.displayName), shown.firstOrdinal + index + 1,
                                    shown.count, duration, stringResource(when {
                                        playback.ended -> R.string.viewer_finished
                                        playback.playing -> R.string.viewer_playing
                                        else -> R.string.viewer_paused
                                    }))
                                Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null,
                                    onClickLabel = toggleLabel) { chrome = !chrome }
                                    .semantics { contentDescription = description })
                            }
                            if (selected && state.confirmed && video != null && !pager.isScrollInProgress) {
                                ViewerVideoControls(video, chrome, chromeInsets, onShowControls = { chrome = true },
                                    modifier = Modifier.fillMaxSize(), seekStepSeconds = settings.seekStepSeconds,
                                    onToggleMute = model::toggleMute)
                            }
                            if (previewState.failed && !playback.playbackRequested) {
                                Text(stringResource(R.string.viewer_poster_unavailable), color = Color.White,
                                    style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                                    modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding()
                                        .padding(horizontal = 24.dp).padding(bottom = ISLAND_CLEARANCE + 8.dp)
                                        .testTag("viewer-poster-failure"))
                            }
                        }
                    }
                }
            }
        }
        val actionable = state.confirmed && !pager.isScrollInProgress && onSelectedPage &&
            state.pages.any { it.media.key == request.item.key && it.availability == ViewerPageAvailability.AVAILABLE }
        val video = model.video
        val gif = model.gif
        val playing by remember(video, gif, request.item.key) {
            val key = request.item.key
            when {
                video != null && key.kind == MediaKind.VIDEO -> video.state.map { it.plays(key) }
                gif != null && request.item.mayAnimate() -> gif.state.map { it.controls(key) }
                else -> flowOf(false)
            }.distinctUntilChanged()
        }.collectAsStateWithLifecycle(video.plays(request.item.key) || gif.controls(request.item.key))
        val subject = request.item
        val trimmable by produceState(false, subject.key, subject.generationModified, subject.size, onEdit != null) {
            value = try {
                onEdit != null && subject.mayAnimate() && animatedEditable(subject)
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                false
            } catch (_: OutOfMemoryError) {
                false
            }
        }
        if (chrome) {
            val position = stringResource(R.string.viewer_position,
                (shown.firstOrdinal + pager.currentPage + 1).coerceAtLeast(1), shown.count)
            Box(Modifier.matchParentSize().graphicsLayer { alpha = 1f - swipe.fraction }) {
                ViewerChrome(request.item.displayName, position,
                    viewerCommands(request.collection.membership, onDetails != null, onTransfer != null, playing,
                        edit = onEdit != null && (if (request.item.mayAnimate()) trimmable else editable(request.item)),
                        lock = onLock != null, pinned = pinned.takeIf { onTogglePin != null },
                        wallpaper = onWallpaper != null && request.item.key.kind == MediaKind.IMAGE,
                        favorite = favorite.takeIf { onToggleFavorite != null }),
                    actionable, chromeInsets, onClose = close) { command ->
                    val item = request.item
                    when (command) {
                        ViewerCommand.SHARE -> onShare(item)
                        ViewerCommand.EDIT -> onEdit?.invoke(item)
                        ViewerCommand.DETAILS -> onDetails?.invoke(item)
                        ViewerCommand.TRASH -> onMutation(com.mudlej.mjgallery.library.MutationAction.TRASH, item)
                        ViewerCommand.RESTORE -> onMutation(com.mudlej.mjgallery.library.MutationAction.RESTORE, item)
                        ViewerCommand.DELETE_FOREVER -> onMutation(com.mudlej.mjgallery.library.MutationAction.PERMANENT_DELETE, item)
                        ViewerCommand.UNHIDE -> model.requestUnhide()
                        ViewerCommand.COPY -> onTransfer?.invoke(com.mudlej.mjgallery.library.TransferKind.COPY, item)
                        ViewerCommand.MOVE -> onTransfer?.invoke(com.mudlej.mjgallery.library.TransferKind.MOVE, item)
                        ViewerCommand.HIDE -> guardHide(item) { onHidden -> model.hide(onHidden, item.key) }
                        ViewerCommand.LOCK -> onLock?.invoke(item)
                        ViewerCommand.PIN, ViewerCommand.UNPIN -> onTogglePin?.invoke()
                        ViewerCommand.WALLPAPER -> onWallpaper?.invoke(item)
                        ViewerCommand.FAVORITE, ViewerCommand.UNFAVORITE -> onToggleFavorite?.invoke()
                    }
                }
            }
        }
        if (snackbar == null) MjSnackbarHost(ownSnackbar, Modifier.align(Alignment.BottomCenter)
            .windowInsetsPadding(chromeInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(bottom = if (chrome && !playing) ISLAND_CLEARANCE else 0.dp))
    }
}

internal fun ViewerGifState.controls(key: com.mudlej.mjgallery.domain.media.MediaKey) =
    this.key == key && animated == true && failure == null && !awaitingPlay

internal fun swipeCloseEligible(kind: MediaKind, ready: Boolean, fitted: Boolean): Boolean =
    kind == MediaKind.VIDEO || ready && fitted

internal fun viewerZoomCommand(key: Key): ViewerZoomCommand? = when (key) {
    Key.Plus, Key.Equals -> ViewerZoomCommand.ZOOM_IN
    Key.Minus -> ViewerZoomCommand.ZOOM_OUT
    Key.Zero -> ViewerZoomCommand.RESET
    else -> null
}

private fun com.mudlej.mjgallery.media.AnimatedMediaEngine?.controls(key: com.mudlej.mjgallery.domain.media.MediaKey) =
    this?.state?.value?.controls(key) == true

private fun ViewerVideoState.plays(key: com.mudlej.mjgallery.domain.media.MediaKey) =
    key.kind == MediaKind.VIDEO && this.key == key && playbackRequested

private fun com.mudlej.mjgallery.media.VideoSessionEngine?.plays(key: com.mudlej.mjgallery.domain.media.MediaKey) =
    this?.state?.value?.plays(key) == true

@Composable
private fun KeepScreenOn(active: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, active) {
        if (active) view.keepScreenOn = true
        onDispose { if (active) view.keepScreenOn = false }
    }
}

@Composable
private fun BoxScope.ViewerLoading() {
    Text(stringResource(R.string.viewer_loading), Modifier.align(Alignment.Center).padding(MjSpacing.xl),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center)
}

@Composable
private fun ViewerFailure(
    message: Int,
    onToggleChrome: () -> Unit,
    toggleLabel: String,
    onRetry: (() -> Unit)?,
) {
    BoxWithConstraints(Modifier.fillMaxSize()
        .clickable(interactionSource = null, indication = null, onClickLabel = toggleLabel, onClick = onToggleChrome)
        .safeDrawingPadding()) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(MjSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MjSpacing.md, Alignment.CenterVertically)) {
            MjShapeIcon(Icons.Rounded.BrokenImage, MjShape.SOFT_BURST,
                container = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.onErrorContainer,
                size = 96.dp, iconSize = 40.dp)
            Text(stringResource(R.string.viewer_load_failed_title), color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() })
            Text(stringResource(message), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            if (onRetry != null) Button(onClick = onRetry, shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = MjSizes.preferredTouchTarget),
                contentPadding = ButtonDefaults.contentPaddingFor(MjSizes.preferredTouchTarget)) {
                Text(stringResource(R.string.viewer_retry), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

private const val SWIPE_PAUSE_FRACTION = 0.15f
