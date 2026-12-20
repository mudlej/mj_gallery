package com.mudlej.mjgallery.feature.memories

import android.text.format.DateFormat
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.design.MjMediaOverlay
import com.mudlej.mjgallery.design.MjShape
import com.mudlej.mjgallery.design.MjShapeIcon
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StoryZoomRenderer
import com.mudlej.mjgallery.media.VideoSessionEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

const val MEMORY_STORY_TEST_TAG = "memory-story"
const val MEMORY_STORY_MEDIA_TEST_TAG = "memory-story-media"

private const val WINDOW_FADE_MILLIS = 150
private const val FIRST_FRAME_WAIT_MILLIS = 300L
private const val LOADING_DELAY_MILLIS = 300L
private const val CHROME_DRAG_FADE = 4f

@Immutable
class MemoryStoryActions(
    val next: () -> Unit,
    val previous: () -> Unit,
    val togglePlay: () -> Unit,
    val holdStarted: () -> Unit,
    val holdEnded: () -> Unit,
    val dragStarted: () -> Unit,
    val dragEnded: () -> Unit,
    val toggleMute: () -> Unit,
    val close: () -> Unit,
    val share: (MediaTile) -> Unit,
    val openInViewer: (MediaTile) -> Unit,
    val displayed: (MediaKey) -> Unit = {},
    val viewport: (Int, Int) -> Unit = { _, _ -> },
    val entered: () -> Unit = {},
    val frameNeeded: (MediaKey) -> Unit = {},
    val videoSurface: (MediaKey, Boolean) -> Unit = { _, _ -> },
    val zoomChanged: (MediaKey, Boolean) -> Unit = { _, _ -> },
    val previousDay: () -> Unit = {},
    val nextDay: () -> Unit = {},
)

@Composable
fun MemoryStoryRoute(
    model: MemoryStoryViewModel,
    images: PreviewLoader,
    zoom: StoryZoomRenderer? = null,
    onShare: (MediaTile) -> Unit,
    onOpenInViewer: (MediaTile) -> Unit,
    onExited: () -> Unit,
    favorite: Boolean? = null,
    onMenuAction: (MemoryStoryMenuAction, MediaTile) -> Unit = { _, _ -> },
) {
    val state by model.state.collectAsStateWithLifecycle()
    val share by rememberUpdatedState(onShare)
    val open by rememberUpdatedState(onOpenInViewer)
    val actions = remember(model) {
        MemoryStoryActions(
            next = model::next,
            previous = model::previous,
            togglePlay = model::togglePlay,
            holdStarted = model::holdStarted,
            holdEnded = model::holdEnded,
            dragStarted = model::dragStarted,
            dragEnded = model::dragEnded,
            toggleMute = model::toggleMute,
            close = model::close,
            share = { model.interrupted(); share(it) },
            openInViewer = { model.interrupted(); open(it) },
            displayed = model::displayed,
            viewport = model::viewport,
            entered = model::windowEntered,
            frameNeeded = model::videoFrameNeeded,
            videoSurface = model::videoSurface,
            zoomChanged = model::zoomChanged,
            previousDay = model::previousDay,
            nextDay = model::nextDay,
        )
    }
    val engines by model.engines.collectAsStateWithLifecycle()
    MemoryStoryScreen(
        state, model::progress, actions, images, engines.video, engines.gif, zoom = zoom, onExited = onExited,
        favorite = favorite, onMenuAction = onMenuAction, onMenuShown = model::menuShown,
    )
}

