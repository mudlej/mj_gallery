package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.LineMark
import com.mudlej.mjgallery.media.edit.MarkItem
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PlanePoint
import com.mudlej.mjgallery.media.edit.ShapeMark
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.StrokePoints
import com.mudlej.mjgallery.media.edit.TextMark
import kotlin.math.max
import kotlin.math.min

internal class MarkScreen(val fit: PreviewFit, val view: MarkView) {
    fun toSource(at: Offset): PlanePoint? = view.toSource(((at.x - fit.originX) / fit.scale).toDouble(), ((at.y - fit.originY) / fit.scale).toDouble())

    fun toScreen(x: Double, y: Double): Offset {
        val d = view.toDisplay(x, y)
        return Offset(fit.originX + d.x.toFloat() * fit.scale, fit.originY + d.y.toFloat() * fit.scale)
    }

    fun scale(at: PlanePoint): Float = fit.scale / view.sourceScale(at).toFloat()

    fun handles(mark: MarkItem, box: ImageRect): List<Offset> = if (mark !is LineMark) corners(box) else
        listOf(toScreen(mark.start.x.toDouble(), mark.start.y.toDouble()), toScreen(mark.end.x.toDouble(), mark.end.y.toDouble()))

    fun corners(box: ImageRect): List<Offset> = listOf(toScreen(box.left.toDouble(), box.top.toDouble()),
        toScreen(box.right.toDouble(), box.top.toDouble()), toScreen(box.right.toDouble(), box.bottom.toDouble()),
        toScreen(box.left.toDouble(), box.bottom.toDouble()))

    fun outline(mark: MarkItem): List<Pair<List<Offset>, Boolean>> = when (mark) {
        is LineMark -> listOf(listOf(toScreen(mark.start.x.toDouble(), mark.start.y.toDouble()), toScreen(mark.end.x.toDouble(), mark.end.y.toDouble())) to false)
        is ShapeMark -> if (mark.shape == EditShape.RECTANGLE) listOf(corners(mark.frame) to true) else listOf(List(ELLIPSE_POINTS) { i ->
            val a = 2 * Math.PI * i / ELLIPSE_POINTS
            val f = mark.frame
            toScreen((f.left + f.right) / 2.0 + f.width / 2.0 * Math.cos(a), (f.top + f.bottom) / 2.0 + f.height / 2.0 * Math.sin(a))
        } to true)
        else -> emptyList()
    }

    private companion object {
        const val ELLIPSE_POINTS = 72
    }
}

private class LiveMark(val lines: List<Pair<List<Offset>, Boolean>>, val color: Color, val width: Float, val alpha: Float) {
    var id: Long? = null
    var kept = false
}

private sealed interface Gesture {
    data class Resize(val corner: Int) : Gesture
    data object Move : Gesture
    data object Draw : Gesture
    data object Shape : Gesture
    data object Tap : Gesture
}

