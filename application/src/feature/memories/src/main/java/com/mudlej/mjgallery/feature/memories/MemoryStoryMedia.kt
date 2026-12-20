package com.mudlej.mjgallery.feature.memories

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StoryZoomRenderer
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.ViewerFrame
import kotlin.math.max
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val ITEM_FADE_MILLIS = 180
private const val HOLD_MILLIS = 1_000L
private const val SURFACE_SETTLE_FRAMES = 2
private const val FRAME_WAIT_MILLIS = 300L
private val BackdropBlur = 48.dp
private val BackdropVeil = Color.Black.copy(alpha = 0.55f)

@Immutable
internal data class StoryLayer(val item: MediaTile, val kind: StoryMediaKind, val frame: ViewerFrame?) {
    val identity: Any get() = item.key to (frame != null)
}

internal data class StoryVideoIdentity(val key: MediaKey, val generation: Long, val size: Long) {
    constructor(item: MediaTile) : this(item.key, item.generationModified, item.size)
}

internal fun MemoryStoryState.layer(): StoryLayer? =
    item?.takeIf { !unavailable }?.let { StoryLayer(it, kind, frame) }

private class ShownLayer(var layer: StoryLayer?)

@Composable
internal fun rememberPresentedLayer(target: StoryLayer?): StoryLayer? {
    val shown = remember { ShownLayer(target) }
    var expired by remember { mutableStateOf<MediaKey?>(null) }
    val held = shown.layer
    val waiting = target != null && target.frame == null && held?.frame != null && held.item.key != target.item.key &&
        held.kind != StoryMediaKind.VIDEO && expired != target.item.key
    if (!waiting) shown.layer = target
    LaunchedEffect(target?.item?.key, waiting) {
        if (waiting) {
            delay(HOLD_MILLIS)
            expired = target?.item?.key
        }
    }
    return if (waiting) held else target
}

@Composable
internal fun StoryCrossfade(
    target: StoryLayer?,
    fadesOut: (StoryLayer) -> Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (layer: StoryLayer, current: Boolean, settled: Boolean) -> Unit,
) {
    val shown = remember { ShownLayer(target) }
    var previous by remember { mutableStateOf<StoryLayer?>(null) }
    var settled by remember { mutableStateOf(target?.identity) }
    val fade = remember { Animatable(1f) }
    val identity = target?.identity
    if (shown.layer?.identity != identity) {
        val leaving = shown.layer
        if (target == null) {
            previous = null
            settled = null
        } else {
            if (leaving?.frame != null || previous == null) previous = leaving?.takeIf(fadesOut)
            if (shown.layer == null) settled = identity
        }
    }
    shown.layer = target
    LaunchedEffect(identity) {
        if (settled == identity) {
            fade.snapTo(1f)
            return@LaunchedEffect
        }
        fade.snapTo(0f)
        settled = identity
        fade.animateTo(1f, tween(ITEM_FADE_MILLIS, easing = LinearEasing))
        previous = null
    }
    val pending = settled != identity
    val complete by remember { derivedStateOf { fade.value == 1f } }
    Box(modifier) {
        previous?.let { layer ->
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (pending) 1f else 1f - fade.value * fade.value }) {
                content(layer, false, false)
            }
        }
        if (target != null) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (pending) 0f else fade.value }) {
                content(target, true, !pending && complete)
            }
        }
    }
}

@Composable
internal fun StoryBackdrop(frame: ViewerFrame, images: PreviewLoader, modifier: Modifier = Modifier) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    Layout(
        content = { images.Fit(frame, Modifier) },
        modifier = modifier.fillMaxSize().clipToBounds().blur(BackdropBlur).drawWithContent {
            drawContent()
            drawRect(BackdropVeil)
        },
    ) { measurables, constraints ->
        val image = measurables.firstOrNull()?.measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = constraints.maxHeight))
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (image != null && image.width > 0 && image.height > 0) {
                val fill = max(constraints.maxWidth.toFloat() / image.width, constraints.maxHeight.toFloat() / image.height)
                image.placeWithLayer((constraints.maxWidth - image.width) / 2, (constraints.maxHeight - image.height) / 2) {
                    scaleX = fill
                    scaleY = fill
                }
            }
        }
    }
}

@Composable
internal fun StoryItem(
    layer: StoryLayer,
    current: Boolean,
    surfaceAllowed: Boolean,
    images: PreviewLoader,
    video: VideoSessionEngine?,
    gif: AnimatedMediaEngine?,
    zoom: StoryZoomRenderer?,
    settled: Boolean,
    width: Int,
    height: Int,
    onDisplayed: (MediaKey) -> Unit,
    onFrameNeeded: (MediaKey) -> Unit,
    onSurface: (MediaKey, Boolean) -> Unit,
    onZoomed: (Boolean) -> Unit,
) {
    val frame = layer.frame
    when {
        current && layer.kind == StoryMediaKind.VIDEO && video != null && surfaceAllowed ->
            StoryVideo(layer, images, video, onDisplayed, onFrameNeeded, onSurface)
        current && layer.kind == StoryMediaKind.GIF && gif != null -> {
            val key = layer.item.key
            val animating by remember(gif, key) {
                gif.state.map { it.key == key && it.frameReady && it.failure == null }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(false)
            if (!animating && frame != null) images.Fit(frame, Modifier.fillMaxSize())
            gif.Plain(layer.item, width, height, Modifier.fillMaxSize())
        }
        frame != null -> if (current && settled && zoom != null && layer.kind == StoryMediaKind.STILL) {
            key(layer.item.key) { zoom.StoryStill(frame, Modifier.fillMaxSize(), onZoomed) }
        } else {
            images.Fit(frame, Modifier.fillMaxSize())
        }
    }
    if (current && frame != null && layer.kind != StoryMediaKind.VIDEO) {
        LaunchedEffect(layer.item.key, frame) {
            withFrameNanos { }
            onDisplayed(layer.item.key)
        }
    }
}

@Composable
private fun StoryVideo(
    layer: StoryLayer,
    images: PreviewLoader,
    video: VideoSessionEngine,
    onDisplayed: (MediaKey) -> Unit,
    onFrameNeeded: (MediaKey) -> Unit,
    onSurface: (MediaKey, Boolean) -> Unit,
) {
    val identity = StoryVideoIdentity(layer.item)
    val key = identity.key
    val frame = layer.frame
    var attached by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(SURFACE_SETTLE_FRAMES) { withFrameNanos { } }
        attached = true
    }
    if (attached) {
        DisposableEffect(key) {
            onSurface(key, true)
            onDispose { onSurface(key, false) }
        }
    }
    var surface by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) surface++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val drawnBefore = remember(identity, surface) { video.state.value.firstFrames }
    val drawn by remember(video, identity, drawnBefore) {
        video.state.map { it.key == identity.key && it.firstFrames > drawnBefore }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(false)
    var revealed by remember(identity, surface) { mutableStateOf(false) }
    LaunchedEffect(identity, surface, drawn) {
        if (drawn) {
            repeat(SURFACE_SETTLE_FRAMES) { withFrameNanos { } }
            revealed = true
            onDisplayed(identity.key)
        } else {
            delay(FRAME_WAIT_MILLIS)
            onFrameNeeded(identity.key)
        }
    }
    video.Surface(Modifier.fillMaxSize()) { }
    if (!revealed) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (frame != null) {
                StoryBackdrop(frame, images)
                images.Fit(frame, Modifier.fillMaxSize())
            }
        }
    }
}
