package com.mudlej.mjgallery.integration

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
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

internal const val ROUTE_MOTION_MILLIS = 250
internal const val ROOT_SWITCH_MILLIS = 200
internal const val SWIPE_SETTLE_MIN_MILLIS = 180
internal const val SWIPE_SETTLE_MAX_MILLIS = 300
internal val RouteMotionEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
internal fun routeMotionSpec(animated: Boolean, millis: Int = ROUTE_MOTION_MILLIS): AnimationSpec<Float> =
    if (animated) tween(millis, easing = RouteMotionEasing) else snap()
internal fun routeMotionMillis(kind: RouteMotionKind) =
    if (kind == RouteMotionKind.FORWARD || kind == RouteMotionKind.BACKWARD) ROOT_SWITCH_MILLIS else ROUTE_MOTION_MILLIS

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
        RouteMotionKind.PUSH -> 0.03f * (1 - p) to 0f
        RouteMotionKind.POP -> 0f to 0.03f * p
        RouteMotionKind.FORWARD -> 0.02f * (1 - p) to 0f
        RouteMotionKind.BACKWARD -> -0.02f * (1 - p) to 0f
    }
    val sign = if (rtl) -1 else 1
    return (incoming * width * sign).roundToInt() to (outgoing * width * sign).roundToInt()
}

internal data class RouteLayerLook(val alpha: Float = 1f)

internal data class RouteMotionLooks(val incoming: RouteLayerLook, val outgoing: RouteLayerLook)

internal fun routeMotionLooks(kind: RouteMotionKind, progress: Float): RouteMotionLooks {
    val p = progress.coerceIn(0f, 1f)
    return when (kind) {
        RouteMotionKind.PUSH, RouteMotionKind.FORWARD, RouteMotionKind.BACKWARD -> RouteMotionLooks(RouteLayerLook(p), RouteLayerLook())
        RouteMotionKind.POP -> RouteMotionLooks(RouteLayerLook(), RouteLayerLook(1f - p))
    }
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

internal data class RootChromeFrame(val cover: IntRect? = null, val coverAlpha: Float = 0f)

internal fun RouteMotionState.rootChromeFrame(bounds: Map<Any, IntRect>): RootChromeFrame {
    val motion = kind
    val out = outgoing
    if (out == null || motion == null || motion == RouteMotionKind.FORWARD || motion == RouteMotionKind.BACKWARD) return RootChromeFrame()
    val looks = routeMotionLooks(motion, fraction)
    val (cover, alpha) = when {
        isRootContent(out) -> bounds[displayed] to looks.incoming.alpha
        isRootContent(displayed) -> bounds[out] to looks.outgoing.alpha
        else -> null to 0f
    }
    return if (cover == null || alpha <= 0f) RootChromeFrame() else RootChromeFrame(cover, alpha)
}
