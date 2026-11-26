package com.mudlej.mjgallery.integration

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.navigationevent.findViewTreeNavigationEventDispatcherOwner
import androidx.compose.ui.platform.LocalView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import com.mudlej.mjgallery.design.LocalMjSheetHost
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.design.HorizontalNavigationGesture
import com.mudlej.mjgallery.design.LocalHorizontalNavigationGesture
import com.mudlej.mjgallery.media.LocalPreviewDemandActive
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SearchKey

@Composable
internal fun rememberBrowseRetentionStrategy(
    current: AppNavKey?,
    contentKey: Any,
    stack: List<AppNavKey>,
    motion: RouteMotionState,
    swipesEnabled: Boolean = false,
    entryBounds: Map<Any, IntRect> = emptyMap(),
    clipRegions: List<IntRect> = emptyList(),
): SceneStrategy<AppNavKey> {
    val context = LocalContext.current.applicationContext
    var release by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val callbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() { release++ }
            override fun onTrimMemory(level: Int) { if (releasesRetention(level)) release++ }
        }
        context.registerComponentCallbacks(callbacks)
        onDispose { context.unregisterComponentCallbacks(callbacks) }
    }
    var retained by remember { mutableStateOf(RetainedBrowseSelection()) }
    val selection = retained.next(current?.let { it to contentKey }, release)
    SideEffect { retained = selection }
    val kept = selection.retainedKeys
    SideEffect { motion.navigation.compositionApplied(stack) }
    val transition = motion.navigation.state.transition
    LaunchedEffect(transition?.id, transition?.phase) {
        if (transition == null || transition.swipe) return@LaunchedEffect
        if (transition.phase != NavigationPhase.ANIMATING && transition.phase != NavigationPhase.CANCELLING) return@LaunchedEffect
        motion.prepare(transition.id)
        val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        if (motion.animated && scale > 0f && transition.kind != RouteMotionKind.POP &&
            transition.phase == NavigationPhase.ANIMATING && motion.progress.value == 0f) repeat(2) { withFrameNanos { } }
        motion.progress.animateTo(if (transition.phase == NavigationPhase.CANCELLING) 0f else 1f,
            routeMotionSpec(motion.animated, routeMotionMillis(transition.kind)))
        motion.navigation.animationFinished(transition.id)
    }
    val scope = rememberCoroutineScope()
    val topRoot = (stack.singleOrNull() as? RootKey)?.destination
    val navigationGesture = remember { HorizontalNavigationGesture() }
    val gesture = remember(motion, scope) {
        RootSwipe(motion, scope, excluded = { navigationGesture.excluded })
    }
    return remember(current, contentKey, kept, stack, topRoot, swipesEnabled, entryBounds, clipRegions) {
        SceneStrategy { entries ->
            val selected = entries.last()
            val hidden = if (current?.isBrowse() == true || current == RootKey(RootDestination.MEMORIES)) {
                entries.filter { it.contentKey in kept && it.contentKey != selected.contentKey }
            } else emptyList()
            val stackKeys = stack.map(::navContentKey).toSet()
            val rootKeys = RootDestination.entries.map { navContentKey(RootKey(it)) }.toSet()
            val movable = entries.filter { it.contentKey in stackKeys || it.contentKey in rootKeys }
            BrowseRetentionScene((hidden + movable + selected).distinctBy { it.contentKey },
                previous = stack.getOrNull(stack.size - 2)?.let(::navContentKey),
                selected = selected.contentKey, kept = hidden.map { it.contentKey }.toSet(), motion = motion,
                swipe = gesture.takeIf { topRoot != null && swipesEnabled }, navigationGesture = navigationGesture,
                entryBounds = entryBounds, clipRegions = clipRegions)
        }
    }
}

@Suppress("DEPRECATION")
internal fun releasesRetention(level: Int) = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE

internal data class RetainedBrowseSelection(
    val release: Int = 0,
    val current: Pair<AppNavKey, Any>? = null,
    val roots: Map<AppNavKey, Any> = emptyMap(),
    val previous: Pair<AppNavKey, Any>? = null,
) {
    val retainedKeys: Set<Any> get() = roots.values.toSet() + listOfNotNull(previous?.second)

    fun next(selected: Pair<AppNavKey, Any>?, release: Int): RetainedBrowseSelection {
        if (this.release != release) return RetainedBrowseSelection(release, selected)
        if (selected == current) return this
        val left = current?.takeIf { it.first.isBrowse() }
        val visited = if (left != null && left.first is RootKey) roots + left else roots
        return RetainedBrowseSelection(release, selected, selected?.let { visited - it.first } ?: visited,
            left?.takeIf { it.first !is RootKey } ?: previous?.takeIf { it != selected })
    }
}

