package com.mudlej.mjgallery.feature.editor

import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconToggleButton
import com.mudlej.mjgallery.design.MjTooltip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.PictureWarp
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.StillSource
import kotlin.math.abs
import kotlin.math.min

internal class PreviewFit(val scale: Float, val originX: Float, val originY: Float) {
    fun screen(rect: EditCrop) = Rect(originX + rect.left * scale, originY + rect.top * scale,
        originX + rect.right * scale, originY + rect.bottom * scale)
}

internal fun previewFit(box: Size, display: PixelSize, region: EditCrop, inset: Float): PreviewFit {
    val scale = min((box.width - 2 * inset) / region.width, (box.height - 2 * inset) / region.height).coerceAtLeast(1e-6f)
    return PreviewFit(scale, (box.width - region.width * scale) / 2 - region.left * scale,
        (box.height - region.height * scale) / 2 - region.top * scale)
}

internal fun previewMatrix(bitmapWidth: Int, bitmapHeight: Int, source: StillSource, recipe: EditRecipe, fit: PreviewFit,
    drawn: EditWarp = recipe.warp) = placed(Matrix().apply {
        setScale(source.width.toFloat() / bitmapWidth, source.height.toFloat() / bitmapHeight)
        warped(drawn, recipe.warp, source)
    }, source, recipe, fit)

internal fun areaMatrix(bitmapWidth: Int, bitmapHeight: Int, area: EditCrop, source: StillSource, recipe: EditRecipe, fit: PreviewFit,
    drawn: EditWarp = recipe.warp) = placed(Matrix().apply {
        setScale(area.width.toFloat() / bitmapWidth, area.height.toFloat() / bitmapHeight)
        postTranslate(area.left.toFloat(), area.top.toFloat())
        warped(drawn, recipe.warp, source)
    }, source, recipe, fit)

private fun Matrix.warped(from: EditWarp, to: EditWarp, source: StillSource) {
    PictureWarp.relative(from, to, source.width, source.height)?.let { postConcat(Matrix().apply { setValues(it) }) }
}

private fun placed(matrix: Matrix, source: StillSource, recipe: EditRecipe, fit: PreviewFit) = matrix.apply {
    var width = source.width.toFloat()
    var height = source.height.toFloat()
    if (recipe.orientation.mirrored) { postScale(-1f, 1f); postTranslate(width, 0f) }
    repeat(recipe.orientation.quarterTurns) {
        postRotate(90f)
        postTranslate(height, 0f)
        width = height.also { height = width }
    }
    postScale(fit.scale, fit.scale)
    postTranslate(fit.originX, fit.originY)
}

internal fun cropHandleAt(point: Offset, crop: Rect, tolerance: Float): CropHandle? {
    val nearLeft = abs(point.x - crop.left) <= tolerance
    val nearRight = abs(point.x - crop.right) <= tolerance
    val nearTop = abs(point.y - crop.top) <= tolerance
    val nearBottom = abs(point.y - crop.bottom) <= tolerance
    val left = nearLeft && (!nearRight || abs(point.x - crop.left) <= abs(point.x - crop.right))
    val right = nearRight && !left
    val top = nearTop && (!nearBottom || abs(point.y - crop.top) <= abs(point.y - crop.bottom))
    val bottom = nearBottom && !top
    val withinX = point.x in crop.left - tolerance..crop.right + tolerance
    val withinY = point.y in crop.top - tolerance..crop.bottom + tolerance
    return when {
        top && left -> CropHandle.TOP_LEFT
        top && right -> CropHandle.TOP_RIGHT
        bottom && left -> CropHandle.BOTTOM_LEFT
        bottom && right -> CropHandle.BOTTOM_RIGHT
        left && withinY -> CropHandle.LEFT
        right && withinY -> CropHandle.RIGHT
        top && withinX -> CropHandle.TOP
        bottom && withinX -> CropHandle.BOTTOM
        crop.contains(point) -> CropHandle.MOVE
        else -> null
    }
}

@Composable
internal fun ShowOriginalToggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    val label = stringResource(R.string.editor_show_original)
    MjTooltip(label) {
        IconToggleButton(checked = checked, onCheckedChange = onChange, modifier = Modifier.testTag("editor-show-original")) {
            Icon(Icons.Outlined.Compare, label)
        }
    }
}

