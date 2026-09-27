package com.mudlej.mjgallery.integration

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavEntry
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.RootKey
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class RouteMotionKind { PUSH, POP, FORWARD, BACKWARD }

internal const val ROUTE_MOTION_MILLIS = 450
internal const val ROUTE_MOTION_PARALLAX = 0.25f
private val EmphasizedStart = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
private val EmphasizedEnd = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
internal val RouteMotionEasing = Easing { t ->
    if (t < 1f / 6f) 0.4f * EmphasizedStart.transform(t * 6f)
    else 0.4f + 0.6f * EmphasizedEnd.transform((t - 1f / 6f) * 1.2f)
}
internal fun routeMotionSpec(animated: Boolean, millis: Int = ROUTE_MOTION_MILLIS): AnimationSpec<Float> =
    if (animated) tween(millis, easing = RouteMotionEasing) else snap()

internal fun navContentKey(key: AppNavKey): Any =
    if (key is RootKey) RootContentKeys.getValue(key.destination) else NavEntry(key) {}.contentKey

internal fun routeMotionKind(from: List<AppNavKey>, to: List<AppNavKey>): RouteMotionKind? {
    if (from.isEmpty() || to.isEmpty() || from == to) return null
    val fromRoot = from.first() as? RootKey
    val toRoot = to.first() as? RootKey
    if (fromRoot != null && toRoot != null && fromRoot != toRoot) {
        if (from.size != 1 || to.size != 1) return null
        return if (toRoot.destination.ordinal > fromRoot.destination.ordinal) RouteMotionKind.FORWARD else RouteMotionKind.BACKWARD
    }
    if (to.size > from.size && to.subList(0, from.size) == from) return RouteMotionKind.PUSH
    if (to.size < from.size && from.subList(0, to.size) == to) return RouteMotionKind.POP
    return null
}

internal fun routeMotionOffsets(kind: RouteMotionKind, progress: Float, width: Int, rtl: Boolean): Pair<Int, Int> {
    val p = progress.coerceIn(0f, 1f)
    val (incoming, outgoing) = when (kind) {
        RouteMotionKind.PUSH -> width * (1 - p) to -width * ROUTE_MOTION_PARALLAX * p
        RouteMotionKind.POP -> -width * ROUTE_MOTION_PARALLAX * (1 - p) to width * p
        RouteMotionKind.FORWARD -> width * (1 - p) to -width * p
        RouteMotionKind.BACKWARD -> -width * (1 - p) to width * p
    }
    val sign = if (rtl) -1 else 1
    return (incoming * sign).roundToInt() to (outgoing * sign).roundToInt()
}

internal fun RouteMotionKind.outgoingOnTop() = this == RouteMotionKind.POP

internal fun rootSwipeTarget(
    current: RootDestination, offset: Float, velocity: Float, width: Int,
    flingVelocity: Float, distanceThreshold: Float,
): RootDestination? {
    if (width <= 0) return null
    val step = when {
        abs(velocity) >= flingVelocity -> when {
            velocity < 0 && offset < 0 -> 1
            velocity > 0 && offset > 0 -> -1
            else -> 0
        }
        offset <= -minOf(distanceThreshold, width / 2f) -> 1
        offset >= minOf(distanceThreshold, width / 2f) -> -1
        else -> 0
    }
    return if (step == 0) null else RootDestination.entries.getOrNull(current.ordinal + step)
}

internal fun rootSwipeOffset(current: RootDestination, offset: Float, width: Int): Float {
    val min = if (current.ordinal < RootDestination.entries.lastIndex) -width.toFloat() else 0f
    val max = if (current.ordinal > 0) width.toFloat() else 0f
    return offset.coerceIn(min, max)
}

@Stable
internal class RouteMotionState(val navigation: NavigationTransitionOwner) {
    var animated = true
    val progress = Animatable(1f)
    private var prepared by mutableStateOf<Long?>(null)
    val fraction: Float get() = if (prepared == transition?.id) progress.value else 0f
    var dragOffset by mutableFloatStateOf(0f)
    private val transition get() = navigation.state.transition
    val displayed by derivedStateOf { navigation.state.shown.lastOrNull()?.let(::navContentKey) }
    val outgoing by derivedStateOf {
        transition?.takeUnless { it.swipe || it.phase == NavigationPhase.REMOVING }
            ?.from?.lastOrNull()?.let(::navContentKey)
    }
    val kind get() = transition?.kind
    val swipeRoot get() = transition?.takeIf {
        it.swipe && (it.phase == NavigationPhase.DRAGGING || it.phase == NavigationPhase.SETTLING)
    }
        ?.from?.singleOrNull()?.let { (it as RootKey).destination }
    val swiping get() = swipeRoot != null
    val swipeOffset get() = if (swiping) dragOffset else 0f
    val moving get() = outgoing != null || swiping
    val neighbors by derivedStateOf {
        val root = swipeRoot
        val step = when { swipeOffset < 0f -> 1; swipeOffset > 0f -> -1; else -> 0 }
        val neighbor = root?.takeIf { step != 0 }?.let { RootDestination.entries.getOrNull(it.ordinal + step) }
        RootContentKeySets[neighbor] ?: emptySet()
    }

    suspend fun prepare(id: Long) {
        if (prepared == id) return
        progress.snapTo(0f)
        prepared = id
    }
}

private val RootContentKeys = RootDestination.entries.associateWith { NavEntry(RootKey(it)) {}.contentKey }
private val RootContentKeySets = RootContentKeys.mapValues { setOf(it.value) }
private val RootDestinationsByContent = RootContentKeys.entries.associate { it.value to it.key }

internal fun isRootContent(key: Any?) = key in RootDestinationsByContent

internal fun rootOfContent(key: Any?): RootDestination? = RootDestinationsByContent[key]

internal data class RouteMotionFrames(val incoming: IntRect, val outgoing: IntRect)

internal fun routeMotionFrames(
    kind: RouteMotionKind, progress: Float, from: IntRect, to: IntRect, rtl: Boolean,
): RouteMotionFrames {
    val width = if (kind == RouteMotionKind.POP) from.width else to.width
    val (incomingX, outgoingX) = routeMotionOffsets(kind, progress, width, rtl)
    return RouteMotionFrames(to.translate(IntOffset(incomingX, 0)), from.translate(IntOffset(outgoingX, 0)))
}

internal fun RouteMotionState.rootChromeFrame(bounds: Map<Any, IntRect>, rtl: Boolean): Pair<Int, IntRect?> {
    val motion = kind
    val out = outgoing
    if (out == null || motion == null || motion == RouteMotionKind.FORWARD || motion == RouteMotionKind.BACKWARD) return 0 to null
    val from = bounds[out] ?: return 0 to null
    val to = bounds[displayed] ?: return 0 to null
    val frames = routeMotionFrames(motion, fraction, from, to, rtl)
    return when {
        isRootContent(out) -> (frames.outgoing.left - from.left) to frames.incoming
        isRootContent(displayed) -> (frames.incoming.left - to.left) to frames.outgoing
        else -> 0 to null
    }
}
