package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.HideArea
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PlanePoint
import kotlin.math.hypot
import kotlin.math.roundToInt

@Composable
internal fun HideOverlay(state: EditorState, display: PixelSize, crop: EditCrop, stage: HideStage) {
    val source = state.source ?: return
    val recipe = state.recipe ?: return
    val upright = PixelSize(source.width, source.height)
    val zoom = LocalZoomView.current
    val current by rememberUpdatedState(stage)
    val currentRecipe by rememberUpdatedState(recipe)
    val currentZoom by rememberUpdatedState(zoom)
    val accent = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize().clipToBounds().testTag("editor-hide-overlay").pointerInput(display) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val shown = currentRecipe
            val fit = cropStageFit(size.width.toFloat(), size.height.toFloat(), display, currentZoom)
            val place = HidePlacement(upright, shown, fit)
            val chosen = current.selected
            val handle = chosen?.let { area ->
                place.handles(HideAreas.display(area, upright, shown)).entries
                    .filter { distance(it.value, down.position) <= HANDLE_REACH.toPx() }.minByOrNull { distance(it.value, down.position) }?.key
            }
            val target = if (handle != null) chosen else areaAt(shown.hides, place, upright, shown, down.position)
            if (target != null && target.id != chosen?.id) current.onSelect(target.id)
            val start = place.display(down.position.x, down.position.y) ?: return@awaitEachGesture
            val slop = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                if (currentEvent.changes.count { it.pressed } == 1) change.consume()
            }
            if (slop == null) {
                if (target == null && currentEvent.changes.none { it.pressed }) current.onSelect(null)
                return@awaitEachGesture
            }
            if (currentEvent.changes.count { it.pressed } > 1) return@awaitEachGesture
            if (target == null) {
                val id = current.actions.nextId() ?: return@awaitEachGesture
                val choice = current.choice
                try {
                    fun span(position: Offset) {
                        val at = place.display(position.x, position.y) ?: return
                        current.actions.draw(id, choice, start.x, start.y, at.x, at.y)
                    }
                    span(slop.position)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == slop.id } ?: break
                        if (!change.pressed || event.changes.count { it.pressed } > 1) break
                        change.consume()
                        span(change.position)
                    }
                } finally {
                    current.actions.done()
                    current.onSelect(id)
                }
                return@awaitEachGesture
            }
            val grip = handle ?: CropHandle.MOVE
            grip.edge?.let { current.onEdge(it) }
            try {
                fun follow(position: Offset) {
                    val at = place.display(position.x, position.y) ?: return
                    current.actions.drag(target.id, grip, (at.x - start.x).toFloat(), (at.y - start.y).toFloat())
                }
                follow(slop.position)
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == slop.id } ?: break
                    if (!change.pressed || event.changes.count { it.pressed } > 1) break
                    change.consume()
                    follow(change.position)
                }
            } finally {
                current.actions.done()
            }
        }
    }) {
        val fit = cropStageFit(size.width, size.height, display, zoom)
        val place = HidePlacement(upright, recipe, fit)
        drawOutside(fit.screen(crop), fit.screen(EditCrop(0, 0, display.width, display.height)))
        for (area in recipe.hides) {
            val chosen = area.id == stage.selected?.id
            outline(place.outline(area), if (chosen) accent else Color.White, if (chosen) 2.5.dp.toPx() else 1.5.dp.toPx())
        }
        stage.selected?.let { area ->
            val handles = place.handles(HideAreas.display(area, upright, recipe))
            if (stage.placing) stage.edge.side().let { (a, b) ->
                val from = handles.getValue(a)
                val to = handles.getValue(b)
                drawLine(accent, Offset(from.x.toFloat(), from.y.toFloat()), Offset(to.x.toFloat(), to.y.toFloat()), 4.dp.toPx())
            }
            handles.values.forEach { point ->
                val centre = Offset(point.x.toFloat(), point.y.toFloat())
                drawCircle(Color.Black, 7.dp.toPx(), centre)
                drawCircle(Color.White, 5.dp.toPx(), centre)
            }
        }
    }
}

private fun areaAt(hides: List<HideArea>, place: HidePlacement, upright: PixelSize, recipe: com.mudlej.mjgallery.media.edit.EditRecipe,
    point: Offset): HideArea? {
    val at = place.display(point.x, point.y) ?: return null
    val source = EditGeometry.toSource(at.x, at.y, upright.width, upright.height, recipe.orientation)
    return hides.lastOrNull { area ->
        val f = area.frame
        if (area.shape == EditShape.RECTANGLE) source.x in f.left..f.right && source.y in f.top..f.bottom else {
            val u = (source.x - (f.left + f.right) / 2) / (f.width / 2)
            val v = (source.y - (f.top + f.bottom) / 2) / (f.height / 2)
            u * u + v * v <= 1
        }
    }
}

private fun distance(point: PlanePoint, offset: Offset) = hypot(point.x - offset.x, point.y - offset.y)

private val CropHandle.edge: CropEdge? get() = when (this) {
    CropHandle.LEFT -> CropEdge.LEFT
    CropHandle.RIGHT -> CropEdge.RIGHT
    CropHandle.TOP -> CropEdge.TOP
    CropHandle.BOTTOM -> CropEdge.BOTTOM
    else -> null
}

