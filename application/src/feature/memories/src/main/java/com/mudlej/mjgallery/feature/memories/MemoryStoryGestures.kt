package com.mudlej.mjgallery.feature.memories

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val DismissDistance = 120.dp
private val DismissVelocity = 900.dp
private const val DISMISS_MILLIS = 150
private const val MIN_SCALE = 0.9f

@Stable
internal class StoryGestureState {
    var offset by mutableFloatStateOf(0f)
        private set
    var extent by mutableFloatStateOf(1f)
    var holding by mutableStateOf(false)
        private set
    var dismissed by mutableStateOf(false)
        private set
    private var settle: Job? = null

    val fraction: Float get() = (offset / (extent * 0.5f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    val scale: Float get() = 1f - (1f - MIN_SCALE) * fraction

    fun hold(active: Boolean) { holding = active }

    fun dragTo(value: Float) {
        settle?.cancel()
        offset = value.coerceAtLeast(0f)
    }

    fun release(scope: CoroutineScope, dismiss: Boolean, onSettled: (dismissed: Boolean) -> Unit) {
        settle?.cancel()
        settle = scope.launch {
            if (dismiss) {
                dismissed = true
                animate(offset, extent, animationSpec = tween(DISMISS_MILLIS)) { value, _ -> offset = value }
            } else {
                animate(offset, 0f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) { value, _ -> offset = value }
            }
            onSettled(dismiss)
        }
    }
}

internal class StoryGestureActions(
    val previous: () -> Unit,
    val next: () -> Unit,
    val holdStarted: () -> Unit,
    val holdEnded: () -> Unit,
    val dragStarted: () -> Unit,
    val dragEnded: () -> Unit,
    val dismiss: () -> Unit,
)

internal fun Modifier.storyGestures(
    state: StoryGestureState,
    rtl: Boolean,
    scope: CoroutineScope,
    actions: () -> StoryGestureActions,
): Modifier = pointerInput(state, rtl) {
    val dismissDistance = DismissDistance.toPx()
    val dismissVelocity = DismissVelocity.toPx()
    awaitEachGesture {
        val down = awaitFirstDown()
        if (state.dismissed) return@awaitEachGesture
        val slop = viewConfiguration.touchSlop
        var tap: PointerInputChange? = null
        var drag = false
        val moved = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            var waiting = true
            while (waiting) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                when {
                    change == null || change.isConsumed -> waiting = false
                    !change.pressed -> {
                        tap = change
                        waiting = false
                    }
                    (change.position - down.position).getDistance() > slop -> {
                        val delta = change.position - down.position
                        drag = delta.y > abs(delta.x)
                        waiting = false
                    }
                }
            }
            true
        }
        val released = tap
        when {
            moved == null -> {
                state.hold(true)
                actions().holdStarted()
                try {
                    awaitRelease(down.id)
                } finally {
                    state.hold(false)
                    actions().holdEnded()
                }
            }
            released != null -> {
                released.consume()
                val startThird = if (rtl) released.position.x > size.width * 2f / 3f else released.position.x < size.width / 3f
                if (startThird) actions().previous() else actions().next()
            }
            drag -> {
                actions().dragStarted()
                var settling = false
                try {
                    val velocity = VelocityTracker()
                    var pressed = true
                    while (pressed) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                        if (change == null) {
                            pressed = false
                        } else {
                            velocity.addPosition(change.uptimeMillis, change.position)
                            pressed = change.pressed
                            if (pressed) {
                                change.consume()
                                state.dragTo(change.position.y - down.position.y)
                            }
                        }
                    }
                    val dismiss = state.offset > dismissDistance || velocity.calculateVelocity().y > dismissVelocity && state.offset > 0f
                    settling = true
                    state.release(scope, dismiss) { dismissed ->
                        if (dismissed) actions().dismiss() else actions().dragEnded()
                    }
                } finally {
                    if (!settling) {
                        state.dragTo(0f)
                        actions().dragEnded()
                    }
                }
            }
            else -> awaitRelease(down.id)
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitRelease(id: PointerId) {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: return
        if (!change.pressed) return
    }
}