@Composable
internal fun EditorPreviewPane(
    state: EditorState,
    preview: EditorPreview?,
    showOriginal: Boolean,
    wholePicture: Boolean,
    overlay: @Composable (display: PixelSize, crop: EditCrop) -> Unit,
    modifier: Modifier = Modifier,
    onArea: (EditorAreaRequest?) -> Unit = {},
) {
    val source = state.source ?: return
    val recipe = state.recipe ?: return
    val display = state.displaySize ?: return
    val crop = state.displayCrop ?: return
    val cropTool = wholePicture
    var holding by remember { mutableStateOf(false) }
    val hold = LocalZoomHold.current
    val own = rememberSaveable(stateSaver = PreviewZoom.Saver) { mutableStateOf(PreviewZoom.FIT) }
    var zoom by hold?.state ?: own
    val original = showOriginal || holding && !cropTool
    val description = stringResource(R.string.editor_preview_description, cropSizeText(crop.width, crop.height))
    val showingOriginal = stringResource(R.string.editor_preview_original)
    val upright = PixelSize(source.width, source.height)
    val view = remember(zoom, upright, recipe.orientation) { ZoomView(zoom, upright, recipe.orientation) }
    val density = LocalDensity.current
    run {
        BoxWithConstraints(modifier.background(Color.Black)) {
            val width = constraints.maxWidth.toFloat()
            val height = constraints.maxHeight.toFloat()
            val region = if (cropTool) EditCrop(0, 0, display.width, display.height) else crop
            val base = with(density) { if (cropTool) cropStageFit(width, height, display) else previewFit(Size(width, height), display, crop, PREVIEW_INSET.toPx()) }
            val window = with(density) { previewWindow(width, height, cropTool) }
            val fit = zoomedFit(base, region, window, view)
            val current by rememberUpdatedState(Placed(base, fit, view, region, window))
            val previewScale = preview?.let { it.original.width.toFloat() / source.width } ?: 1f
            LaunchedEffect(zoom, width, height, cropTool, crop, recipe.orientation, previewScale) {
                if (!zoom.zoomed) onArea(null) else {
                    delay(AREA_DELAY_MS)
                    onArea(visibleArea(fit, window, region, upright, recipe.orientation, previewScale))
                }
            }
            CompositionLocalProvider(LocalZoomView provides view) {
                Box(Modifier.fillMaxSize().pointerInput(cropTool) {
                    previewGestures(onePointer = { !cropTool && current.view.zoom.zoomed },
                        onHold = if (cropTool) null else { shown -> holding = shown }) { centroid, pan, change ->
                        val placed = current
                        zoom = placed.view.transformed(placed.base, placed.fit, placed.region, placed.window, centroid, pan, change)
                    }
                }) {
                    Canvas(Modifier.fillMaxSize().clipToBounds().testTag("editor-preview")
                        .semantics {
                            contentDescription = if (original) "$description. $showingOriginal" else description
                            if (zoom.zoomed) scrollBy { dx, dy ->
                                zoom = view.transformed(base, fit, region, window, window.center, Offset(-dx, -dy), 1f)
                                true
                            }
                        }) {
                        val frame = preview ?: return@Canvas
                        val bitmap = if (original) frame.original else frame.bitmap
                        if (bitmap.isRecycled) return@Canvas
                        val rect = fit.screen(crop)
                        val draw = {
                            drawIntoCanvas { canvas ->
                                canvas.nativeCanvas.drawBitmap(bitmap, previewMatrix(bitmap.width, bitmap.height, source, recipe, fit,
                                    if (original) EditWarp.NONE else frame.recipe.warp), BITMAP_PAINT)
                                frame.area?.takeIf { zoom.zoomed }?.let { area ->
                                    val sharp = if (original) area.original else area.bitmap
                                    if (!sharp.isRecycled) canvas.nativeCanvas.drawBitmap(sharp,
                                        areaMatrix(sharp.width, sharp.height, area.area, source, recipe, fit, frame.recipe.warp), BITMAP_PAINT)
                                }
                            }
                        }
                        val clip = if (cropTool) fit.screen(EditCrop(0, 0, display.width, display.height)) else rect
                        clipRect(clip.left, clip.top, clip.right, clip.bottom) { draw() }
                    }
                    if (preview != null) overlay(display, crop)
                    if (preview == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
            }
            SideEffect {
                hold?.scale = fit.scale
                hold?.largest = largestZoom(base)
            }
            if (preview != null && !(cropTool && hold != null)) {
                ZoomBar(zoom, fit.scale, largestZoom(base), { zoom = it }, Modifier.align(AbsoluteAlignment.BottomRight))
            }
        }
    }
}

private class Placed(val base: PreviewFit, val fit: PreviewFit, val view: ZoomView, val region: EditCrop, val window: Rect)

internal fun Density.previewWindow(width: Float, height: Float, cropTool: Boolean): Rect {
    val inset = PREVIEW_INSET.toPx()
    return if (cropTool) Rect(inset, inset, width - RULER_BAND.toPx(), height - RULER_BAND.toPx())
    else Rect(inset, inset, width - inset, height - inset)
}

@Composable
internal fun CropOverlay(display: PixelSize, crop: EditCrop, stage: CropStage, modifier: Modifier = Modifier) {
    val currentCrop by rememberUpdatedState(crop)
    val currentDisplay by rememberUpdatedState(display)
    val current by rememberUpdatedState(stage)
    val zoom = LocalZoomView.current
    val currentZoom by rememberUpdatedState(zoom)
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier.fillMaxSize().clipToBounds().testTag("editor-crop-overlay").pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val fit = cropStageFit(size.width.toFloat(), size.height.toFloat(), currentDisplay, currentZoom)
            val handle = cropHandleAt(down.position, fit.screen(currentCrop), HANDLE_TOLERANCE.toPx()) ?: return@awaitEachGesture
            val slop = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                if (currentEvent.changes.count { it.pressed } == 1) change.consume()
            } ?: return@awaitEachGesture
            if (currentEvent.changes.count { it.pressed } > 1) return@awaitEachGesture
            handle.edge?.let { current.onActive(it) }
            try {
                current.actions.cropDrag(handle, (slop.position.x - down.position.x) / fit.scale, (slop.position.y - down.position.y) / fit.scale)
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == slop.id } ?: break
                    if (!change.pressed || event.changes.count { it.pressed } > 1) break
                    change.consume()
                    current.actions.cropDrag(handle, (change.position.x - down.position.x) / fit.scale,
                        (change.position.y - down.position.y) / fit.scale)
                }
            } finally {
                current.actions.commitCrop()
            }
        }
    }) {
        val fit = cropStageFit(size.width, size.height, display, zoom)
        drawCropOverlay(fit.screen(crop), fit.screen(EditCrop(0, 0, display.width, display.height)), stage.active, accent)
    }
}

