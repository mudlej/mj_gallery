package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import kotlin.math.sqrt

private fun LazyGridState.densityAnchor(
    layout: TimelineLocalLayout,
    centroid: Offset,
    generationIdentity: TimelineGenerationIdentity,
): TimelineReflowTarget? {
    val nearest = layoutInfo.visibleItemsInfo.mapNotNull { info ->
        layout.mediaAtSlot(info.index)
            ?.takeIf { timelineTileSaveableKey(it.media.key) == info.key }
            ?.let { item -> info to item }
    }.minByOrNull { (info, _) ->
        val dx = info.offset.x + info.size.width / 2f - centroid.x
        val dy = info.offset.y + info.size.height / 2f - centroid.y
        dx * dx + dy * dy
    } ?: return null
    return TimelineReflowTarget(
        TimelineViewportAnchor(
            nearest.second.position,
            nearest.second.presentationRevision,
            nearest.first.offset.y,
            generationIdentity,
        ),
        nearest.second.globalOrdinal,
    )
}

internal suspend fun PointerInputScope.detectTimelineGridZoom(
    configuration: () -> TimelineGridConfiguration,
    renderedColumns: () -> Int,
    maximumColumns: () -> Int,
    layout: () -> TimelineLocalLayout,
    gridState: LazyGridState,
    generationIdentity: TimelineGenerationIdentity,
    onScrollGestureStarted: () -> Unit,
    onPointerGestureFinished: () -> Unit,
    onStep: (Int, TimelineReflowTarget?) -> Long,
    onFinished: (TimelineGridProfile, Int, TimelineReflowTarget?, Long) -> Unit,
) = detectDiscreteGridZoom(
    profileAtStart = { configuration().profile },
    renderedColumns = renderedColumns,
    maximumColumns = maximumColumns,
    anchorAt = { centroid -> gridState.densityAnchor(layout(), centroid, generationIdentity) },
    gestureAllowed = { layout().generationMatches },
    onScrollGestureStarted = onScrollGestureStarted,
    onPointerGestureFinished = onPointerGestureFinished,
    onStep = onStep,
    onFinished = onFinished,
)

internal suspend fun <A> PointerInputScope.detectDiscreteGridZoom(
    profileAtStart: () -> TimelineGridProfile,
    renderedColumns: () -> Int,
    maximumColumns: () -> Int,
    anchorAt: (Offset) -> A?,
    gestureAllowed: () -> Boolean,
    onScrollGestureStarted: () -> Unit = {},
    onPointerGestureFinished: () -> Unit = {},
    onStep: (Int, A?) -> Long,
    onFinished: (TimelineGridProfile, Int, A?, Long) -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var pointerIds: List<PointerId>? = null
        var profile: TimelineGridProfile? = null
        var columns = 1
        var previousSpan = 0f
        var accumulatedScale = 1f
        var anchor: A? = null
        var generation: Long? = null
        var changed = false
        var singlePointerTravel = Offset.Zero
        var scrollGestureStarted = false

        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter(PointerInputChange::pressed)
            if (pointerIds == null && pressed.size == 1 && !scrollGestureStarted) {
                val change = pressed.single()
                singlePointerTravel += change.position - change.previousPosition
                if (singlePointerTravel != Offset.Zero) {
                    scrollGestureStarted = true
                    onScrollGestureStarted()
                }
            }
            if (pointerIds == null && pressed.size >= 2) {
                if (!gestureAllowed()) {
                    onPointerGestureFinished()
                    return@awaitEachGesture
                }
                val participants = pressed.take(2)
                pointerIds = participants.map(PointerInputChange::id)
                profile = profileAtStart()
                columns = renderedColumns()
                val centroid = participants.timelineCentroid()
                anchor = anchorAt(centroid)
                previousSpan = participants.timelineSpan(centroid)
                event.changes.forEach(PointerInputChange::consume)
                continue
            }
            val capturedIds = pointerIds
            if (capturedIds == null) {
                if (pressed.isEmpty()) {
                    onPointerGestureFinished()
                    return@awaitEachGesture
                }
                continue
            }
            event.changes.forEach(PointerInputChange::consume)
            val participants = capturedIds.map { id -> event.changes.firstOrNull { it.id == id } }
            if (participants.any { it?.pressed != true }) {
                if (changed) {
                    onFinished(
                        requireNotNull(profile),
                        minOf(columns, maximumColumns()),
                        anchor,
                        requireNotNull(generation),
                    )
                }
                onPointerGestureFinished()
                return@awaitEachGesture
            }

            val captured = participants.filterNotNull()
            if (!gestureAllowed()) {
                onPointerGestureFinished()
                return@awaitEachGesture
            }
            val centroid = captured.timelineCentroid()
            val span = captured.timelineSpan(centroid)
            if (previousSpan > 0f && span > 0f) accumulatedScale *= span / previousSpan
            previousSpan = span
            while (accumulatedScale >= 1.15f) {
                if (columns <= 2) {
                    accumulatedScale = 1f
                    break
                }
                accumulatedScale /= 1.15f
                columns -= 1
                generation = onStep(columns, anchor)
                changed = true
            }
            while (accumulatedScale <= 1f / 1.15f) {
                val maximum = maximumColumns()
                columns = minOf(columns, maximum)
                if (columns >= maximum || maximum < 2) {
                    accumulatedScale = 1f
                    break
                }
                accumulatedScale *= 1.15f
                columns += 1
                generation = onStep(columns, anchor)
                changed = true
            }
        }
    }
}

private fun List<PointerInputChange>.timelineCentroid(): Offset =
    fold(Offset.Zero) { total, change -> total + change.position } / size.toFloat()

private fun List<PointerInputChange>.timelineSpan(centroid: Offset): Float =
    fold(0f) { total, change ->
        val delta = change.position - centroid
        total + sqrt(delta.x * delta.x + delta.y * delta.y)
    } / size.toFloat()
