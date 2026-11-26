package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class TextExtent(val width: Double, val height: Double)

fun TextMark.textBox(extent: TextExtent, picture: PixelSize): ImageRect = TextPlacement.box(this, extent, picture)

internal interface MarkTextPainter {
    fun measure(body: MarkTextBody, font: String): TextExtent

    fun draw(body: MarkTextBody, font: String, look: TextLook, align: MarkTextAlign, color: Int, matrix: DoubleArray, into: IntArray,
        width: Int, height: Int)

    companion object {
        const val LAYOUT_SIZE = 256f
        const val PLATE_RADIUS = 0.25f
    }
}

internal class TextPlacement(val matrix: DoubleArray, val extent: TextExtent) {
    fun bounds(): IntArray {
        var left = Double.POSITIVE_INFINITY
        var top = Double.POSITIVE_INFINITY
        var right = Double.NEGATIVE_INFINITY
        var bottom = Double.NEGATIVE_INFINITY
        for ((x, y) in listOf(0.0 to 0.0, extent.width to 0.0, 0.0 to extent.height, extent.width to extent.height)) {
            val px = matrix[0] * x + matrix[1] * y + matrix[2]
            val py = matrix[3] * x + matrix[4] * y + matrix[5]
            left = min(left, px)
            right = max(right, px)
            top = min(top, py)
            bottom = max(bottom, py)
        }
        return intArrayOf(floor(left).toInt() - 1, floor(top).toInt() - 1, ceil(right).toInt() + 2, ceil(bottom).toInt() + 2)
    }

    companion object {
        fun scale(mark: TextMark, picture: PixelSize): Double = MarkShapes.widthPixels(mark.size, picture) / MarkTextPainter.LAYOUT_SIZE

        fun box(mark: TextMark, extent: TextExtent, picture: PixelSize): ImageRect {
            val s = scale(mark, picture)
            val w = (extent.width * s / 2).toFloat()
            val h = (extent.height * s / 2).toFloat()
            return if (mark.upright.swapsAxes) {
                ImageRect(mark.center.x - h, mark.center.y - w, mark.center.x + h, mark.center.y + w)
            } else {
                ImageRect(mark.center.x - w, mark.center.y - h, mark.center.x + w, mark.center.y + h)
            }
        }

        fun of(mark: TextMark, extent: TextExtent, picture: PixelSize, space: MarkSpace): TextPlacement {
            val s = scale(mark, picture)
            val cx = mark.center.x.toDouble()
            val cy = mark.center.y.toDouble()
            val h = max(1.0, MarkShapes.widthPixels(mark.size, picture))
            val centre = space.map(cx, cy)
            val x0 = space.map(cx - h, cy)
            val x1 = space.map(cx + h, cy)
            val y0 = space.map(cx, cy - h)
            val y1 = space.map(cx, cy + h)
            val jxx = (x1.x - x0.x) / (2 * h)
            val jxy = (x1.y - x0.y) / (2 * h)
            val jyx = (y1.x - y0.x) / (2 * h)
            val jyy = (y1.y - y0.y) / (2 * h)
            val upright = mark.upright
            val a: Double
            val d: Double
            val b: Double
            val e: Double
            if (upright.isIdentity) {
                a = jxx * s
                d = jxy * s
                b = jyx * s
                e = jyy * s
            } else {
                val o = EditGeometry.toSource(0.0, 0.0, 2, 2, upright)
                val px = EditGeometry.toSource(1.0, 0.0, 2, 2, upright)
                val py = EditGeometry.toSource(0.0, 1.0, 2, 2, upright)
                val vx = PlanePoint(px.x - o.x, px.y - o.y)
                val vy = PlanePoint(py.x - o.x, py.y - o.y)
                a = (jxx * vx.x + jyx * vx.y) * s
                d = (jxy * vx.x + jyy * vx.y) * s
                b = (jxx * vy.x + jyx * vy.y) * s
                e = (jxy * vy.x + jyy * vy.y) * s
            }
            val hw = extent.width / 2
            val hh = extent.height / 2
            return TextPlacement(doubleArrayOf(a, b, centre.x - a * hw - b * hh, d, e, centre.y - d * hw - e * hh), extent)
        }
    }
}

