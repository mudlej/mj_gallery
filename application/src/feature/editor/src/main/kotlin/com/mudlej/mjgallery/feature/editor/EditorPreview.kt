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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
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

internal fun previewMatrix(bitmapWidth: Int, bitmapHeight: Int, source: StillSource, recipe: EditRecipe, fit: PreviewFit) =
    Matrix().apply {
        setScale(source.width.toFloat() / bitmapWidth, source.height.toFloat() / bitmapHeight)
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
    stage: CropStage,
    modifier: Modifier = Modifier,
) {
    val source = state.source ?: return
    val recipe = state.recipe ?: return
    val display = state.displaySize ?: return
    val crop = state.displayCrop ?: return
    val cropTool = state.tool == EditorTool.CROP
    var holding by remember { mutableStateOf(false) }
    val original = showOriginal || holding && !cropTool
    val description = stringResource(R.string.editor_preview_description, cropSizeText(crop.width, crop.height))
    val showingOriginal = stringResource(R.string.editor_preview_original)
    Box(modifier.background(Color.Black)) {
        Box(Modifier.fillMaxSize()) {
            Canvas(Modifier.fillMaxSize().testTag("editor-preview")
                .semantics { contentDescription = if (original) "$description. $showingOriginal" else description }
                .pointerInput(cropTool) {
                    if (!cropTool) detectTapGestures(onPress = { holding = true; tryAwaitRelease(); holding = false })
                }) {
                val frame = preview ?: return@Canvas
                val bitmap = if (original) frame.original else frame.bitmap
                if (bitmap.isRecycled) return@Canvas
                val fit = if (cropTool) cropStageFit(size.width, size.height, display)
                    else previewFit(size, display, crop, PREVIEW_INSET.toPx())
                val matrix = previewMatrix(bitmap.width, bitmap.height, source, recipe, fit)
                val rect = fit.screen(crop)
                if (cropTool) drawIntoCanvas { it.nativeCanvas.drawBitmap(bitmap, matrix, BITMAP_PAINT) }
                else clipRect(rect.left, rect.top, rect.right, rect.bottom) {
                    drawIntoCanvas { it.nativeCanvas.drawBitmap(bitmap, matrix, BITMAP_PAINT) }
                }
            }
            if (cropTool && preview != null) {
                CropOverlay(display, crop, stage)
                CropRulers(display, crop, stage)
            }
            if (preview == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}

@Composable
internal fun CropOverlay(display: PixelSize, crop: EditCrop, stage: CropStage, modifier: Modifier = Modifier) {
    val currentCrop by rememberUpdatedState(crop)
    val currentDisplay by rememberUpdatedState(display)
    val current by rememberUpdatedState(stage)
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier.fillMaxSize().testTag("editor-crop-overlay").pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val fit = cropStageFit(size.width.toFloat(), size.height.toFloat(), currentDisplay)
            val handle = cropHandleAt(down.position, fit.screen(currentCrop), HANDLE_TOLERANCE.toPx()) ?: return@awaitEachGesture
            val slop = awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() } ?: return@awaitEachGesture
            handle.edge?.let { current.onActive(it) }
            try {
                current.actions.cropDrag(handle, (slop.position.x - down.position.x) / fit.scale, (slop.position.y - down.position.y) / fit.scale)
                drag(slop.id) { change ->
                    change.consume()
                    current.actions.cropDrag(handle, (change.position.x - down.position.x) / fit.scale,
                        (change.position.y - down.position.y) / fit.scale)
                }
            } finally {
                current.actions.commitCrop()
            }
        }
    }) {
        val fit = cropStageFit(size.width, size.height, display)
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

internal fun Density.cropStageFit(width: Float, height: Float, display: PixelSize): PreviewFit {
    val inset = PREVIEW_INSET.toPx()
    val band = RULER_BAND.toPx() - inset
    return previewFit(Size(width - band, height - band), display, EditCrop(0, 0, display.width, display.height), inset)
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
