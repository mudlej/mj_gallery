package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal object ClarityStage : PictureStageFactory {
    override val slot = PictureSlot.CLARITY
    const val CELLS = 64.0
    const val MARGIN = 2
    const val STRENGTH = 1.2
    const val KNEE = 24.0

    fun cell(picture: PixelSize): Double = max(1.0, min(picture.width, picture.height) / CELLS)

    override fun create(recipe: EditRecipe, picture: PixelSize): PictureStage? =
        recipe.detail.clarity.takeIf { it != 0 }?.let { Clarity(it, ClarityGrid(picture), recipe.crop) }

    override fun key(recipe: EditRecipe): Any = recipe.detail.clarity

    fun curve(amount: Int): IntArray {
        val k = STRENGTH * amount / 100
        return IntArray(2 * LUMA_TOP + 1) { index ->
            val d = (index - LUMA_TOP) / 64.0
            floor(64 * k * d * KNEE / (KNEE + abs(d)) + 0.5).toInt()
        }
    }

    val midtones: IntArray = IntArray(256) { (4096 * sqrt(4.0 * it * (255 - it) / (255.0 * 255.0)) + 0.5).toInt() }

    private class Clarity(amount: Int, private val grid: ClarityGrid, crop: EditCrop) : BaseStage {
        override val slot = PictureSlot.CLARITY
        private val curve = curve(amount)
        private val cells = grid.cells(crop)
        private var base: ClarityBase? = null

        override val area: EditCrop = grid.area(cells)
        override val baseBytes: Long = grid.bytes

        override fun base(area: EditCrop): StageBase = ClarityBase(grid, grid.cells(area, 0))

        override fun areaFor(rect: EditCrop): EditCrop = grid.area(grid.cells(rect))

        override fun adopt(base: StageBase) {
            this.base = base as ClarityBase
        }

        override fun on(frame: StageFrame): StageRows {
            val values = checkNotNull(base) { "clarity without a base" }.values
            val width = frame.width
            val columns = grid.columns
            val lowX = IntArray(width)
            val highX = IntArray(width)
            val weightX = IntArray(width)
            for (i in 0 until width) grid.taps(frame.x(i), columns, i, lowX, highX, weightX)
            return StageRows { pixels, from, to ->
                val rowLow = IntArray(1)
                val rowHigh = IntArray(1)
                val rowWeight = IntArray(1)
                for (row in from until to) {
                    grid.taps(frame.y(row), grid.rows, 0, rowLow, rowHigh, rowWeight)
                    val upper = rowLow[0] * columns
                    val lower = rowHigh[0] * columns
                    val wy = rowWeight[0]
                    var at = row * width
                    for (i in 0 until width) {
                        val px = pixels[at]
                        if (px ushr 24 != 0) {
                            val b = bilinear(values, upper + lowX[i], upper + highX[i], lower + lowX[i], lower + highX[i], weightX[i], wy)
                            if (b >= 0) {
                                val y = luma64(px)
                                val change = curve[y - b + LUMA_TOP] * midtones[(y + 32) shr 6]
                                val delta = Math.floorDiv(change + (1 shl 17), 1 shl 18)
                                if (delta != 0) pixels[at] = (px and -0x1000000) or (clampLevel(((px shr 16) and 0xff) + delta) shl 16) or
                                    (clampLevel(((px shr 8) and 0xff) + delta) shl 8) or clampLevel((px and 0xff) + delta)
                            }
                        }
                        at++
                    }
                }
            }
        }
    }

    private fun bilinear(values: IntArray, a: Int, b: Int, c: Int, d: Int, wx: Int, wy: Int): Int {
        val va = values[a]
        val vb = values[b]
        val vc = values[c]
        val vd = values[d]
        if (va >= 0 && vb >= 0 && vc >= 0 && vd >= 0) {
            return ((va * (256 - wx) + vb * wx) * (256 - wy) + (vc * (256 - wx) + vd * wx) * wy + (1 shl 15)) shr 16
        }
        var sum = 0L
        var weight = 0L
        if (va >= 0) { sum += va.toLong() * (256 - wx) * (256 - wy); weight += (256L - wx) * (256 - wy) }
        if (vb >= 0) { sum += vb.toLong() * wx * (256 - wy); weight += wx.toLong() * (256 - wy) }
        if (vc >= 0) { sum += vc.toLong() * (256 - wx) * wy; weight += (256L - wx) * wy }
        if (vd >= 0) { sum += vd.toLong() * wx * wy; weight += wx.toLong() * wy }
        return if (weight == 0L) -1 else ((sum + weight / 2) / weight).toInt()
    }

    private const val LUMA_TOP = 16_320
}

