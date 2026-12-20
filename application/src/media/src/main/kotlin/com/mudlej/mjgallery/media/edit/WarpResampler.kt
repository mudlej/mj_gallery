package com.mudlej.mjgallery.media.edit

import kotlin.math.floor

internal class WarpTaps(
    val pixels: IntArray,
    val width: Int,
    val height: Int,
    val originX: Double = 0.0,
    val originY: Double = 0.0,
    val scaleX: Double = 1.0,
    val scaleY: Double = 1.0,
)

internal object WarpResampler {
    private const val PHASES = 256
    private const val A = -0.5

    private val weights = FloatArray((PHASES + 1) * 4).also { table ->
        for (phase in 0..PHASES) {
            val t = phase.toDouble() / PHASES
            val w0 = kernel(1 + t)
            val w2 = kernel(1 - t)
            val w3 = kernel(2 - t)
            table[phase * 4] = w0.toFloat()
            table[phase * 4 + 2] = w2.toFloat()
            table[phase * 4 + 3] = w3.toFloat()
            table[phase * 4 + 1] = (1.0 - w0.toFloat() - w2.toFloat() - w3.toFloat()).toFloat()
        }
    }

    private fun kernel(x: Double): Double = when {
        x <= 1 -> ((A + 2) * x - (A + 3)) * x * x + 1
        x < 2 -> ((A * x - 5 * A) * x + 8 * A) * x - 4 * A
        else -> 0.0
    }

    suspend fun run(warp: PictureWarp, taps: WarpTaps, frame: StageFrame, out: IntArray, clear: Boolean) =
        parallelRows(frame.height, frame.width) { from, to -> rows(warp, taps, frame, out, from, to, clear) }

    fun rows(warp: PictureWarp, taps: WarpTaps, frame: StageFrame, out: IntArray, from: Int, to: Int, clear: Boolean) {
        val m = warp.inverse
        val sourceWidth = warp.width.toDouble()
        val sourceHeight = warp.height.toDouble()
        val pixels = taps.pixels
        val tw = taps.width
        val lastX = tw - 1
        val lastY = taps.height - 1
        val table = weights
        val left = frame.left
        val stepX = frame.stepX
        val width = frame.width
        val originX = taps.originX
        val originY = taps.originY
        val scaleX = taps.scaleX
        val scaleY = taps.scaleY
        val highX = tw + 4.0
        val highY = taps.height + 4.0
        val m0 = m[0]
        val m3 = m[3]
        val m6 = m[6]
        val columns = IntArray(4)
        val wx = FloatArray(4)
        for (row in from until to) {
            val py = frame.y(row)
            val nx = m[1] * py + m[2]
            val ny = m[4] * py + m[5]
            val nw = m[7] * py + m[8]
            var index = row * width
            for (column in 0 until width) {
                val px = left + (column + 0.5) * stepX
                val w = m6 * px + nw
                val sx = (m0 * px + nx) / w
                val sy = (m3 * px + ny) / w
                if (clear && (w <= PictureWarp.HORIZON || sx < 0 || sy < 0 || sx > sourceWidth || sy > sourceHeight)) {
                    out[index++] = 0
                    continue
                }
                val u = (sx - originX) * scaleX - 0.5
                val v = (sy - originY) * scaleY - 0.5
                val uf = floor(u)
                val vf = floor(v)
                var i0 = uf.coerceIn(-4.0, highX).toInt()
                var j0 = vf.coerceIn(-4.0, highY).toInt()
                var p = ((u - uf) * PHASES + 0.5).toInt().coerceIn(0, PHASES)
                var q = ((v - vf) * PHASES + 0.5).toInt().coerceIn(0, PHASES)
                if (p == PHASES) { i0++; p = 0 }
                if (q == PHASES) { j0++; q = 0 }
                val inside = i0 >= 1 && i0 + 2 <= lastX
                val c0 = if (inside) i0 - 1 else (i0 - 1).coerceIn(0, lastX)
                val c1 = if (inside) i0 else i0.coerceIn(0, lastX)
                val c2 = if (inside) i0 + 1 else (i0 + 1).coerceIn(0, lastX)
                val c3 = if (inside) i0 + 2 else (i0 + 2).coerceIn(0, lastX)
                val x0 = table[p * 4]
                val x1 = table[p * 4 + 1]
                val x2 = table[p * 4 + 2]
                val x3 = table[p * 4 + 3]
                val qa = q * 4
                var opaque = -1
                var r = 0f
                var g = 0f
                var b = 0f
                for (k in 0..3) {
                    val base = (j0 - 1 + k).coerceIn(0, lastY) * tw
                    val a0 = pixels[base + c0]
                    val a1 = pixels[base + c1]
                    val a2 = pixels[base + c2]
                    val a3 = pixels[base + c3]
                    opaque = opaque and a0 and a1 and a2 and a3
                    val wy = table[qa + k]
                    r += wy * (x0 * ((a0 shr 16) and 0xff) + x1 * ((a1 shr 16) and 0xff) + x2 * ((a2 shr 16) and 0xff) + x3 * ((a3 shr 16) and 0xff))
                    g += wy * (x0 * ((a0 shr 8) and 0xff) + x1 * ((a1 shr 8) and 0xff) + x2 * ((a2 shr 8) and 0xff) + x3 * ((a3 shr 8) and 0xff))
                    b += wy * (x0 * (a0 and 0xff) + x1 * (a1 and 0xff) + x2 * (a2 and 0xff) + x3 * (a3 and 0xff))
                }
                out[index++] = if (opaque ushr 24 == 0xff) (0xff shl 24) or (level(r) shl 16) or (level(g) shl 8) or level(b)
                    else premultiplied(pixels, tw, lastY, j0, c0, c1, c2, c3, x0, x1, x2, x3, q, columns, wx)
            }
        }
    }

    private fun premultiplied(pixels: IntArray, tw: Int, lastY: Int, j0: Int, c0: Int, c1: Int, c2: Int, c3: Int,
        x0: Float, x1: Float, x2: Float, x3: Float, q: Int, columns: IntArray, wx: FloatArray): Int {
        var alpha = 0f
        var r = 0f
        var g = 0f
        var b = 0f
        columns[0] = c0
        columns[1] = c1
        columns[2] = c2
        columns[3] = c3
        wx[0] = x0
        wx[1] = x1
        wx[2] = x2
        wx[3] = x3
        for (k in 0..3) {
            val base = (j0 - 1 + k).coerceIn(0, lastY) * tw
            val wy = weights[q * 4 + k]
            for (i in 0..3) {
                val pixel = pixels[base + columns[i]]
                val a = (pixel ushr 24).toFloat()
                val w = wy * wx[i]
                alpha += w * a
                r += w * a * ((pixel shr 16) and 0xff)
                g += w * a * ((pixel shr 8) and 0xff)
                b += w * a * (pixel and 0xff)
            }
        }
        val a = level(alpha)
        if (a == 0 || alpha <= 0f) return 0
        return (a shl 24) or (level(r / alpha) shl 16) or (level(g / alpha) shl 8) or level(b / alpha)
    }

    private fun level(value: Float): Int = (value + 0.5f).toInt().coerceIn(0, 255)

    fun weight(phase: Int, tap: Int): Float = weights[phase * 4 + tap]
}
