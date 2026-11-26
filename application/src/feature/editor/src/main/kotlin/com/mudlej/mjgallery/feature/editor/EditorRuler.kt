package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

internal class RulerThumb(val name: String, val state: String, val tag: String)

internal class RulerActions(
    val onMove: (end: Boolean, value: Float) -> Unit,
    val onStep: (end: Boolean, direction: Int) -> Unit,
    val onDone: () -> Unit,
    val onSelect: (end: Boolean) -> Unit,
)

@Composable
internal fun RangeRuler(
    vertical: Boolean, range: Float, start: Float, end: Float, trackStart: Float, trackLength: Float,
    startThumb: RulerThumb, endThumb: RulerThumb, selectedEnd: Boolean?, actions: RulerActions, modifier: Modifier = Modifier,
    marks: List<Pair<Float, Float>> = emptyList(),
) {
    val accent = MaterialTheme.colorScheme.primary
    val rail = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.26f)
    val length = trackLength.coerceAtLeast(1f)
    val startAt = trackStart + length * (start / range).coerceIn(0f, 1f)
    val endAt = trackStart + length * (end / range).coerceIn(0f, 1f)
    val geometry by rememberUpdatedState(RulerGeometry(range, trackStart, length, startAt, endAt))
    val current by rememberUpdatedState(actions)
    var focusedEnd by remember { mutableStateOf<Boolean?>(null) }
    var draggedEnd by remember { mutableStateOf<Boolean?>(null) }
    Box(modifier
        .pointerInput(vertical) {
            detectTapGestures(onTap = { point ->
                val g = geometry
                val at = if (vertical) point.y else point.x
                val target = g.nearest(at) ?: (at > (g.startAt + g.endAt) / 2)
                current.onSelect(target)
                if (abs(at - g.thumb(target)) > THUMB_REACH.toPx()) {
                    current.onMove(target, g.valueAt(at))
                    current.onDone()
                }
            })
        }
        .pointerInput(vertical) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val g = geometry
                val at = if (vertical) down.position.y else down.position.x
                val undecided = g.endAt - g.startAt < THUMB_OVERLAP.toPx() && abs(at - (g.startAt + g.endAt) / 2) <= THUMB_REACH.toPx()
                val slop = if (vertical) awaitVerticalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                    else awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                slop ?: return@awaitEachGesture
                val first = if (vertical) slop.position.y else slop.position.x
                val target = if (undecided) first > at else g.nearest(at) ?: (first > at)
                val grab = (at - g.thumb(target)).takeIf { abs(it) <= THUMB_REACH.toPx() } ?: 0f
                current.onSelect(target)
                draggedEnd = target
                try {
                    current.onMove(target, geometry.valueAt(first - grab))
                    drag(slop.id) { change ->
                        change.consume()
                        current.onMove(target, geometry.valueAt((if (vertical) change.position.y else change.position.x) - grab))
                    }
                } finally {
                    draggedEnd = null
                    current.onDone()
                }
            }
        }) {
        Canvas(Modifier.matchParentSize().clipToBounds()) {
            val cross = (if (vertical) size.width else size.height) / 2
            fun point(along: Float) = if (vertical) Offset(cross, along) else Offset(along, cross)
            drawLine(rail, point(trackStart), point(trackStart + length), TRACK.toPx(), StrokeCap.Round)
            marks.forEach { (from, to) ->
                drawLine(accent.copy(alpha = 0.45f), point(trackStart + length * (from / range).coerceIn(0f, 1f)),
                    point(trackStart + length * (to / range).coerceIn(0f, 1f)), TRACK.toPx())
            }
            drawLine(accent, point(startAt), point(endAt), TRACK.toPx())
            listOf(false to startAt, true to endAt).forEach { (isEnd, along) ->
                drawRulerThumb(point(along), vertical, if (selectedEnd == isEnd) accent else Color.White,
                    raised = draggedEnd == isEnd, focused = focusedEnd == isEnd)
            }
        }
        listOf(Triple(false, startThumb, start), Triple(true, endThumb, end)).forEach { (isEnd, thumb, value) ->
            val centre = if (isEnd) endAt else startAt
            Box(Modifier
                .offset {
                    val along = (centre - THUMB_REACH.toPx()).roundToInt()
                    if (vertical) IntOffset(0, along) else IntOffset(along, 0)
                }
                .then(if (vertical) Modifier.fillMaxWidth().height(THUMB_REACH * 2) else Modifier.fillMaxHeight().width(THUMB_REACH * 2))
                .testTag(thumb.tag)
                .onFocusChanged { focus ->
                    if (focus.isFocused) { focusedEnd = isEnd; current.onSelect(isEnd) } else if (focusedEnd == isEnd) focusedEnd = null
                }
                .onKeyEvent { event ->
                    val direction = when (event.key) {
                        if (vertical) Key.DirectionDown else Key.DirectionRight -> 1
                        if (vertical) Key.DirectionUp else Key.DirectionLeft -> -1
                        else -> return@onKeyEvent false
                    }
                    when (event.type) {
                        KeyEventType.KeyDown -> current.onStep(isEnd, direction)
                        KeyEventType.KeyUp -> current.onDone()
                    }
                    true
                }
                .focusable()
                .semantics {
                    contentDescription = thumb.name
                    stateDescription = thumb.state
                    progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..range)
                    setProgress { target ->
                        current.onSelect(isEnd)
                        current.onMove(isEnd, target.coerceIn(0f, range))
                        current.onDone()
                        true
                    }
                })
        }
    }
}

private class RulerGeometry(val range: Float, val trackStart: Float, val length: Float, val startAt: Float, val endAt: Float) {
    fun thumb(end: Boolean) = if (end) endAt else startAt

    fun valueAt(along: Float) = ((along - trackStart) / length * range).coerceIn(0f, range)

    fun nearest(along: Float): Boolean? {
        val toStart = abs(along - startAt)
        val toEnd = abs(along - endAt)
        return if (toStart == toEnd) null else toEnd < toStart
    }
}

private fun DrawScope.drawRulerThumb(centre: Offset, vertical: Boolean, color: Color, raised: Boolean, focused: Boolean) {
    val thick = (if (raised) 8.dp else 6.dp).toPx()
    val long = (if (raised) 26.dp else 22.dp).toPx()
    val halo = 3.dp.toPx()
    fun pill(grow: Float, paint: Color, stroke: Stroke? = null) {
        val size = if (vertical) Size(long + 2 * grow, thick + 2 * grow) else Size(thick + 2 * grow, long + 2 * grow)
        val radius = CornerRadius(minOf(size.width, size.height) / 2)
        val corner = Offset(centre.x - size.width / 2, centre.y - size.height / 2)
        if (stroke == null) drawRoundRect(paint, corner, size, radius) else drawRoundRect(paint, corner, size, radius, stroke)
    }
    pill(halo, Color.Black)
    pill(0f, color)
    if (focused) pill(halo + 2.dp.toPx(), Color.White, Stroke(2.dp.toPx()))
}

internal val RULER_BAND = 44.dp
private val THUMB_REACH = 24.dp
private val THUMB_OVERLAP = 12.dp
private val TRACK = 4.dp
