package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal fun interface MarkSpace {
    fun map(x: Double, y: Double): PlanePoint

    companion object {
        val SOURCE = MarkSpace { x, y -> PlanePoint(x, y) }

        fun array(warp: PictureWarp?, frame: StageFrame) = MarkSpace { x, y ->
            val p = warp?.toPicture(x, y) ?: PlanePoint(x, y)
            PlanePoint((p.x - frame.left) / frame.stepX - 0.5, (p.y - frame.top) / frame.stepY - 0.5)
        }
    }
}

internal class InkLine(val points: DoubleArray, val closed: Boolean) {
    val count: Int get() = points.size / 2
}

internal class InkShape(val lines: List<InkLine>, val radius: Double, val color: Int, val opacity: Int) {
    val left: Double
    val top: Double
    val right: Double
    val bottom: Double

    init {
        var l = Double.POSITIVE_INFINITY
        var t = Double.POSITIVE_INFINITY
        var r = Double.NEGATIVE_INFINITY
        var b = Double.NEGATIVE_INFINITY
        for (line in lines) for (i in 0 until line.count) {
            l = min(l, line.points[2 * i])
            r = max(r, line.points[2 * i])
            t = min(t, line.points[2 * i + 1])
            b = max(b, line.points[2 * i + 1])
        }
        val reach = radius + 1
        left = l - reach
        top = t - reach
        right = r + reach
        bottom = b + reach
    }
}

internal object MarkShapes {
    const val HEAD = 4.5
    const val HEAD_ANGLE = 0.5
    const val ELLIPSE_ERROR = 0.05
    const val HIGHLIGHTER_OPACITY = MarkRaster.ONE / 2

    fun widthPixels(width: Float, picture: PixelSize): Double = width.toDouble() * min(picture.width, picture.height)

    fun lines(mark: MarkItem, picture: PixelSize, points: FloatArray? = null): List<InkLine> = when (mark) {
        is StrokeMark -> {
            val fractions = points ?: floatArrayOf(0f, 0f)
            val b = mark.bounds
            listOf(InkLine(DoubleArray(fractions.size) { i ->
                if (i % 2 == 0) b.left + fractions[i].toDouble() * b.width else b.top + fractions[i].toDouble() * b.height
            }, closed = false))
        }
        is LineMark -> buildList {
            val ax = mark.start.x.toDouble()
            val ay = mark.start.y.toDouble()
            val bx = mark.end.x.toDouble()
            val by = mark.end.y.toDouble()
            add(InkLine(doubleArrayOf(ax, ay, bx, by), closed = false))
            if (mark.arrow) head(ax, ay, bx, by, widthPixels(mark.width, picture))?.let(::add)
        }
        is ShapeMark -> {
            val f = mark.frame
            if (mark.shape == EditShape.RECTANGLE) listOf(box(f)) else listOf(ellipse(f))
        }
        is PictureMark -> listOf(box(mark.frame))
        is TextMark -> emptyList()
    }

    private fun box(f: ImageRect) = InkLine(doubleArrayOf(f.left.toDouble(), f.top.toDouble(), f.right.toDouble(), f.top.toDouble(),
        f.right.toDouble(), f.bottom.toDouble(), f.left.toDouble(), f.bottom.toDouble()), closed = true)

    private fun head(ax: Double, ay: Double, bx: Double, by: Double, width: Double): InkLine? {
        val dx = bx - ax
        val dy = by - ay
        val length = StrictMath.sqrt(dx * dx + dy * dy)
        if (length <= 0.0) return null
        val size = min(HEAD * width, 0.45 * length).coerceAtLeast(width)
        val ux = dx / length
        val uy = dy / length
        val cos = StrictMath.cos(HEAD_ANGLE)
        val sin = StrictMath.sin(HEAD_ANGLE)
        val lx = -(ux * cos - uy * sin) * size
        val ly = -(uy * cos + ux * sin) * size
        val rx = -(ux * cos + uy * sin) * size
        val ry = -(uy * cos - ux * sin) * size
        return InkLine(doubleArrayOf(bx + lx, by + ly, bx, by, bx + rx, by + ry), closed = false)
    }

    fun ellipse(frame: ImageRect): InkLine {
        val rx = frame.width / 2.0
        val ry = frame.height / 2.0
        val cx = frame.left + rx
        val cy = frame.top + ry
        val radius = max(rx, ry)
        val count = if (radius <= ELLIPSE_ERROR) 4 else {
            val angle = StrictMath.acos(1 - ELLIPSE_ERROR / radius)
            (StrictMath.ceil(StrictMath.PI / angle).toInt()).coerceIn(16, 4096)
        }
        val points = DoubleArray(2 * count)
        for (i in 0 until count) {
            val a = 2 * StrictMath.PI * i / count
            points[2 * i] = cx + rx * StrictMath.cos(a)
            points[2 * i + 1] = cy + ry * StrictMath.sin(a)
        }
        return InkLine(points, closed = true)
    }

    fun shape(lines: List<InkLine>, widthPixels: Double, centre: PlanePoint, space: MarkSpace, color: Int, opacity: Int,
        grow: Double = 0.0): InkShape {
        val mapped = lines.map { line ->
            val out = DoubleArray(line.points.size)
            for (i in 0 until line.count) {
                val p = space.map(line.points[2 * i], line.points[2 * i + 1])
                out[2 * i] = p.x
                out[2 * i + 1] = p.y
            }
            InkLine(out, line.closed)
        }
        return InkShape(mapped, widthPixels / 2 * scale(space, centre, max(1.0, widthPixels)) + grow, color, opacity)
    }

    fun scale(space: MarkSpace, at: PlanePoint, h: Double): Double {
        val x0 = space.map(at.x - h, at.y)
        val x1 = space.map(at.x + h, at.y)
        val y0 = space.map(at.x, at.y - h)
        val y1 = space.map(at.x, at.y + h)
        val det = ((x1.x - x0.x) * (y1.y - y0.y) - (x1.y - x0.y) * (y1.x - y0.x)) / (4 * h * h)
        return StrictMath.sqrt(abs(det))
    }

    fun extent(mark: MarkItem): ImageRect? = when (mark) {
        is StrokeMark -> mark.bounds
        is LineMark -> ImageRect(min(mark.start.x, mark.end.x), min(mark.start.y, mark.end.y), max(mark.start.x, mark.end.x),
            max(mark.start.y, mark.end.y))
        is ShapeMark -> mark.frame
        is PictureMark -> mark.frame
        is TextMark -> null
    }
}
