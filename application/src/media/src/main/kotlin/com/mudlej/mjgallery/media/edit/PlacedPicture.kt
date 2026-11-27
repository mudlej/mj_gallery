package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun interface PictureDecoder {
    fun decode(bytes: ByteArray, size: PixelSize): IntArray?
}

object PicturePolicy {
    const val MAX_SIDE = 2048
    const val MIN_SIDE = 64
    const val MAX_BYTES = 3 shl 20
    const val TOTAL_PIXELS = 16L shl 20
    const val JPEG_QUALITY = 92

    fun size(width: Int, height: Int): PixelSize {
        val scale = min(1.0, MAX_SIDE.toDouble() / max(width, height))
        return PixelSize((width * scale).roundToInt().coerceIn(1, MAX_SIDE), (height * scale).roundToInt().coerceIn(1, MAX_SIDE))
    }

    fun smaller(size: PixelSize): PixelSize? {
        if (max(size.width, size.height) <= MIN_SIDE) return null
        return PixelSize(max(1, size.width * 3 / 4), max(1, size.height * 3 / 4))
    }

    fun lossless(translucent: Boolean): Boolean = translucent

    fun used(recipe: EditRecipe): Long = distinct(recipe).sumOf { it.width.toLong() * it.height }

    fun renderBytes(recipe: EditRecipe): Long = heldBytes(recipe) +
        (distinct(recipe).maxOfOrNull { 4L * it.width * it.height + MAX_BYTES } ?: 0L)

    internal fun heldBytes(recipe: EditRecipe): Long = distinct(recipe).sumOf { PictureTexture.bytes(it.width, it.height) }

    fun importBytes(size: PixelSize): Long = 8L * size.width * size.height + 2L * MAX_BYTES + PictureTexture.bytes(size.width, size.height)

    private fun distinct(recipe: EditRecipe): Collection<PixelSize> =
        recipe.marks.filterIsInstance<PictureMark>().associate { it.content to it.pixels }.values
}