internal class TextTiles(
    private val painter: MarkTextPainter,
    private val body: MarkTextBody,
    private val mark: TextMark,
    private val color: Int,
    private val placement: TextPlacement,
    arrayWidth: Int,
    arrayHeight: Int,
    private val cache: TileCache,
    tileRows: Int = 0,
) {
    private val box = placement.bounds()
    val left = max(0, box[0])
    val top = max(0, box[1])
    val right = min(arrayWidth, box[2])
    val bottom = min(arrayHeight, box[3])
    private val width = right - left
    private val rows = if (tileRows > 0) tileRows else (TILE_PIXELS / max(1, width)).coerceIn(1, MAX_TILE_ROWS)
    private val plate = if (mark.look == TextLook.PLATE) Plate(placement) else null

    fun paint(pixels: IntArray, arrayWidth: Int, from: Int, to: Int) {
        if (width <= 0) return
        var row = max(from, top)
        val end = min(to, bottom)
        while (row < end) {
            val index = (row - top) / rows
            val tileTop = top + index * rows
            val tileBottom = min(bottom, tileTop + rows)
            val tile = cache.get(this, index) { draw(tileTop, tileBottom - tileTop) }
            val next = min(end, tileBottom)
            plate?.paint(pixels, arrayWidth, row, next, left, right, color)
            MarkRaster.composite(tile, width, left, tileTop, pixels, arrayWidth, row, next)
            row = next
        }
    }

    private fun draw(tileTop: Int, height: Int): IntArray {
        val m = placement.matrix
        val shifted = doubleArrayOf(m[0], m[1], m[2] - left + 0.5, m[3], m[4], m[5] - tileTop + MARGIN + 0.5)
        val drawn = IntArray(width * (height + 2 * MARGIN))
        painter.draw(body, mark.font, mark.look, mark.align, color, shifted, drawn, width, height + 2 * MARGIN)
        return drawn.copyOfRange(MARGIN * width, (MARGIN + height) * width)
    }

    companion object {
        const val TILE_PIXELS = 1 shl 17
        const val MAX_TILE_ROWS = 512
        const val MARGIN = 4
    }
}

private class Plate(placement: TextPlacement) {
    private val m = placement.matrix
    private val det = m[0] * m[4] - m[1] * m[3]
    private val scale = StrictMath.sqrt(kotlin.math.abs(det))
    private val hw = placement.extent.width / 2
    private val hh = placement.extent.height / 2
    private val radius = min(MarkTextPainter.PLATE_RADIUS * MarkTextPainter.LAYOUT_SIZE.toDouble(), min(hw, hh))

    fun paint(pixels: IntArray, width: Int, from: Int, to: Int, left: Int, right: Int, color: Int) {
        for (row in from until to) {
            val py = row - m[5]
            var index = row * width + left
            for (column in left until right) {
                val px = column - m[2]
                val lx = (m[4] * px - m[1] * py) / det - hw
                val ly = (-m[3] * px + m[0] * py) / det - hh
                val qx = kotlin.math.abs(lx) - (hw - radius)
                val qy = kotlin.math.abs(ly) - (hh - radius)
                val ox = max(qx, 0.0)
                val oy = max(qy, 0.0)
                val d = (StrictMath.sqrt(ox * ox + oy * oy) + min(max(qx, qy), 0.0) - radius) * scale
                val c = ((0.5 - d).coerceIn(0.0, 1.0) * MarkRaster.ONE + 0.5).toInt()
                if (c > 0) pixels[index] = MarkRaster.blend(pixels[index], color, c)
                index++
            }
        }
    }
}

internal class TileCache(private val capacity: Int = CAPACITY) {
    private val kept = object : LinkedHashMap<Pair<TextTiles, Int>, IntArray>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<TextTiles, Int>, IntArray>?) = size > capacity
    }

    fun get(text: TextTiles, index: Int, draw: () -> IntArray): IntArray = synchronized(this) {
        kept.getOrPut(text to index, draw)
    }

    companion object {
        const val CAPACITY = 16

        const val BYTES = 4L * TextTiles.TILE_PIXELS * (CAPACITY + 4)
    }
}
