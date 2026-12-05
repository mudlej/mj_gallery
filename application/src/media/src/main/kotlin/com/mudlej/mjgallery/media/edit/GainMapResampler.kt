package com.mudlej.mjgallery.media.edit

import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

internal class GainPlane(val width: Int, val height: Int, val channels: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0 && (channels == 1 || channels == 3) && pixels.size >= width * height)
    }
}

internal class GainEncoding(val ratioMin: FloatArray, val ratioMax: FloatArray, val gamma: FloatArray)

internal object GainMapResampler {
    fun span(crop: Int, picture: Int, map: Int): Int = maxOf(1L, (2L * crop * map + picture) / (2L * picture)).toInt()

    fun size(crop: EditCrop, pictureWidth: Int, pictureHeight: Int, mapWidth: Int, mapHeight: Int, orientation: EditOrientation): PixelSize =
        EditGeometry.displaySize(span(crop.width, pictureWidth, mapWidth), span(crop.height, pictureHeight, mapHeight), orientation)

    fun carry(map: GainPlane, pictureWidth: Int, pictureHeight: Int, crop: EditCrop, orientation: EditOrientation): GainPlane {
        require(crop.left >= 0 && crop.top >= 0 && crop.right <= pictureWidth && crop.bottom <= pictureHeight && crop.width > 0 && crop.height > 0)
        val cropped = if (crop.isFull(pictureWidth, pictureHeight)) map else crop(map, pictureWidth, pictureHeight, crop)
        if (orientation.isIdentity) return cropped
        val size = EditGeometry.displaySize(cropped.width, cropped.height, orientation)
        val turned = IntArray(size.width * size.height)
        EditGeometry.orientInto(cropped.pixels, cropped.width, cropped.height, orientation, turned)
        return GainPlane(size.width, size.height, cropped.channels, turned)
    }

    fun carry(map: GainPlane, pictureWidth: Int, pictureHeight: Int, crop: EditCrop, orientation: EditOrientation, warp: PictureWarp?): GainPlane {
        if (warp == null) return carry(map, pictureWidth, pictureHeight, crop, orientation)
        val warped = warped(map, pictureWidth, pictureHeight, crop, warp)
        if (orientation.isIdentity) return warped
        val size = EditGeometry.displaySize(warped.width, warped.height, orientation)
        val turned = IntArray(size.width * size.height)
        EditGeometry.orientInto(warped.pixels, warped.width, warped.height, orientation, turned)
        return GainPlane(size.width, size.height, warped.channels, turned)
    }

    fun scaled(map: GainPlane, width: Int, height: Int): GainPlane {
        val out = IntArray(width * height)
        val sx = map.width.toDouble() / width
        val sy = map.height.toDouble() / height
        for (y in 0 until height) for (x in 0 until width) out[y * width + x] = sample(map, (x + 0.5) * sx - 0.5, (y + 0.5) * sy - 0.5)
        return GainPlane(width, height, map.channels, out)
    }

