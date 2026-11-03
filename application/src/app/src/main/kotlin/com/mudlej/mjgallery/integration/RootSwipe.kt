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
import kotlinx.coroutines.Job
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
            if (excluded() || motion.outgoing != null) return@awaitEachGesture
            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var dx = 0f
            var dy = 0f
            var grip: Pair<Long, RootDestination>? = null
            settling?.let { (id, job) ->
                val root = motion.swipeRoot
                if (root != null && motion.navigation.regrabSwipe(id)) {
                    job.cancel()
                    settling = null
                    grip = id to root
                }
            }
            try { while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } > 1) {
                    grip?.let { settle(it, null, size.width) }
                    return@awaitEachGesture
                }
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                tracker.addPosition(change.uptimeMillis, change.position)
                val held = grip
                if (!change.pressed) {
                    if (held != null) {
                        change.consume()
                        val velocity = tracker.calculateVelocity().x * sign
                        settle(held, rootSwipeTarget(held.second, motion.swipeOffset, velocity, size.width, fling, distance), size.width)
                    }
                    return@awaitEachGesture
                }
                val delta = change.positionChange()
                if (held == null) {
                    if (change.isConsumed || motion.outgoing != null) return@awaitEachGesture
                    dx += delta.x
                    dy += delta.y
                    if (abs(dy) > slop && abs(dy) >= abs(dx)) return@awaitEachGesture
                    if (abs(dx) > slop && abs(dx) > abs(dy) * 2) {
                        val transition = motion.navigation.state.transition
                        val current = (motion.navigation.state.committed.singleOrNull() as? RootKey)?.destination
                        if (current == null && transition == null) return@awaitEachGesture
                        val id = current?.let { motion.navigation.beginSwipe() }
                        if (id != null) {
                            grip = id to current
                            motion.dragOffset = rootSwipeOffset(current, (dx - delta.x) * sign, size.width)
                        }
                    }
                }
                val active = grip
                if (active != null) {
                    if (!motion.navigation.isCurrent(active.first)) return@awaitEachGesture
                    motion.dragOffset = rootSwipeOffset(active.second, motion.swipeOffset + delta.x * sign, size.width)
                    change.consume()
                } else {
                    awaitPointerEvent(PointerEventPass.Final)
                    if (change.isConsumed) return@awaitEachGesture
                }
            } } catch (cancelled: CancellationException) {
                grip?.let { settle(it, null, size.width) }
                throw cancelled
            }
            grip?.let { settle(it, null, size.width) }
        }
    }

    private var settling: Pair<Long, Job>? = null

    private fun settle(grip: Pair<Long, RootDestination>, target: RootDestination?, width: Int) {
        val (id, root) = grip
        if (!motion.navigation.releaseSwipe(id, target)) return
        val end = when {
            target == null -> 0f
            target.ordinal > root.ordinal -> -width.toFloat()
            else -> width.toFloat()
        }
        settling = id to scope.launch {
            val start = motion.swipeOffset
            val fraction = if (width == 0) 0f else abs(end - start) / width
            val millis = (SWIPE_SETTLE_MAX_MILLIS * fraction).toInt().coerceIn(SWIPE_SETTLE_MIN_MILLIS, SWIPE_SETTLE_MAX_MILLIS)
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