internal class ClarityGrid(val picture: PixelSize) {
    val cell = ClarityStage.cell(picture)
    val columns = max(1, ceil(picture.width / cell).toInt())
    val rows = max(1, ceil(picture.height / cell).toInt())
    val bytes: Long = 20L * columns * rows + BoxRadius.bytes(BoxRadius.of(1.0), 2, columns)

    fun column(x: Double): Int = floor(x / cell).toInt().coerceIn(0, columns - 1)
    fun row(y: Double): Int = floor(y / cell).toInt().coerceIn(0, rows - 1)

    fun cells(crop: EditCrop, margin: Int = ClarityStage.MARGIN) = EditCrop(
        max(0, column(crop.left + 0.5) - margin), max(0, row(crop.top + 0.5) - margin),
        min(columns - 1, column(crop.right - 0.5) + margin), min(rows - 1, row(crop.bottom - 0.5) + margin))

    fun area(cells: EditCrop) = EditCrop(
        max(0, ceil(cells.left * cell - 0.5).toInt() - 1), max(0, ceil(cells.top * cell - 0.5).toInt() - 1),
        min(picture.width, ceil((cells.right + 1) * cell - 0.5).toInt() + 1),
        min(picture.height, ceil((cells.bottom + 1) * cell - 0.5).toInt() + 1))

    fun taps(at: Double, count: Int, index: Int, low: IntArray, high: IntArray, weight: IntArray) {
        val g = at / cell - 0.5
        val first = floor(g)
        val t = g - first
        val i = first.toInt()
        low[index] = i.coerceIn(0, count - 1)
        high[index] = (i + 1).coerceIn(0, count - 1)
        weight[index] = (t * 256 + 0.5).toInt().coerceIn(0, 256)
    }
}

internal class ClarityBase(private val grid: ClarityGrid, private val cells: EditCrop) : StageBase {
    override val key: Any = listOf(grid.picture, cells)
    private val sums = LongArray(grid.columns * grid.rows)
    private val counts = IntArray(grid.columns * grid.rows)
    var values = IntArray(0)
        private set

    override fun collect(pixels: IntArray, frame: StageFrame, inner: EditCrop) {
        val width = frame.width
        val columns = IntArray(inner.width) { grid.column(frame.x(inner.left + it)) }
        for (row in inner.top until inner.bottom) {
            val cy = grid.row(frame.y(row))
            if (cy < cells.top || cy > cells.bottom) continue
            val offset = cy * grid.columns
            var at = row * width + inner.left
            for (i in 0 until inner.width) {
                val px = pixels[at++]
                val cx = columns[i]
                if (px ushr 24 == 0 || cx < cells.left || cx > cells.right) continue
                sums[offset + cx] += luma64(px).toLong()
                counts[offset + cx]++
            }
        }
    }

    override fun complete() {
        val columns = grid.columns
        val box = BoxSums(columns, grid.rows, 2, BoxRadius.of(1.0)) { row, into, offset ->
            for (x in 0 until columns) {
                val count = counts[row * columns + x]
                into[offset + 2 * x] = if (count == 0) 0 else ((sums[row * columns + x] + count / 2) / count).toInt()
                into[offset + 2 * x + 1] = if (count == 0) 0 else 1
            }
        }
        val smoothed = IntArray(columns * grid.rows)
        box.begin(0)
        for (row in 0 until grid.rows) {
            val s = box.next()
            for (x in 0 until columns) {
                val weight = s[2 * x + 1]
                smoothed[row * columns + x] = if (weight == 0L) -1 else ((s[2 * x] + weight / 2) / weight).toInt()
            }
        }
        values = smoothed
    }
}