    fun warped(map: GainPlane, pictureWidth: Int, pictureHeight: Int, area: EditCrop, warp: PictureWarp): GainPlane {
        val width = span(area.width, pictureWidth, map.width)
        val height = span(area.height, pictureHeight, map.height)
        val sx = map.width.toDouble() / pictureWidth
        val sy = map.height.toDouble() / pictureHeight
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val py = area.top + (y + 0.5) * area.height / height
            for (x in 0 until width) {
                val point = warp.toSource(area.left + (x + 0.5) * area.width / width, py)
                out[y * width + x] = if (point == null) sample(map, 0.0, 0.0) else sample(map, point.x * sx - 0.5, point.y * sy - 0.5)
            }
        }
        return GainPlane(width, height, map.channels, out)
    }

    private fun crop(map: GainPlane, pictureWidth: Int, pictureHeight: Int, crop: EditCrop): GainPlane {
        val width = span(crop.width, pictureWidth, map.width)
        val height = span(crop.height, pictureHeight, map.height)
        val xs = Axis(crop.left, crop.width, width, pictureWidth, map.width)
        val ys = Axis(crop.top, crop.height, height, pictureHeight, map.height)
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) out[row + x] = bilinear(map, xs.index[x], xs.weight[x], ys.index[y], ys.weight[y])
        }
        return GainPlane(width, height, map.channels, out)
    }

    private class Axis(start: Int, length: Int, count: Int, picture: Int, map: Int) {
        val index = IntArray(count)
        val weight = DoubleArray(count)

        init {
            val denominator = 2L * picture * count
            for (i in 0 until count) {
                val numerator = (2L * start * count + (2L * i + 1) * length) * map - picture.toLong() * count
                val whole = Math.floorDiv(numerator, denominator)
                index[i] = whole.toInt()
                weight[i] = (numerator - whole * denominator).toDouble() / denominator
            }
        }
    }

    fun bilinear(map: GainPlane, x0: Int, fx: Double, y0: Int, fy: Double): Int {
        val left = x0.coerceIn(0, map.width - 1)
        val right = (x0 + 1).coerceIn(0, map.width - 1)
        val top = y0.coerceIn(0, map.height - 1) * map.width
        val bottom = (y0 + 1).coerceIn(0, map.height - 1) * map.width
        val pixels = map.pixels
        val a = pixels[top + left]
        val b = pixels[top + right]
        val c = pixels[bottom + left]
        val d = pixels[bottom + right]
        if (map.channels == 1) return mix(a, b, c, d, 0, fx, fy)
        return (0xff shl 24) or (mix(a, b, c, d, 16, fx, fy) shl 16) or (mix(a, b, c, d, 8, fx, fy) shl 8) or mix(a, b, c, d, 0, fx, fy)
    }

    fun sample(map: GainPlane, x: Double, y: Double): Int {
        val x0 = floor(x)
        val y0 = floor(y)
        return bilinear(map, x0.toInt(), x - x0, y0.toInt(), y - y0)
    }

    private fun mix(a: Int, b: Int, c: Int, d: Int, shift: Int, fx: Double, fy: Double): Int {
        val top = ((a shr shift) and 0xff) * (1 - fx) + ((b shr shift) and 0xff) * fx
        val bottom = ((c shr shift) and 0xff) * (1 - fx) + ((d shr shift) and 0xff) * fx
        return floor(top * (1 - fy) + bottom * fy + 0.5).toInt().coerceIn(0, 255)
    }

    fun neutral(encoding: GainEncoding, channels: Int): Int {
        fun channel(index: Int): Int {
            val low = ln(encoding.ratioMin[index].toDouble())
            val high = ln(encoding.ratioMax[index].toDouble())
            val position = if (high == low) 0.0 else (-low / (high - low)).coerceIn(0.0, 1.0)
            val stored = position.pow(1.0 / encoding.gamma[index])
            return floor(stored * 255 + 0.5).toInt().coerceIn(0, 255)
        }
        if (channels == 1) return channel(0)
        return (0xff shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
    }

    fun fill(map: GainPlane, pictureWidth: Int, pictureHeight: Int, area: EditCrop, value: Int) {
        val left = Math.floorDiv(2L * area.left * map.width + pictureWidth - 1, 2L * pictureWidth).toInt().coerceAtLeast(0)
        val right = Math.floorDiv(2L * area.right * map.width + pictureWidth - 1, 2L * pictureWidth).toInt().coerceAtMost(map.width)
        val top = Math.floorDiv(2L * area.top * map.height + pictureHeight - 1, 2L * pictureHeight).toInt().coerceAtLeast(0)
        val bottom = Math.floorDiv(2L * area.bottom * map.height + pictureHeight - 1, 2L * pictureHeight).toInt().coerceAtMost(map.height)
        for (y in top until bottom) java.util.Arrays.fill(map.pixels, y * map.width + left, y * map.width + maxOf(left, right), value)
    }
}
