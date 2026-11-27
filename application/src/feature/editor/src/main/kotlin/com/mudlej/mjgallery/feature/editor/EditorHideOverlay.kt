package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.HideArea
import com.mudlej.mjgallery.media.edit.ImagePoint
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
    val paths = stage.actions.paths
    val painted = remember { mutableStateListOf<List<Offset>>() }
    var painting by remember { mutableStateOf<List<Offset>>(emptyList()) }
    LaunchedEffect(recipe.hides.mapNotNull { it.points }) { stage.actions.load(recipe) }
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
            val under = if (handle != null) chosen else areaAt(shown.hides, place, upright, shown, down.position, current.actions.paths)
            val brush = current.choice.shape == EditShape.STROKE
            val target = under?.takeUnless { brush && it.id != chosen?.id }
            if (target != null && target.id != chosen?.id) current.onSelect(target.id)
            val start = place.display(down.position.x, down.position.y) ?: return@awaitEachGesture
            val slop = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                if (currentEvent.changes.count { it.pressed } == 1) change.consume()
            }
            if (slop == null) {
                if (currentEvent.changes.none { it.pressed }) current.onSelect(under?.id)
                return@awaitEachGesture
            }
            if (currentEvent.changes.count { it.pressed } > 1) return@awaitEachGesture
            if (target == null && brush) {
                val choice = current.choice
                val shownSize = EditGeometry.displaySize(upright.width, upright.height, shown.orientation)
                val points = ArrayList<ImagePoint>()
                val screen = ArrayList<Offset>()
                fun add(position: Offset) {
                    val at = place.display(position.x, position.y) ?: return
                    val source = EditGeometry.toSource(at.x.coerceIn(0.0, shownSize.width.toDouble()), at.y.coerceIn(0.0, shownSize.height.toDouble()),
                        upright.width, upright.height, shown.orientation)
                    points += ImagePoint(source.x.toFloat(), source.y.toFloat())
                    screen += position
                    painting = screen.toList()
                }
                current.onSelect(null)
                try {
                    add(down.position)
                    add(slop.position)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == slop.id } ?: break
                        if (!change.pressed || event.changes.count { it.pressed } > 1) break
                        change.consume()
                        add(change.position)
                    }
                } finally {
                    val drawn = painting
                    painting = emptyList()
                    if (points.isNotEmpty()) {
                        painted += drawn
                        val radius = HideAreas.BRUSH * minOf(upright.width, upright.height) / 2
                        current.actions.brush(points, maxOf(0.75f / fit.scale, radius / 8), choice) { painted.remove(drawn) }
                    }
                }
                return@awaitEachGesture
            }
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
        val band = HideAreas.BRUSH * minOf(upright.width, upright.height) * fit.scale
        for (stroke in painted + listOf(painting)) band(stroke, band)
        for (area in recipe.hides) {
            val chosen = area.id == stage.selected?.id
            val path = area.points?.let { paths[it] }
            if (path != null) outline(place.path(area, path), Color.White, 1.5.dp.toPx(), closed = false)
            if (path == null || chosen) outline(place.outline(area), if (chosen) accent else Color.White, if (chosen) 2.5.dp.toPx() else 1.5.dp.toPx())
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
    AreaNodes(recipe, upright, display, zoom, stage)
}

@Composable
private fun AreaNodes(recipe: EditRecipe, upright: PixelSize, display: PixelSize, zoom: ZoomView?, stage: HideStage) {
    if (recipe.hides.isEmpty()) return
    val numbers = integerFormat()
    val ring = MaterialTheme.colorScheme.tertiary
    BoxWithConstraints(Modifier.fillMaxSize().selectableGroup().semantics { isTraversalGroup = true }) {
        val density = LocalDensity.current
        val box = Rect(0f, 0f, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val place = HidePlacement(upright, recipe, with(density) { cropStageFit(box.width, box.height, display, zoom) })
        recipe.hides.forEachIndexed { index, area -> key(area.id) {
            val points = place.outline(area)
            val bounds = if (points.isEmpty()) Rect.Zero else Rect(points.minOf { it.x }.toFloat(), points.minOf { it.y }.toFloat(),
                points.maxOf { it.x }.toFloat(), points.maxOf { it.y }.toFloat()).intersect(box)
            if (bounds.width > 0f && bounds.height > 0f) {
                val name = stringResource(R.string.editor_hide_area, numbers.format(index + 1))
                val described = stringResource(R.string.editor_hide_area_state, stringResource(area.style.label), stringResource(area.shape.label))
                val chosen = area.id == stage.selected?.id
                var focused by remember { mutableStateOf(false) }
                Box(Modifier.absoluteOffset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
                    .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
                    .onFocusChanged { focused = it.isFocused }
                    .then(if (focused) Modifier.border(2.dp, ring) else Modifier)
                    .onKeyEvent {
                        if (it.type != KeyEventType.KeyUp || it.key !in SELECT_KEYS) return@onKeyEvent false
                        stage.onSelect(area.id)
                        true
                    }
                    .focusable()
                    .semantics {
                        role = Role.RadioButton
                        contentDescription = name
                        stateDescription = described
                        selected = chosen
                        traversalIndex = index.toFloat()
                        onClick { stage.onSelect(area.id); true }
                    }
                    .testTag("editor-hide-area-${index + 1}"))
            }
        } }
    }
}

private fun areaAt(hides: List<HideArea>, place: HidePlacement, upright: PixelSize, recipe: EditRecipe,
    point: Offset, paths: Map<ContentHash, FloatArray>): HideArea? {
    val at = place.display(point.x, point.y) ?: return null
    val source = EditGeometry.toSource(at.x, at.y, upright.width, upright.height, recipe.orientation)
    return hides.lastOrNull { area -> HideAreas.hit(area, source.x, source.y, upright, area.points?.let(paths::get)) }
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

private fun DrawScope.drawOutside(crop: Rect, image: Rect) {
    val scrim = Color.Black.copy(alpha = 0.5f)
    drawRect(scrim, Offset(image.left, image.top), Size(image.width, crop.top - image.top))
    drawRect(scrim, Offset(image.left, crop.bottom), Size(image.width, image.bottom - crop.bottom))
    drawRect(scrim, Offset(image.left, crop.top), Size(crop.left - image.left, crop.height))
    drawRect(scrim, Offset(crop.right, crop.top), Size(image.right - crop.right, crop.height))
    drawRect(Color.White.copy(alpha = 0.7f), crop.topLeft, crop.size, style = Stroke(1.dp.toPx()))
}

private fun DrawScope.outline(points: List<PlanePoint>, color: Color, width: Float, closed: Boolean = true) {
    if (points.isEmpty()) return
    val path = Path().apply {
        moveTo(points[0].x.toFloat(), points[0].y.toFloat())
        for (point in points.drop(1)) lineTo(point.x.toFloat(), point.y.toFloat())
        if (closed) close() else if (points.size == 1) lineTo(points[0].x.toFloat(), points[0].y.toFloat())
    }
    drawPath(path, Color.Black.copy(alpha = 0.6f), style = Stroke(width + 2.dp.toPx(), cap = StrokeCap.Round))
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round))
}

private fun DrawScope.band(points: List<Offset>, width: Float) {
    if (points.isEmpty()) return
    val path = Path().apply {
        moveTo(points[0].x, points[0].y)
        for (point in points.drop(1)) lineTo(point.x, point.y)
        if (points.size == 1) lineTo(points[0].x, points[0].y)
    }
    drawPath(path, Color.White.copy(alpha = 0.45f), style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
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
private val SELECT_KEYS = setOf(Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionCenter)
