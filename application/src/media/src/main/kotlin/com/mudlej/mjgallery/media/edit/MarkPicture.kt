package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MarkPicture(val width: Int, val height: Int, val pixels: IntArray)

class MarkPictures internal constructor(private val library: MarkLibrary) {
    constructor(contents: EditContents, fonts: MarkFonts) :
        this(MarkLibrary(contents, AndroidMarkText(fonts), PictureTextures(AndroidPictureDecoder) { it }) { it })

    private val mutex = Mutex()

    suspend fun of(mark: MarkItem, recipe: EditRecipe, source: PixelSize, size: Int): MarkPicture? = mutex.withLock {
        require(size >= MIN_SIZE)
        val set = library.of(recipe.copy(marks = listOf(mark))) ?: return null
        if (set.missing.isNotEmpty()) return null
        val warp = PictureWarp.of(recipe.warp, source.width, source.height)
        val space = MarkSpace { x, y -> warp?.toPicture(x, y) ?: PlanePoint(x, y) }
        val shorter = min(source.width, source.height).toDouble()
        val margin = max(1, size / MARGIN_SHARE)
        val room = (size - 2 * margin).toDouble()
        val bare = bounds(mark, source, set, space) ?: return null
        val shown = widened(mark, (LEAST_INK * max(bare.width, bare.height) / room / shorter).toFloat())
        val box = bounds(shown, source, set, space) ?: return null
        val ink = inkWidth(shown) * shorter
        val long = max(max(box.width, box.height), FEWEST_WIDTHS * ink).coerceAtLeast(1e-6)
        val step = long / room
        val wide = box.width >= box.height
        val width = (ceil((if (wide) long else box.width) / step).toInt() + 2 * margin).coerceIn(1, size)
        val height = (ceil((if (wide) box.height else long) / step).toInt() + 2 * margin).coerceIn(1, size)
        val frame = StageFrame((box.left + box.right) / 2 - width * step / 2, (box.top + box.bottom) / 2 - height * step / 2, step, step,
            width, height, source, recipe.crop)
        val stage = MarksStage.create(recipe.copy(marks = listOf(shown)), source, StageInputs(set)) ?: return null
        val pixels = runStages(listOf(stage), IntArray(width * height), frame)
        val turned = recipe.orientation.swapsAxes
        MarkPicture(if (turned) height else width, if (turned) width else height,
            if (recipe.orientation.isIdentity) pixels else EditGeometry.orient(pixels, width, height, recipe.orientation))
    }

    private class Box(val left: Double, val top: Double, val right: Double, val bottom: Double) {
        val width: Double get() = right - left
        val height: Double get() = bottom - top
    }

    private fun bounds(mark: MarkItem, source: PixelSize, set: MarkSet, space: MarkSpace): Box? {
        val corners = ArrayList<PlanePoint>()
        var reach = 0.0
        if (mark is TextMark) {
            val (body, extent) = set.texts[mark.body to mark.font] ?: return null
            val m = TextPlacement.of(mark, extent, source, space).matrix
            val wide = min(extent.width, TEXT_ASPECT * extent.height)
            val from = if (body.rightToLeft) extent.width - wide else 0.0
            for (x in doubleArrayOf(from, from + wide)) for (y in doubleArrayOf(0.0, extent.height)) {
                corners.add(PlanePoint(m[0] * x + m[1] * y + m[2], m[3] * x + m[4] * y + m[5]))
            }
        } else {
            val points = if (mark is StrokeMark) set.points[mark.points] ?: return null else null
            for (line in MarkShapes.lines(mark, source, points)) for (i in 0 until line.count) {
                corners.add(space.map(line.points[2 * i], line.points[2 * i + 1]))
            }
            reach = inkWidth(mark).toDouble() * min(source.width, source.height) / 2
        }
        if (corners.isEmpty() || corners.any { !it.x.isFinite() || !it.y.isFinite() }) return null
        return Box(corners.minOf { it.x } - reach, corners.minOf { it.y } - reach, corners.maxOf { it.x } + reach, corners.maxOf { it.y } + reach)
    }

    private fun inkWidth(mark: MarkItem): Float = when (mark) {
        is StrokeMark -> mark.width
        is LineMark -> mark.width
        is ShapeMark -> mark.width
        is TextMark, is PictureMark -> 0f
    }

    private fun widened(mark: MarkItem, least: Float): MarkItem = when (mark) {
        is StrokeMark -> if (mark.width >= least) mark else mark.copy(width = least)
        is LineMark -> if (mark.width >= least) mark else mark.copy(width = least)
        is ShapeMark -> if (mark.width >= least) mark else mark.copy(width = least)
        is TextMark, is PictureMark -> mark
    }

    companion object {
        const val MIN_SIZE = 16
        const val LEAST_INK = 3.0
        const val FEWEST_WIDTHS = 4.0
        const val TEXT_ASPECT = 4.0
        private const val MARGIN_SHARE = 12
    }
}
