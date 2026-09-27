package com.mudlej.mjgallery.integration

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.RootKey
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class RootSwipe(
    private val motion: RouteMotionState,
    private val scope: CoroutineScope,
    private val excluded: () -> Boolean = { false },
) {
    suspend fun PointerInputScope.detect(rtl: Boolean) {
        val slop = viewConfiguration.touchSlop
        val fling = 400.dp.toPx()
        val distance = 56.dp.toPx()
        val sign = if (rtl) -1f else 1f
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (excluded() || motion.outgoing != null || motion.swiping) return@awaitEachGesture
            val root = (motion.navigation.state.committed.singleOrNull() as? RootKey)?.destination ?: return@awaitEachGesture
            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var dx = 0f
            var dy = 0f
            var drag: Long? = null
            try { while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } > 1) {
                    drag?.let { settle(it, root, null, size.width) }
                    return@awaitEachGesture
                }
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                tracker.addPosition(change.uptimeMillis, change.position)
                if (!change.pressed) {
                    if (drag != null) {
                        val velocity = tracker.calculateVelocity().x * sign
                        settle(drag, root, rootSwipeTarget(root, motion.swipeOffset, velocity, size.width, fling, distance), size.width)
                    }
                    return@awaitEachGesture
                }
                val delta = change.positionChange()
                if (drag == null) {
                    if (change.isConsumed) return@awaitEachGesture
                    dx += delta.x
                    dy += delta.y
                    if (abs(dy) > slop && abs(dy) >= abs(dx)) return@awaitEachGesture
                    if (abs(dx) > slop && abs(dx) > abs(dy) * 2) {
                        drag = motion.navigation.beginSwipe() ?: return@awaitEachGesture
                        motion.dragOffset = rootSwipeOffset(root, (dx - delta.x) * sign, size.width)
                    }
                }
                if (drag != null) {
                    if (!motion.navigation.isCurrent(drag)) return@awaitEachGesture
                    motion.dragOffset = rootSwipeOffset(root, motion.swipeOffset + delta.x * sign, size.width)
                    change.consume()
                } else {
                    awaitPointerEvent(PointerEventPass.Final)
                    if (change.isConsumed) return@awaitEachGesture
                }
            } } catch (cancelled: CancellationException) {
                drag?.let { settle(it, root, null, size.width) }
                throw cancelled
            }
            drag?.let { settle(it, root, null, size.width) }
        }
    }

    private fun settle(id: Long, root: RootDestination, target: RootDestination?, width: Int) {
        if (!motion.navigation.releaseSwipe(id, target)) return
        val end = when {
            target == null -> 0f
            target.ordinal > root.ordinal -> -width.toFloat()
            else -> width.toFloat()
        }
        scope.launch {
            val start = motion.swipeOffset
            val fraction = if (width == 0) 0f else abs(end - start) / width
            val millis = (ROUTE_MOTION_MILLIS * fraction).toInt().coerceIn(220, ROUTE_MOTION_MILLIS)
            animate(start, end, animationSpec = routeMotionSpec(motion.animated, millis)) { value, _ ->
                if (motion.navigation.isCurrent(id)) motion.dragOffset = value
            }
            if (motion.navigation.isCurrent(id)) {
                motion.dragOffset = 0f
                motion.navigation.animationFinished(id)
            }
        }
    }
}