private fun CropEdge.side(): Pair<CropHandle, CropHandle> = when (this) {
    CropEdge.LEFT -> CropHandle.TOP_LEFT to CropHandle.BOTTOM_LEFT
    CropEdge.RIGHT -> CropHandle.TOP_RIGHT to CropHandle.BOTTOM_RIGHT
    CropEdge.TOP -> CropHandle.TOP_LEFT to CropHandle.TOP_RIGHT
    CropEdge.BOTTOM -> CropHandle.BOTTOM_LEFT to CropHandle.BOTTOM_RIGHT
}

private fun DrawScope.drawOutside(crop: androidx.compose.ui.geometry.Rect, image: androidx.compose.ui.geometry.Rect) {
    val scrim = Color.Black.copy(alpha = 0.5f)
    drawRect(scrim, Offset(image.left, image.top), Size(image.width, crop.top - image.top))
    drawRect(scrim, Offset(image.left, crop.bottom), Size(image.width, image.bottom - crop.bottom))
    drawRect(scrim, Offset(image.left, crop.top), Size(crop.left - image.left, crop.height))
    drawRect(scrim, Offset(crop.right, crop.top), Size(image.right - crop.right, crop.height))
    drawRect(Color.White.copy(alpha = 0.7f), crop.topLeft, crop.size, style = Stroke(1.dp.toPx()))
}

private fun DrawScope.outline(points: List<PlanePoint>, color: Color, width: Float) {
    if (points.isEmpty()) return
    val path = Path().apply {
        moveTo(points[0].x.toFloat(), points[0].y.toFloat())
        for (point in points.drop(1)) lineTo(point.x.toFloat(), point.y.toFloat())
        close()
    }
    drawPath(path, Color.Black.copy(alpha = 0.6f), style = Stroke(width + 2.dp.toPx()))
    drawPath(path, color, style = Stroke(width))
}

@Composable
internal fun HideRulers(state: EditorState, display: PixelSize, stage: HideStage) {
    val source = state.source ?: return
    val recipe = state.recipe ?: return
    val area = stage.selected ?: return
    val upright = PixelSize(source.width, source.height)
    val rect = HideAreas.display(area, upright, recipe)
    val bounds = EditGeometry.displaySize(upright.width, upright.height, recipe.orientation)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val fit = with(density) {
                cropStageFit(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), display, LocalZoomView.current)
            }
            val image = fit.screen(EditCrop(0, 0, display.width, display.height))
            val band = with(density) { RULER_BAND.toPx() }
            val below = minOf(image.bottom, constraints.maxHeight - band)
            val beside = minOf(image.right, constraints.maxWidth - band)
            val reach = with(density) { (RULER_BAND / 2).toPx() }
            val actions = { start: CropEdge, end: CropEdge -> RulerActions(
                onMove = { isEnd, value -> stage.actions.edge(area.id, if (isEnd) end else start, value.roundToInt()) },
                onStep = { isEnd, direction -> stage.actions.nudge(area.id, if (isEnd) end else start, direction) },
                onDone = stage.actions::done,
                onSelect = { isEnd -> stage.onEdge(if (isEnd) end else start) },
            ) }
            RangeRuler(vertical = false, range = bounds.width.toFloat(), start = rect.left.toFloat(), end = rect.right.toFloat(),
                trackStart = image.left, trackLength = image.width,
                startThumb = thumb(CropEdge.LEFT, rect.left), endThumb = thumb(CropEdge.RIGHT, rect.right),
                selectedEnd = when (stage.edge) { CropEdge.LEFT -> false; CropEdge.RIGHT -> true; else -> null },
                actions = actions(CropEdge.LEFT, CropEdge.RIGHT),
                modifier = Modifier.offset { IntOffset(0, below.roundToInt()) }
                    .width(with(density) { minOf(image.right + reach, beside + band).toDp() }).height(RULER_BAND).testTag("editor-hide-horizontal"))
            RangeRuler(vertical = true, range = bounds.height.toFloat(), start = rect.top.toFloat(), end = rect.bottom.toFloat(),
                trackStart = image.top, trackLength = image.height,
                startThumb = thumb(CropEdge.TOP, rect.top), endThumb = thumb(CropEdge.BOTTOM, rect.bottom),
                selectedEnd = when (stage.edge) { CropEdge.TOP -> false; CropEdge.BOTTOM -> true; else -> null },
                actions = actions(CropEdge.TOP, CropEdge.BOTTOM),
                modifier = Modifier.offset { IntOffset(beside.roundToInt(), 0) }
                    .width(RULER_BAND).height(with(density) { minOf(image.bottom, below).toDp() }).testTag("editor-hide-vertical"))
        }
    }
}

@Composable
private fun thumb(edge: CropEdge, value: Int) = RulerThumb(edge.label(),
    pluralStringResource(R.plurals.editor_pixels, value, integerFormat().format(value)), "editor-hide-ruler-${edge.name}")

private val HANDLE_REACH = 24.dp
