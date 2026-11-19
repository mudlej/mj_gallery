package com.mudlej.mjgallery.media.edit

import kotlin.math.max
import kotlin.math.min

data class PixelSize(val width: Int, val height: Int)

object EditGeometry {
    fun displaySize(sourceWidth: Int, sourceHeight: Int, orientation: EditOrientation): PixelSize =
        if (orientation.swapsAxes) PixelSize(sourceHeight, sourceWidth) else PixelSize(sourceWidth, sourceHeight)

    fun toDisplay(crop: EditCrop, sourceWidth: Int, sourceHeight: Int, orientation: EditOrientation): EditCrop {
        val a = forward(crop.left, crop.top, sourceWidth, sourceHeight, orientation)
        val b = forward(crop.right, crop.bottom, sourceWidth, sourceHeight, orientation)
        return normalized(a, b)
    }

    fun toSource(displayRect: EditCrop, sourceWidth: Int, sourceHeight: Int, orientation: EditOrientation): EditCrop {
        val a = inverse(displayRect.left, displayRect.top, sourceWidth, sourceHeight, orientation)
        val b = inverse(displayRect.right, displayRect.bottom, sourceWidth, sourceHeight, orientation)
        return normalized(a, b)
    }

    fun orient(pixels: IntArray, width: Int, height: Int, orientation: EditOrientation): IntArray =
        IntArray(width * height).also { orientInto(pixels, width, height, orientation, it) }

    internal fun orientInto(source: IntArray, width: Int, height: Int, orientation: EditOrientation, target: IntArray) {
        require(source.size >= width * height && target.size >= width * height)
        if (orientation.isIdentity) {
            System.arraycopy(source, 0, target, 0, width * height)
            return
        }
        val outWidth = displaySize(width, height, orientation).width
        val base = index(0, 0, width, height, outWidth, orientation)
        val stepX = index(1, 0, width, height, outWidth, orientation) - base
        val stepY = index(0, 1, width, height, outWidth, orientation) - base
        var from = 0
        for (y in 0 until height) {
            var to = base + y * stepY
            for (x in 0 until width) {
                target[to] = source[from++]
                to += stepX
            }
        }
    }

    private fun index(x: Int, y: Int, width: Int, height: Int, outWidth: Int, orientation: EditOrientation): Int {
        val mx = if (orientation.mirrored) width - 1 - x else x
        return when (orientation.quarterTurns) {
            0 -> y * outWidth + mx
            1 -> mx * outWidth + (height - 1 - y)
            2 -> (height - 1 - y) * outWidth + (width - 1 - mx)
            else -> (width - 1 - mx) * outWidth + y
        }
    }

    private fun forward(x: Int, y: Int, width: Int, height: Int, orientation: EditOrientation): Long {
        val mx = if (orientation.mirrored) width - x else x
        return when (orientation.quarterTurns) {
            0 -> pack(mx, y)
            1 -> pack(height - y, mx)
            2 -> pack(width - mx, height - y)
            else -> pack(y, width - mx)
        }
    }

    private fun inverse(x: Int, y: Int, width: Int, height: Int, orientation: EditOrientation): Long {
        val sx: Int
        val sy: Int
        when (orientation.quarterTurns) {
            0 -> { sx = x; sy = y }
            1 -> { sx = y; sy = height - x }
            2 -> { sx = width - x; sy = height - y }
            else -> { sx = width - y; sy = x }
        }
        return pack(if (orientation.mirrored) width - sx else sx, sy)
    }

    private fun pack(x: Int, y: Int): Long = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)

    private fun normalized(a: Long, b: Long): EditCrop {
        val ax = (a shr 32).toInt()
        val ay = a.toInt()
        val bx = (b shr 32).toInt()
        val by = b.toInt()
        return EditCrop(min(ax, bx), min(ay, by), max(ax, bx), max(ay, by))
    }
}