@Composable
fun MemoryStoryScreen(
    state: MemoryStoryState,
    progress: () -> Float,
    actions: MemoryStoryActions,
    images: PreviewLoader,
    video: VideoSessionEngine?,
    gif: AnimatedMediaEngine?,
    zoom: StoryZoomRenderer? = null,
    onExited: () -> Unit,
    favorite: Boolean? = null,
    onMenuAction: (MemoryStoryMenuAction, MediaTile) -> Unit = { _, _ -> },
    onMenuShown: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    touchExploration: Boolean = rememberTouchExploration(),
) {
    val gestures = remember { StoryGestureState() }
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var entered by rememberSaveable { mutableStateOf(state.plainDay) }
    val window = remember { Animatable(if (entered) 1f else 0f) }
    val currentState by rememberUpdatedState(state)
    val exited by rememberUpdatedState(onExited)
    LaunchedEffect(actions) {
        if (!entered) {
            withTimeoutOrNull(FIRST_FRAME_WAIT_MILLIS) {
                snapshotFlow { currentState.let { it.frame != null || it.unavailable || it.closed } }.first { it }
            }
            window.animateTo(1f, tween(WINDOW_FADE_MILLIS))
            entered = true
        }
        actions.entered()
    }
    LaunchedEffect(state.closed) {
        if (!state.closed) return@LaunchedEffect
        if (!gestures.dismissed) window.animateTo(0f, tween(WINDOW_FADE_MILLIS))
        exited()
    }
    val view = LocalView.current
    DisposableEffect(view, state.advancing) {
        view.keepScreenOn = state.advancing
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(actions) {
        onDispose {
            actions.holdEnded()
            actions.dragEnded()
        }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus, state.ended) {
        if (!state.ended) focus.requestFocus()
    }
    val gestureActions by rememberUpdatedState(
        StoryGestureActions(
            previous = actions.previous,
            next = actions.next,
            holdStarted = actions.holdStarted,
            holdEnded = actions.holdEnded,
            dragStarted = actions.dragStarted,
            dragEnded = actions.dragEnded,
            dismiss = actions.close,
        ),
    )
    val locale = LocalConfiguration.current.locales[0]
    val context = LocalContext.current
    val formats = remember(locale, context) { MemoryStoryFormats(locale, DateFormat.is24HourFormat(context)) }
    val cardFormats = remember(locale) { MemoryFormats(locale) }
    val labels = memoryStoryLabels(state, formats, cardFormats)
    val chromeShown = touchExploration || (!gestures.holding && !gestures.zoomed)
    val chrome by animateFloatAsState(if (chromeShown) 1f else 0f, tween(WINDOW_FADE_MILLIS), label = "story-chrome")
    BoxWithConstraints(
        modifier.fillMaxSize().testTag(MEMORY_STORY_TEST_TAG).semantics { testTagsAsResourceId = true }
            .graphicsLayer { alpha = window.value }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyUp) return@onKeyEvent false
                if (currentState.ended) return@onKeyEvent if (event.key == Key.Escape) { actions.close(); true } else false
                when (event.key) {
                    Key.DirectionRight -> { if (rtl) actions.previous() else actions.next(); true }
                    Key.DirectionLeft -> { if (rtl) actions.next() else actions.previous(); true }
                    Key.Spacebar, Key.MediaPlayPause -> { actions.togglePlay(); true }
                    Key.Escape -> { actions.close(); true }
                    else -> false
                }
            },
    ) {
        val density = LocalDensity.current
        val width = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
        val height = with(density) { maxHeight.roundToPx() }.coerceAtLeast(1)
        LaunchedEffect(width, height) {
            gestures.extent = height.toFloat()
            actions.viewport(width, height)
        }
        val layer = rememberPresentedLayer(state.layer())
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - gestures.fraction }.background(Color.Black)) {
            StoryCrossfade(layer, fadesOut = { true }, Modifier.fillMaxSize()) { shown, _, _ ->
                shown.frame?.let { StoryBackdrop(it, images) }
            }
        }
        Box(
            Modifier.fillMaxSize().testTag(MEMORY_STORY_MEDIA_TEST_TAG)
                .then(if (state.ended) Modifier else Modifier.focusRequester(focus).focusable())
                .storyGestures(gestures, rtl, scope) { gestureActions }
                .then(if (state.ended) Modifier.clearAndSetSemantics { } else Modifier.semantics {
                    contentDescription = labels.media
                    role = Role.Image
                    liveRegion = LiveRegionMode.Polite
                }),
        ) {
            Box(Modifier.fillMaxSize().graphicsLayer { dragged(gestures) }) {
                StoryCrossfade(layer, fadesOut = { it.kind != StoryMediaKind.VIDEO }, Modifier.fillMaxSize()) { shown, current, settled ->
                    StoryItem(
                        layer = shown,
                        current = current && shown.item.key == state.item?.key,
                        surfaceAllowed = entered && !state.closed,
                        images = images,
                        video = video,
                        gif = gif,
                        zoom = zoom,
                        settled = settled,
                        width = width,
                        height = height,
                        onDisplayed = actions.displayed,
                        onFrameNeeded = actions.frameNeeded,
                        onSurface = actions.videoSurface,
                        onZoomed = { zoomed ->
                            gestures.zoomed = zoomed
                            actions.zoomChanged(shown.item.key, zoomed)
                        },
                    )
                }
                if (state.unavailable) StoryUnavailable(Modifier.align(Alignment.Center))
                StoryLoading(state.item?.key, state.loading, Modifier.align(Alignment.Center))
            }
        }
        val chromeModifier = if (chromeShown) Modifier else Modifier.clearAndSetSemantics { }
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                dragged(gestures)
                alpha = chrome * (1f - gestures.fraction * CHROME_DRAG_FADE).coerceIn(0f, 1f)
            }.then(chromeModifier),
        ) {
            if (state.item != null && !state.ended && (chromeShown || chrome > 0f)) {
                MemoryStoryHeader(
                    state = state,
                    labels = labels,
                    progress = progress,
                    onToggleMute = actions.toggleMute,
                    onClose = actions.close,
                    menu = {
                        MemoryStoryMenu(
                            item = state.item,
                            favorite = favorite,
                            unavailable = state.unavailable,
                            onAction = onMenuAction,
                            onShown = onMenuShown,
                        )
                    },
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                MemoryStoryControls(
                    state = state,
                    onPrevious = actions.previous,
                    onNext = actions.next,
                    onTogglePlay = actions.togglePlay,
                    onShare = { state.item?.takeIf { !state.unavailable }?.let(actions.share) },
                    onOpenInViewer = { state.item?.takeIf { !state.unavailable }?.let(actions.openInViewer) },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        if (state.ended) {
            MemoryStoryEnd(state, cardFormats, actions.previousDay, actions.nextDay, actions.close)
        }
    }
}

private fun GraphicsLayerScope.dragged(gestures: StoryGestureState) {
    translationY = gestures.offset
    scaleX = gestures.scale
    scaleY = gestures.scale
}

@Composable
private fun StoryUnavailable(modifier: Modifier) {
    Column(
        modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        MjShapeIcon(
            icon = Icons.Rounded.BrokenImage,
            shape = MjShape.COOKIE9,
            container = MaterialTheme.colorScheme.surfaceContainerHighest,
            content = MaterialTheme.colorScheme.onSurfaceVariant,
            size = 72.dp,
            iconSize = 36.dp,
        )
        Text(
            text = stringResource(R.string.memories_story_unavailable),
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MjMediaOverlay.content,
            textAlign = TextAlign.Center,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun StoryLoading(key: MediaKey?, loading: Boolean, modifier: Modifier) {
    var shown by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, loading) {
        shown = false
        if (loading) {
            delay(LOADING_DELAY_MILLIS)
            shown = true
        }
    }
    if (shown && loading) {
        val label = stringResource(R.string.memories_story_loading)
        LoadingIndicator(
            modifier = modifier.size(48.dp).semantics { contentDescription = label },
            color = MjMediaOverlay.content,
        )
    }
}

@Composable
private fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var enabled by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}
