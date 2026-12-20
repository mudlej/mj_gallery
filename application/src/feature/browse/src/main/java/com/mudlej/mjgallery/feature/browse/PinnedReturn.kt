package com.mudlej.mjgallery.feature.browse

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import com.mudlej.mjgallery.design.MjHeaderScroll
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.PinScope
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

@Stable
class PinnedReturnTarget(val requestId: String, val key: MediaKey) {
    var tile by mutableStateOf<LayoutCoordinates?>(null)
    var body by mutableStateOf<LayoutCoordinates?>(null)
    var placed by mutableStateOf(false)
        private set

    fun place() {
        placed = true
    }
}

internal class PinnedReturn(val target: PinnedReturnTarget?, val glowKey: MediaKey?)

@Composable
internal fun rememberPinnedReturnAnchor(target: PinnedReturnTarget?, assign: (PinnedReturnTarget, LayoutCoordinates) -> Unit): Modifier {
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val currentTarget = rememberUpdatedState(target)
    val currentAssign = rememberUpdatedState(assign)
    if (target != null) SideEffect { placed[0]?.takeIf { it.isAttached }?.let { assign(target, it) } }
    return remember {
        Modifier.onPlaced { coordinates ->
            placed[0] = coordinates
            currentTarget.value?.let { currentAssign.value(it, coordinates) }
        }
    }
}

internal fun ViewerReturnRequest.pinnedIn(scope: PinScope?): Boolean =
    scope != null && (collection.membership as? MediaCollectionMembership.Pinned)?.scope == scope

@Composable
internal fun rememberPinnedReturn(
    viewerReturn: ViewerReturnRequest?,
    scope: PinScope?,
    strip: PinnedStripState,
    terminal: Boolean,
    gridCollection: MediaCollection,
    onGridReturn: (ViewerReturnRequest) -> Unit,
    onPlaced: (ViewerReturnReceipt) -> Unit,
): PinnedReturn {
    var target by remember { mutableStateOf<PinnedReturnTarget?>(null) }
    var glow by remember { mutableStateOf<Pair<String, MediaKey>?>(null) }
    val currentStrip by rememberUpdatedState(strip)
    val currentTerminal by rememberUpdatedState(terminal)
    val currentCollection by rememberUpdatedState(gridCollection)
    val currentGridReturn by rememberUpdatedState(onGridReturn)
    val currentPlaced by rememberUpdatedState(onPlaced)
    LaunchedEffect(viewerReturn?.id, scope) {
        target = null
        val request = viewerReturn?.takeIf { it.pinnedIn(scope) } ?: return@LaunchedEffect
        val key = request.position.key
        val loaded = snapshotFlow { currentStrip.takeIf { it.scope == scope && it.current } }.filterNotNull().first()
        if (loaded.items.none { it.key == key }) {
            currentGridReturn(request.copy(collection = currentCollection))
            return@LaunchedEffect
        }
        val pending = PinnedReturnTarget(request.id, key)
        target = pending
        val placed = snapshotFlow {
            when {
                pending.placed -> true
                currentTerminal || currentStrip.let { it.scope == scope && it.current && it.items.none { tile -> tile.key == key } } -> false
                else -> null
            }
        }.filterNotNull().first()
        target = null
        if (placed) {
            glow = request.id to key
            currentPlaced(ViewerReturnReceipt(request.id, ViewerReturnOutcome.PLACED))
        } else currentGridReturn(request.copy(collection = currentCollection))
    }
    LaunchedEffect(glow) {
        if (glow == null) return@LaunchedEffect
        animate(0f, 1f, animationSpec = tween(RETURN_SWEEP_MILLIS)) { _, _ -> }
        glow = null
    }
    return PinnedReturn(target, glow?.second)
}

@Composable
internal fun PinnedReturnEffect(
    target: PinnedReturnTarget,
    gridState: LazyListState,
    headerScroll: MjHeaderScroll?,
    visibleBottomPx: Int,
    marginPx: Int,
    ready: () -> Boolean,
    onScrolledToTop: () -> Unit,
) {
    val currentReady by rememberUpdatedState(ready)
    val currentScrolled by rememberUpdatedState(onScrolledToTop)
    val currentBottom by rememberUpdatedState(visibleBottomPx)
    LaunchedEffect(target, gridState, headerScroll) {
        val pending = target
        snapshotFlow { currentReady() && !gridState.isScrollInProgress }.first { it }
        headerScroll?.let { it.onPostScroll(Offset.Zero, Offset(0f, it.heightPx), NestedScrollSource.UserInput) }
        gridState.scrollToItem(0)
        currentScrolled()
        val (body, tile) = snapshotFlow {
            val body = pending.body?.takeIf { it.isAttached }
            val tile = pending.tile?.takeIf { it.isAttached }
            if (body == null || tile == null) null else body to tile
        }.filterNotNull().first()
        withFrameNanos { }
        if (!body.isAttached || !tile.isAttached) return@LaunchedEffect
        val below = body.localBoundingBoxOf(tile, clipBounds = false).bottom + marginPx - currentBottom
        if (below > 0f && headerScroll != null) {
            headerScroll.onPreScroll(Offset(0f, -minOf(below, headerScroll.heightPx - 1f)), NestedScrollSource.UserInput)
        }
        pending.place()
    }
}