private val CropHandle.edge: CropEdge? get() = when (this) {
    CropHandle.LEFT -> CropEdge.LEFT
    CropHandle.RIGHT -> CropEdge.RIGHT
    CropHandle.TOP -> CropEdge.TOP
    CropHandle.BOTTOM -> CropEdge.BOTTOM
    else -> null
}

internal fun Density.cropStageFit(width: Float, height: Float, display: PixelSize, zoom: ZoomView? = null): PreviewFit {
    val inset = PREVIEW_INSET.toPx()
    val band = RULER_BAND.toPx() - inset
    val whole = EditCrop(0, 0, display.width, display.height)
    val fit = previewFit(Size(width - band, height - band), display, whole, inset)
    return zoomedFit(fit, whole, previewWindow(width, height, cropTool = true), zoom)
}

private fun DrawScope.drawCropOverlay(crop: Rect, image: Rect, active: CropEdge, accent: Color) {
    val scrim = Color.Black.copy(alpha = 0.6f)
    drawRect(scrim, Offset(image.left, image.top), Size(image.width, crop.top - image.top))
    drawRect(scrim, Offset(image.left, crop.bottom), Size(image.width, image.bottom - crop.bottom))
    drawRect(scrim, Offset(image.left, crop.top), Size(crop.left - image.left, crop.height))
    drawRect(scrim, Offset(crop.right, crop.top), Size(image.right - crop.right, crop.height))
    val thin = 1.dp.toPx()
    val rule = Color.White.copy(alpha = 0.5f)
    for (i in 1..2) {
        val x = crop.left + crop.width * i / 3
        val y = crop.top + crop.height * i / 3
        drawLine(rule, Offset(x, crop.top), Offset(x, crop.bottom), thin)
        drawLine(rule, Offset(crop.left, y), Offset(crop.right, y), thin)
    }
    drawRect(Color.White, crop.topLeft, crop.size, style = Stroke(2.dp.toPx()))
    val (from, to) = when (active) {
        CropEdge.LEFT -> crop.topLeft to crop.bottomLeft
        CropEdge.RIGHT -> crop.topRight to crop.bottomRight
        CropEdge.TOP -> crop.topLeft to crop.topRight
        CropEdge.BOTTOM -> crop.bottomLeft to crop.bottomRight
    }
    drawLine(accent, from, to, 3.dp.toPx())
    val arm = min(20.dp.toPx(), min(crop.width, crop.height) / 2)
    val weight = 4.dp.toPx()
    listOf(crop.topLeft to Offset(1f, 1f), crop.topRight to Offset(-1f, 1f),
        crop.bottomLeft to Offset(1f, -1f), crop.bottomRight to Offset(-1f, -1f)).forEach { (corner, direction) ->
        drawLine(Color.White, corner, corner + Offset(arm * direction.x, 0f), weight, StrokeCap.Square)
        drawLine(Color.White, corner, corner + Offset(0f, arm * direction.y), weight, StrokeCap.Square)
    }
}

private val BITMAP_PAINT = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
internal val PREVIEW_INSET = 16.dp
private val HANDLE_TOLERANCE = 24.dp
private const val AREA_DELAY_MS = 120L