@Composable
internal fun MarkupOverlay(markup: MarkupState, display: PixelSize, crop: EditCrop) {
    val zoom = LocalZoomView.current
    val preview by markup.model.preview.collectAsState()
    val pending = remember { mutableStateListOf<LiveMark>() }
    var live by remember { mutableStateOf<LiveMark?>(null) }
    LaunchedEffect(preview, pending.size, markup.recipe.marks) {
        val shown = preview?.recipe?.marks.orEmpty()
        val kept = markup.recipe.marks
        pending.forEach { mark -> if (kept.any { it.id == mark.id }) mark.kept = true }
        pending.removeAll { mark -> mark.id != null && (shown.any { it.id == mark.id } || mark.kept && kept.none { it.id == mark.id }) }
    }
    val accent = MaterialTheme.colorScheme.primary
    val selected = markup.selected
    val selectedName = selected?.let { itemName(markup, it, markup.recipe.marks.indexOf(it) + 1) }
    val description = selectedName?.let { stringResource(R.string.editor_mark_selected, it) } ?: stringResource(R.string.editor_mark_overlay)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val fit = with(density) {
            zoomedFit(previewFit(Size(width, height), display, crop, PREVIEW_INSET.toPx()), crop, previewWindow(width, height, false), zoom)
        }
        val screen = MarkScreen(fit, markup.view)
        val current by rememberUpdatedState(markup)
        val currentScreen by rememberUpdatedState(screen)
        val handle = with(density) { HANDLE.toPx() }
        Canvas(Modifier.fillMaxSize().clipToBounds().testTag("editor-markup-overlay").semantics { contentDescription = description }
            .pointerInput(Unit) {
                markupGestures({ current }, { currentScreen }, handle, onLive = { live = it }, pending)
            }) {
            val visible = fit.screen(crop)
            clipRect(visible.left, visible.top, visible.right, visible.bottom) {
                for (mark in pending + listOfNotNull(live)) {
                    for ((points, closed) in mark.lines) {
                        if (points.isEmpty()) continue
                        val path = Path().apply {
                            moveTo(points[0].x, points[0].y)
                            if (points.size == 1) lineTo(points[0].x + 0.01f, points[0].y)
                            for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
                            if (closed) close()
                        }
                        drawPath(path, mark.color, alpha = mark.alpha, style = Stroke(mark.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
            }
            val box = selected?.let(markup::box) ?: return@Canvas
            if (selected is LineMark) {
                for (end in screen.handles(selected, box)) {
                    drawCircle(Color.Black, 9.dp.toPx(), end, style = Stroke(5.dp.toPx()))
                    drawCircle(Color.White, 9.dp.toPx(), end, style = Stroke(2.5.dp.toPx()))
                }
                return@Canvas
            }
            val corners = screen.corners(box)
            val outline = Path().apply {
                moveTo(corners[0].x, corners[0].y)
                corners.drop(1).forEach { lineTo(it.x, it.y) }
                close()
            }
            drawPath(outline, Color.Black.copy(alpha = 0.6f), style = Stroke(3.dp.toPx()))
            drawPath(outline, accent, style = Stroke(1.5.dp.toPx()))
            for (corner in corners) {
                drawCircle(Color.Black, 9.dp.toPx(), corner)
                drawCircle(Color.White, 7.dp.toPx(), corner)
            }
        }
    }
}

private suspend fun PointerInputScope.markupGestures(markup: () -> MarkupState, screen: () -> MarkScreen, handle: Float,
    onLive: (LiveMark?) -> Unit, pending: MutableList<LiveMark>) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    down.consume()
    val m = markup()
    val s = screen()
    val start = s.toSource(down.position) ?: return@awaitEachGesture
    val selected = m.selected
    val box = selected?.let(m::box)
    val scale = s.scale(start)
    val onBody = when {
        box == null -> false
        selected is LineMark -> MarkupEdits.hit(m.recipe.copy(marks = listOf(selected)), m.picture, start, (handle / scale).toDouble()) { null } != null
        else -> start.x in box.left..box.right && start.y in box.top..box.bottom
    }
    val reach = if (selected != null && box != null && selected !is LineMark && onBody) {
        val corners = s.handles(selected, box)
        val shorter = min((corners[1] - corners[0]).getDistance(), (corners[2] - corners[1]).getDistance())
        min(handle, shorter / 4)
    } else handle
    val held = if (selected == null || box == null) -1 else s.handles(selected, box).indexOfFirst { (it - down.position).getDistance() <= reach }
    val gesture = when {
        held >= 0 -> Gesture.Resize(held)
        onBody -> Gesture.Move
        m.mode.freehand -> Gesture.Draw
        m.mode.dragged -> Gesture.Shape
        else -> Gesture.Tap
    }
    if (gesture == Gesture.Draw || gesture == Gesture.Shape) m.selectedId = null
    val screenPoints = mutableListOf(down.position)
    val sourcePoints = mutableListOf(ImagePoint(start.x.toFloat(), start.y.toFloat()))
    val width = m.width.of(m.mode)
    val strokeScreen = MarkLayout.widthPixels(width, m.picture) * scale
    val colour = Color(m.colour.argb)
    val alpha = if (m.mode == MarkupMode.HIGHLIGHTER) 0.5f else 1f
    var moved = false
    var last = start
    fun shape(end: PlanePoint): MarkItem? = when (m.mode) {
        MarkupMode.LINE, MarkupMode.ARROW -> LineMark(0, m.mode == MarkupMode.ARROW, sourcePoints.first(),
            ImagePoint(end.x.toFloat(), end.y.toFloat()), width, m.colour.argb)
        MarkupMode.RECTANGLE, MarkupMode.ELLIPSE -> ShapeMark(0, if (m.mode == MarkupMode.ELLIPSE) EditShape.ELLIPSE else EditShape.RECTANGLE,
            ImageRect(min(start.x, end.x).toFloat(), min(start.y, end.y).toFloat(), max(start.x, end.x).toFloat(), max(start.y, end.y).toFloat()),
            width, m.colour.argb)
        else -> null
    }
    fun update(at: Offset) {
        val point = s.toSource(at) ?: return
        last = point
        when (gesture) {
            is Gesture.Resize -> if (selected is LineMark) {
                val end = ImagePoint(point.x.toFloat(), point.y.toFloat())
                m.model.change { MarkupEdits.replaced(it, if (gesture.corner == 0) selected.copy(start = end) else selected.copy(end = end)) }
            } else {
                val from = box ?: return
                val fixed = when (gesture.corner) {
                    0 -> PlanePoint(from.right.toDouble(), from.bottom.toDouble())
                    1 -> PlanePoint(from.left.toDouble(), from.bottom.toDouble())
                    2 -> PlanePoint(from.left.toDouble(), from.top.toDouble())
                    else -> PlanePoint(from.right.toDouble(), from.top.toDouble())
                }
                val to = ImageRect(min(fixed.x, point.x).toFloat(), min(fixed.y, point.y).toFloat(), max(fixed.x, point.x).toFloat(),
                    max(fixed.y, point.y).toFloat())
                if (to.width >= MarkupEdits.MIN_SIZE || to.height >= MarkupEdits.MIN_SIZE) {
                    m.model.change { MarkupEdits.replaced(it, MarkupEdits.reframed(checkNotNull(selected), from, to)) }
                }
            }
            Gesture.Move -> m.model.change {
                MarkupEdits.replaced(it, MarkupEdits.moved(checkNotNull(selected), checkNotNull(box), (point.x - start.x).toFloat(),
                    (point.y - start.y).toFloat()))
            }
            Gesture.Draw -> {
                screenPoints += at
                sourcePoints += ImagePoint(point.x.toFloat(), point.y.toFloat())
                onLive(LiveMark(listOf(screenPoints.toList() to false), colour, strokeScreen, alpha))
            }
            Gesture.Shape -> shape(point)?.let { onLive(LiveMark(s.outline(it), colour, strokeScreen, 1f)) }
            Gesture.Tap -> Unit
        }
    }
    var cancelled = false
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: break
        if (event.changes.count { it.pressed } > 1) {
            cancelled = true
            break
        }
        if (!change.pressed) break
        if (!moved && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
        if (gesture == Gesture.Draw && !moved) {
            screenPoints += change.position
            s.toSource(change.position)?.let { sourcePoints += ImagePoint(it.x.toFloat(), it.y.toFloat()) }
        }
        if (moved) {
            change.consume()
            update(change.position)
        }
    }
    onLive(null)
    val tapped = if (moved || cancelled) null else {
        MarkupEdits.hit(m.recipe, m.picture, start, (handle / scale).toDouble()) { m.texts.extent(it) }?.takeUnless { m.mode.freehand && it is StrokeMark }
    }
    when {
        cancelled -> if (gesture is Gesture.Resize || gesture == Gesture.Move) {
            m.model.change { MarkupEdits.replaced(it, checkNotNull(selected)) }
            m.model.finishChange()
        }
        gesture is Gesture.Resize || gesture == Gesture.Move -> when {
            moved -> m.model.finishChange()
            tapped != null && tapped.id != selected?.id -> m.selectedId = tapped.id
            gesture == Gesture.Move && selected is TextMark -> m.text.open(selected, m.texts.bodies[selected.body]?.text.orEmpty())
        }
        gesture == Gesture.Draw && (moved || tapped == null && selected == null) -> {
            val spacing = (0.75f / scale).coerceAtLeast(0.25f)
            val points = MarkupEdits.thinned(sourcePoints, spacing).take(StrokePoints.MAX_POINTS)
            val drawn = LiveMark(listOf(screenPoints.toList() to false), colour, strokeScreen, alpha)
            pending += drawn
            val highlighter = m.mode == MarkupMode.HIGHLIGHTER
            val argb = m.colour.argb
            m.model.keepContent(StrokePoints.encode(points)) { hash ->
                if (hash == null) pending.remove(drawn)
                else drawn.id = m.add { id -> StrokeMark(id, highlighter, hash, StrokePoints.bounds(points), width, argb) }
            }
        }
        gesture == Gesture.Shape && moved -> {
            val mark = shape(last)
            val extent = mark?.let { MarkupEdits.box(it, m.picture, null) }
            if (mark != null && extent != null && max(extent.width, extent.height) >= MarkupEdits.MIN_SIZE) {
                val drawn = LiveMark(s.outline(mark), colour, strokeScreen, 1f)
                pending += drawn
                drawn.id = m.add(select = false) { id -> if (mark is LineMark) mark.copy(id = id) else (mark as ShapeMark).copy(id = id) }
            }
        }
        tapped != null -> m.selectedId = tapped.id
        selected != null -> m.selectedId = null
        m.mode == MarkupMode.TEXT -> m.text.open(null, at = sourcePoints.first())
    }
}

internal object MarkLayout {
    fun widthPixels(width: Float, picture: PixelSize): Float = width * min(picture.width, picture.height)
}

private val HANDLE = 24.dp
