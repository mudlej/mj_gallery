package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.graphics.Paint
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.HideLive
import com.mudlej.mjgallery.media.edit.HideRules
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.StillSource
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class HideLayer(val bitmap: Bitmap, val warp: EditWarp, val style: HideStyle, val strength: Int)

internal class LiveStroke(val id: Long, val choice: HideChoice, val radius: Float) {
    val points = mutableStateListOf<ImagePoint>()
    var landed by mutableStateOf(false)
}

@Composable
internal fun rememberHideLayer(preview: EditorPreview?, source: PixelSize, choice: HideChoice): HideLayer? {
    var layer by remember { mutableStateOf<HideLayer?>(null) }
    LaunchedEffect(preview?.generation, choice.style, choice.strength, source) {
        val frame = preview ?: return@LaunchedEffect
        if (choice.style == HideStyle.REDACT || frame.bitmap.isRecycled) return@LaunchedEffect
        val scale = minOf(1.0, sqrt(LAYER_PIXELS / (frame.bitmap.width.toDouble() * frame.bitmap.height)))
        val width = maxOf(1, (frame.bitmap.width * scale).toInt())
        val height = maxOf(1, (frame.bitmap.height * scale).toInt())
        val small = Bitmap.createScaledBitmap(frame.bitmap, width, height, true).let {
            if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it
        }
        val pixels = IntArray(width * height).also { small.getPixels(it, 0, width, 0, 0, width, height) }
        val cell = HideRules.brushCell(source, choice.strength) * width / source.width
        val style = choice.style
        val gain = if (Build.VERSION.SDK_INT >= 34) frame.bitmap.gainmap?.let(::GainCopy) else null
        val done = withContext(Dispatchers.Default) {
            Bitmap.createBitmap(HideLive.render(pixels, width, height, cell, style), width, height, Bitmap.Config.ARGB_8888).also { out ->
                if (Build.VERSION.SDK_INT >= 34 && gain != null) out.gainmap = gain.processed(source, choice.strength, style)
            }
        }
        layer = HideLayer(done, frame.recipe.warp, style, choice.strength)
    }
    return layer
}

internal fun DrawScope.drawLive(stroke: LiveStroke, layer: HideLayer?, place: HidePlacement, fit: PreviewFit, source: StillSource,
    recipe: EditRecipe, picture: Rect) {
    val points = stroke.points.toList()
    if (points.isEmpty()) return
    val path = android.graphics.Path()
    points.forEachIndexed { index, point ->
        val at = place.screen(point.x.toDouble(), point.y.toDouble())
        if (index == 0) path.moveTo(at.x.toFloat(), at.y.toFloat()) else path.lineTo(at.x.toFloat(), at.y.toFloat())
    }
    if (points.size == 1) path.lineTo(place.screen(points[0].x.toDouble(), points[0].y.toDouble()).x.toFloat() + 0.01f,
        place.screen(points[0].x.toDouble(), points[0].y.toDouble()).y.toFloat())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2 * stroke.radius * fit.scale
    }
    val effect = layer?.takeIf { it.style == stroke.choice.style && stroke.choice.style != HideStyle.REDACT && !it.bitmap.isRecycled }
    clipRect(picture.left, picture.top, picture.right, picture.bottom) {
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            if (effect == null) {
                paint.color = if (stroke.choice.style == HideStyle.REDACT) stroke.choice.color.argb else WAITING
                native.drawPath(path, paint)
                return@drawIntoCanvas
            }
            val outline = android.graphics.Path().also { paint.getFillPath(path, it) }
            native.save()
            native.clipPath(outline)
            native.drawBitmap(effect.bitmap, previewMatrix(effect.bitmap.width, effect.bitmap.height, source, recipe, fit, effect.warp),
                Paint(Paint.FILTER_BITMAP_FLAG).apply { isFilterBitmap = effect.style == HideStyle.BLUR })
            native.restore()
        }
    }
}

@RequiresApi(34)
private class GainCopy(map: Gainmap) {
    private val ratioMin = map.ratioMin
    private val ratioMax = map.ratioMax
    private val gamma = map.gamma
    private val epsilonSdr = map.epsilonSdr
    private val epsilonHdr = map.epsilonHdr
    private val full = map.displayRatioForFullHdr
    private val least = map.minDisplayRatioForHdrTransition
    private val alpha = map.gainmapContents.config == Bitmap.Config.ALPHA_8
    private val width = map.gainmapContents.width
    private val height = map.gainmapContents.height
    private val pixels = IntArray(width * height).also { map.gainmapContents.getPixels(it, 0, width, 0, 0, width, height) }

    fun processed(source: PixelSize, strength: Int, style: HideStyle): Gainmap {
        val cell = HideRules.brushCell(source, strength) * width / source.width
        val done = Bitmap.createBitmap(HideLive.render(pixels, width, height, cell, style), width, height, Bitmap.Config.ARGB_8888)
        val contents = if (alpha) done.copy(Bitmap.Config.ALPHA_8, false).also { done.recycle() } else done
        return Gainmap(contents).also {
            it.setRatioMin(ratioMin[0], ratioMin[1], ratioMin[2])
            it.setRatioMax(ratioMax[0], ratioMax[1], ratioMax[2])
            it.setGamma(gamma[0], gamma[1], gamma[2])
            it.setEpsilonSdr(epsilonSdr[0], epsilonSdr[1], epsilonSdr[2])
            it.setEpsilonHdr(epsilonHdr[0], epsilonHdr[1], epsilonHdr[2])
            it.displayRatioForFullHdr = full
            it.minDisplayRatioForHdrTransition = least
        }
    }
}

private const val LAYER_PIXELS = 2_000_000.0
private const val WAITING = 0x99808080.toInt()
