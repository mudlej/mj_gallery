package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.graphics.Paint
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.HideArea
import com.mudlej.mjgallery.media.edit.HideLive
import com.mudlej.mjgallery.media.edit.HideRules
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.StillSource
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class HideLayerKey(
    val preview: Any,
    val source: PixelSize,
    val style: HideStyle,
    val strength: Int,
    val areas: List<HideArea>,
)

private class HideLayerWork(val key: HideLayerKey, val frame: EditorPreview)

internal class HideLayer(val bitmap: Bitmap, val warp: EditWarp, val style: HideStyle, val strength: Int) {
    private var released = false
    private var drawing = 0
    private var recycled = false

    @Synchronized fun retainForDraw(): Boolean {
        if (released || bitmap.isRecycled) return false
        drawing++
        return true
    }

    @Synchronized fun releaseDraw() {
        if (drawing > 0) drawing--
        recycleIfDone()
    }

    @Synchronized fun release() {
        released = true
        recycleIfDone()
    }

    private fun recycleIfDone() {
        if (!released || drawing > 0 || recycled) return
        recycled = true
        bitmap.recycleWithGainmap()
    }
}

internal class LiveLayerLoader<R : Any, L : Any>(
    private val scope: CoroutineScope,
    private val keyOf: (R) -> Any,
    private val build: suspend (R) -> L?,
    private val dispose: (L) -> Unit,
    private val publish: (L?) -> Unit,
) {
    private var requestedKey: Any? = null
    private var wanted = false
    private var publishedKey: Any? = null
    private var current: L? = null
    private var job: Job? = null
    private var buildingKey: Any? = null
    private var token = 0L

    fun request(request: R?, active: Boolean) {
        val key = request?.let(keyOf)
        wanted = active && key != null
        if (key == null) {
            cancelBuild()
            requestedKey = null
            clear()
            return
        }
        requestedKey = key
        if (!wanted) {
            cancelBuild()
            if (publishedKey != key) clear()
            return
        }
        if (publishedKey == key) {
            cancelBuild()
            return
        }
        if (job?.isActive == true && buildingKey == key) return
        cancelBuild()
        launchBuild(key, request)
    }

    fun close() {
        wanted = false
        requestedKey = null
        cancelBuild()
        clear()
    }

    private fun launchBuild(key: Any, request: R) {
        val mine = ++token
        buildingKey = key
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val built = build(request) ?: return@launch
            if (!isActive || mine != token || requestedKey != key || !wanted || publishedKey == key) {
                dispose(built)
                return@launch
            }
            val old = current
            current = built
            publishedKey = key
            publish(built)
            if (old != null && old !== built) dispose(old)
        }
        job = task
        task.invokeOnCompletion {
            if (job === task) {
                job = null
                buildingKey = null
            }
        }
        task.start()
    }

    private fun cancelBuild() {
        token++
        val old = job
        job = null
        buildingKey = null
        old?.cancel()
    }

    private fun clear() {
        val old = current
        current = null
        publishedKey = null
        if (old != null) {
            publish(null)
            dispose(old)
        }
    }
}

internal class LiveStroke(val id: Long, val choice: HideChoice, val radius: Float) {
    val points = mutableStateListOf<ImagePoint>()
    var landed by mutableStateOf(false)
}

@Composable
internal fun rememberHideLayer(preview: EditorPreview?, source: PixelSize, choice: HideChoice): HideLayer? {
    val state = remember { mutableStateOf<HideLayer?>(null) }
    val scope = rememberCoroutineScope()
    val loader = remember(scope) {
        LiveLayerLoader<HideLayerWork, HideLayer>(
            scope = scope,
            keyOf = { it.key },
            build = ::buildHideLayer,
            dispose = { it.release() },
            publish = { state.value = it },
        )
    }
    DisposableEffect(loader) { onDispose { loader.close() } }
    val frame = preview
    val work = if (frame != null && choice.style != HideStyle.REDACT && !frame.bitmap.isRecycled) {
        HideLayerWork(
            HideLayerKey(
                preview = listOf(frame.key, frame.bitmap),
                source = source,
                style = choice.style,
                strength = choice.strength,
                areas = frame.recipe.hides,
            ),
            frame,
        )
    } else null
    LaunchedEffect(loader, work?.key) { loader.request(work, true) }
    return state.value
}

private suspend fun buildHideLayer(work: HideLayerWork): HideLayer? = withContext(Dispatchers.Default) {
    val frame = work.frame
    val key = work.key
    if (key.style == HideStyle.REDACT || frame.bitmap.isRecycled) return@withContext null
    var scaled: Bitmap? = null
    var copied: Bitmap? = null
    var output: Bitmap? = null
    try {
        ensureActive()
        val scale = minOf(1.0, sqrt(LAYER_PIXELS / (frame.bitmap.width.toDouble() * frame.bitmap.height)))
        val width = maxOf(1, (frame.bitmap.width * scale).toInt())
        val height = maxOf(1, (frame.bitmap.height * scale).toInt())
        val resized = Bitmap.createScaledBitmap(frame.bitmap, width, height, true)
        if (resized !== frame.bitmap) scaled = resized
        val small = if (resized.config == Bitmap.Config.HARDWARE) {
            resized.copy(Bitmap.Config.ARGB_8888, false).also { copied = it }
        } else resized
        ensureActive()
        val pixels = IntArray(width * height).also { small.getPixels(it, 0, width, 0, 0, width, height) }
        ensureActive()
        val cell = HideRules.brushCell(key.source, key.strength) * width / key.source.width
        val style = key.style
        val gain = if (Build.VERSION.SDK_INT >= 34) frame.bitmap.gainmap?.let(::GainCopy) else null
        ensureActive()
        val values = HideLive.render(pixels, width, height, cell, style)
        ensureActive()
        val done = Bitmap.createBitmap(values, width, height, Bitmap.Config.ARGB_8888)
        output = done
        if (Build.VERSION.SDK_INT >= 34 && gain != null) done.gainmap = gain.processed(key.source, key.strength, style)
        ensureActive()
        output = null
        HideLayer(done, frame.recipe.warp, style, key.strength)
    } catch (failure: RuntimeException) {
        if (failure is CancellationException || !frame.bitmap.isRecycled) throw failure
        null
    } catch (_: OutOfMemoryError) {
        null
    } finally {
        output?.recycleWithGainmap()
        copied?.recycleWithGainmap()
        scaled?.recycleWithGainmap()
    }
}

private fun Bitmap.recycleWithGainmap() {
    if (Build.VERSION.SDK_INT >= 34) gainmap?.gainmapContents?.let { if (!it.isRecycled) it.recycle() }
    if (!isRecycled) recycle()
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
    val effect = layer?.takeIf { it.style == stroke.choice.style && stroke.choice.style != HideStyle.REDACT && it.retainForDraw() }
    try {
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
    } finally {
        effect?.releaseDraw()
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