internal class PictureTexture private constructor(val width: Int, val height: Int, private val levels: List<IntArray>,
    private val widths: IntArray, private val heights: IntArray) {

    fun level(ratio: Double): Int {
        var level = 0
        while (level < levels.lastIndex && ratio > SHARPEST * (width.toDouble() / widths[level])) level++
        return level
    }

    fun sample(level: Int, u: Double, v: Double): Int {
        val w = widths[level]
        val h = heights[level]
        val pixels = levels[level]
        val x = u * w - 0.5
        val y = v * h - 0.5
        val fx = floor(x)
        val fy = floor(y)
        val wx = ((x - fx) * WEIGHT + 0.5).toInt()
        val wy = ((y - fy) * WEIGHT + 0.5).toInt()
        val x0 = fx.toInt().coerceIn(0, w - 1)
        val x1 = (fx.toInt() + 1).coerceIn(0, w - 1)
        val y0 = fy.toInt().coerceIn(0, h - 1) * w
        val y1 = (fy.toInt() + 1).coerceIn(0, h - 1) * w
        val a = pixels[y0 + x0]
        val b = pixels[y0 + x1]
        val c = pixels[y1 + x0]
        val d = pixels[y1 + x1]
        if (a == b && a == c && a == d) return a
        fun channel(shift: Int): Int {
            val top = ((a ushr shift) and 0xff) * (WEIGHT - wx) + ((b ushr shift) and 0xff) * wx
            val bottom = ((c ushr shift) and 0xff) * (WEIGHT - wx) + ((d ushr shift) and 0xff) * wx
            return (top * (WEIGHT - wy) + bottom * wy + (WEIGHT * WEIGHT shr 1)) / (WEIGHT * WEIGHT)
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    companion object {
        const val SHARPEST = 1.5
        private const val WEIGHT = 256

        fun bytes(width: Int, height: Int): Long {
            var total = 0L
            var w = width
            var h = height
            while (true) {
                total += 4L * w * h
                if (w == 1 && h == 1) return total
                w = (w + 1) / 2
                h = (h + 1) / 2
            }
        }

        fun of(pixels: IntArray, width: Int, height: Int, ink: (Int) -> Int): PictureTexture {
            require(width > 0 && height > 0 && pixels.size == width * height)
            var last = 0
            var inked = 0
            for (i in pixels.indices) {
                val p = pixels[i]
                val alpha = p ushr 24
                if (alpha == 0) {
                    pixels[i] = 0
                    continue
                }
                if (p != last) {
                    last = p
                    inked = ink(p or OPAQUE_BLACK)
                }
                pixels[i] = if (alpha == 255) inked else (alpha shl 24) or (scaled(inked shr 16, alpha) shl 16) or
                    (scaled(inked shr 8, alpha) shl 8) or scaled(inked, alpha)
            }
            val levels = arrayListOf(pixels)
            val widths = arrayListOf(width)
            val heights = arrayListOf(height)
            while (widths.last() > 1 || heights.last() > 1) {
                val w = (widths.last() + 1) / 2
                val h = (heights.last() + 1) / 2
                levels += halved(levels.last(), widths.last(), heights.last(), w, h)
                widths += w
                heights += h
            }
            return PictureTexture(width, height, levels, widths.toIntArray(), heights.toIntArray())
        }

        private fun scaled(channel: Int, alpha: Int): Int = ((channel and 0xff) * alpha + 127) / 255

        private fun halved(from: IntArray, fromWidth: Int, fromHeight: Int, w: Int, h: Int): IntArray {
            val out = IntArray(w * h)
            val total = fromWidth.toLong() * fromHeight
            val half = total / 2
            for (y in 0 until h) {
                val top = y * fromHeight
                val bottom = top + fromHeight
                for (x in 0 until w) {
                    val left = x * fromWidth
                    val right = left + fromWidth
                    var a = 0L
                    var r = 0L
                    var g = 0L
                    var b = 0L
                    for (sy in top / h..(bottom - 1) / h) {
                        val wy = min(bottom, (sy + 1) * h) - max(top, sy * h)
                        for (sx in left / w..(right - 1) / w) {
                            val weight = (wy * (min(right, (sx + 1) * w) - max(left, sx * w))).toLong()
                            val p = from[sy * fromWidth + sx]
                            a += weight * (p ushr 24)
                            r += weight * ((p shr 16) and 0xff)
                            g += weight * ((p shr 8) and 0xff)
                            b += weight * (p and 0xff)
                        }
                    }
                    out[y * w + x] = (((a + half) / total).toInt() shl 24) or (((r + half) / total).toInt() shl 16) or
                        (((g + half) / total).toInt() shl 8) or ((b + half) / total).toInt()
                }
            }
            return out
        }
    }
}

internal class PictureTextures(private val decoder: PictureDecoder?, private val ink: (Int) -> Int) {
    private val kept = HashMap<ContentHash, PictureTexture>()
    private val mutex = Mutex()

    suspend fun of(marks: List<PictureMark>, contents: EditContents): Map<ContentHash, PictureTexture> = mutex.withLock {
        val wanted = marks.associate { it.content to it.pixels }
        kept.keys.retainAll(wanted.keys)
        for ((hash, size) in wanted) {
            if (kept[hash]?.let { it.width == size.width && it.height == size.height } == true) continue
            kept.remove(hash)
            val bytes = contents.read(hash) ?: continue
            val pixels = decoder?.decode(bytes, size)?.takeIf { it.size == size.width * size.height } ?: continue
            kept[hash] = PictureTexture.of(pixels, size.width, size.height, ink)
        }
        HashMap(kept)
    }
}

internal class PlacedPicture(mark: PictureMark, private val texture: PictureTexture, private val warp: PictureWarp?,
    private val frame: StageFrame) {
    private val f = mark.frame
    private val level: Int
    private val edgeX: Double
    private val edgeY: Double
    private val left: Int
    private val top: Int
    private val right: Int
    private val bottom: Int
    private val u0: Double
    private val ua: Double
    private val ub: Double
    private val v0: Double
    private val va: Double
    private val vb: Double

    init {
        val cx = (f.left + f.right) / 2.0
        val cy = (f.top + f.bottom) / 2.0
        val scale = warp?.let { w -> MarkShapes.scale(MarkSpace { x, y -> w.toPicture(x, y) }, PlanePoint(cx, cy), max(1.0, min(f.width, f.height) / 2.0)) } ?: 1.0
        val swaps = mark.upright.swapsAxes
        val across = (if (swaps) texture.height else texture.width) / f.width.toDouble()
        val down = (if (swaps) texture.width else texture.height) / f.height.toDouble()
        level = texture.level(max(across * frame.stepX, down * frame.stepY) / scale)
        edgeX = scale / frame.stepX
        edgeY = scale / frame.stepY
        val space = MarkSpace.array(warp, frame)
        val corners = listOf(space.map(f.left.toDouble(), f.top.toDouble()), space.map(f.right.toDouble(), f.top.toDouble()),
            space.map(f.right.toDouble(), f.bottom.toDouble()), space.map(f.left.toDouble(), f.bottom.toDouble()))
        val drawable = f.width > 0f && f.height > 0f && scale > 0.0 && corners.all { it.x.isFinite() && it.y.isFinite() }
        left = if (drawable) max(0, floor(corners.minOf { it.x }).toInt() - 1) else 0
        top = if (drawable) max(0, floor(corners.minOf { it.y }).toInt() - 1) else 0
        right = if (drawable) min(frame.width, ceil(corners.maxOf { it.x }).toInt() + 2) else 0
        bottom = if (drawable) min(frame.height, ceil(corners.maxOf { it.y }).toInt() + 2) else 0
        val origin = EditGeometry.toDisplay(0.0, 0.0, 1, 1, mark.upright)
        val x = EditGeometry.toDisplay(1.0, 0.0, 1, 1, mark.upright)
        val y = EditGeometry.toDisplay(0.0, 1.0, 1, 1, mark.upright)
        u0 = origin.x
        ua = x.x - origin.x
        ub = y.x - origin.x
        v0 = origin.y
        va = x.y - origin.y
        vb = y.y - origin.y
    }

    fun paint(pixels: IntArray, width: Int, from: Int, to: Int) {
        val inverse = warp?.inverse
        for (row in max(from, top) until min(to, bottom)) {
            val py = frame.y(row)
            var index = row * width + left
            for (column in left until right) {
                val at = index++
                val px = frame.x(column)
                var sx = px
                var sy = py
                if (inverse != null) {
                    val w = inverse[6] * px + inverse[7] * py + inverse[8]
                    if (w <= PictureWarp.HORIZON) continue
                    sx = (inverse[0] * px + inverse[1] * py + inverse[2]) / w
                    sy = (inverse[3] * px + inverse[4] * py + inverse[5]) / w
                }
                val coverX = share((sx - f.left) * edgeX) + share((f.right - sx) * edgeX) - 1.0
                if (coverX <= 0.0) continue
                val coverY = share((sy - f.top) * edgeY) + share((f.bottom - sy) * edgeY) - 1.0
                if (coverY <= 0.0) continue
                val a = ((sx - f.left) / f.width).coerceIn(0.0, 1.0)
                val b = ((sy - f.top) / f.height).coerceIn(0.0, 1.0)
                val texel = texture.sample(level, u0 + ua * a + ub * b, v0 + va * a + vb * b)
                val alpha = texel ushr 24
                if (alpha == 0) continue
                val cover = (coverX * coverY * MarkRaster.ONE + 0.5).toInt()
                val color = if (alpha == 255) texel else (unscaled(texel shr 16, alpha) shl 16) or (unscaled(texel shr 8, alpha) shl 8) or
                    unscaled(texel, alpha)
                pixels[at] = MarkRaster.blend(pixels[at], color, (alpha * cover + 127) / 255)
            }
        }
    }

    private fun share(inside: Double): Double = (inside + 0.5).coerceIn(0.0, 1.0)

    private fun unscaled(channel: Int, alpha: Int): Int = min(255, ((channel and 0xff) * 255 + alpha / 2) / alpha)
}