private fun AppNavKey.isBrowse() = this is AlbumKey || this is FolderKey || this == SearchKey ||
    this is RootKey && destination in setOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS)

private data class BrowseRetentionScene(
    override val entries: List<NavEntry<AppNavKey>>,
    val previous: Any?,
    val selected: Any,
    val kept: Set<Any>,
    val motion: RouteMotionState,
    val swipe: RootSwipe?,
    val navigationGesture: HorizontalNavigationGesture,
    val entryBounds: Map<Any, IntRect>,
    val clipRegions: List<IntRect>,
) : Scene<AppNavKey> {
    override val key: Any = "browse-presentation"
    override val previousEntries: List<NavEntry<AppNavKey>> = emptyList()
    override val content: @Composable () -> Unit = {
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val background = MaterialTheme.colorScheme.background
        val displayed = motion.displayed ?: selected
        val composed = kept + listOfNotNull(previous, selected, displayed, motion.outgoing) +
            (if (swipe != null) motion.neighbors else emptySet())
        val layers = entries.filter { it.contentKey in composed }
        Layout(
            modifier = Modifier.clipToRouteRegions(clipRegions)
                .then(swipe?.let { Modifier.pointerInput(it, rtl) { with(it) { detect(rtl) } } } ?: Modifier),
            content = {
                layers.forEach { entry -> key(entry.contentKey) {
                    val front = entry.contentKey == displayed
                    val active = front || motion.swiping && entry.contentKey in motion.neighbors
                    val back = rememberNavigationEventDispatcherOwner(enabled = front)
                    CompositionLocalProvider(LocalPreviewDemandActive provides active, LocalNavigationEventDispatcherOwner provides back,
                        LocalMjSheetHost provides SheetOwnBack,
                        LocalHorizontalNavigationGesture provides navigationGesture) {
                        Box(Modifier.fillMaxSize()
                            .drawBehind { if (motion.moving) drawRect(background) }
                            .then(if (front) Modifier else BlockInput)) { entry.Content() }
                    }
                } }
            },
        ) { measurables, constraints ->
            fun bounds(key: Any?) = entryBounds[key] ?: IntRect(0, 0, constraints.maxWidth, constraints.maxHeight)
            val placeables = measurables.mapIndexed { index, measurable ->
                val frame = bounds(layers[index].contentKey)
                measurable.measure(Constraints.fixed(frame.width, frame.height))
            }
            val width = constraints.maxWidth
            layout(width, constraints.maxHeight) {
                val placed = BooleanArray(placeables.size)
                fun place(key: Any?, x: Int, look: RouteLayerLook? = null) {
                    val index = layers.indexOfFirst { it.contentKey == key }
                    if (index >= 0 && !placed[index]) {
                        placed[index] = true
                        val frame = bounds(key)
                        if (look == null) placeables[index].place(frame.left + x, frame.top)
                        else placeables[index].placeWithLayer(frame.left + x, frame.top) { alpha = look.alpha }
                    }
                }
                val front = motion.displayed ?: selected
                val outgoing = motion.outgoing
                val kind = motion.kind
                val swipeRoot = motion.swipeRoot
                if (swipeRoot != null && (motion.swiping || motion.swipeOffset != 0f)) {
                    val sign = if (rtl) -1 else 1
                    val offset = motion.swipeOffset
                    RootDestination.entries.getOrNull(swipeRoot.ordinal - 1)
                        ?.let { place(navContentKey(RootKey(it)), ((offset - width) * sign).toInt()) }
                    RootDestination.entries.getOrNull(swipeRoot.ordinal + 1)
                        ?.let { place(navContentKey(RootKey(it)), ((offset + width) * sign).toInt()) }
                    place(front, (offset * sign).toInt())
                } else if (outgoing != null && outgoing != front && kind != null) {
                    val from = bounds(outgoing)
                    val to = bounds(front)
                    val frames = routeMotionFrames(kind, motion.fraction, from, to, rtl)
                    val incomingX = frames.incoming.left - to.left
                    val outgoingX = frames.outgoing.left - from.left
                    val looks = routeMotionLooks(kind, motion.fraction)
                    if (kind.outgoingOnTop()) { place(front, incomingX, looks.incoming); place(outgoing, outgoingX, looks.outgoing) }
                    else { place(outgoing, outgoingX, looks.outgoing); place(front, incomingX, looks.incoming) }
                } else place(front, 0)
            }
        }
    }
}

private val BlockInput = Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

private val SheetOwnBack: @Composable (onBack: () -> Unit, content: @Composable () -> Unit) -> Unit = { onBack, content ->
    val owner = LocalView.current.findViewTreeNavigationEventDispatcherOwner()
    if (owner == null) content()
    else CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
        BackHandler(onBack = onBack)
        content()
    }
}
