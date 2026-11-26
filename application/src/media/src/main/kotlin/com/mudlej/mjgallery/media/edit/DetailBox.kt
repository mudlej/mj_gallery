package com.mudlej.mjgallery.media.edit

internal class BoxRadius private constructor(val whole: Int, val part: Int) {
    val reach: Int get() = if (part == 0) whole else whole + 1
    val weight: Int get() = 16 * (2 * whole + 1) + 2 * part
    val isIdentity: Boolean get() = whole == 0 && part == 0

    companion object {
        const val MAX_WHOLE = 31

        fun of(radius: Double): BoxRadius {
            val sixteenths = (radius * 16 + 0.5).toInt().coerceIn(0, MAX_WHOLE * 16 + 15)
            return BoxRadius(sixteenths / 16, sixteenths % 16)
        }

        fun bytes(radius: BoxRadius, channels: Int, width: Int): Long =
            4L * channels * ((2L * radius.whole + 3) * width + width + 2L * radius.reach) + 16L * channels * width
    }
}

internal fun interface BoxInput {
    fun row(row: Int, into: IntArray, offset: Int)
}

internal class BoxSums(private val width: Int, private val height: Int, private val channels: Int, box: BoxRadius,
    private val input: BoxInput) {
    private val n = box.whole
    private val f = box.part
    private val pad = box.reach
    private val span = 2 * n + 3
    private val ring = Array(span) { IntArray(width * channels) }
    private val acc = LongArray(width * channels)
    private val line = IntArray((width + 2 * pad) * channels)
    private var row = 0
    private var lastRow = -1
    private var lastSlot = -1

    val sums = LongArray(width * channels)

    fun begin(first: Int) {
        row = first
        lastRow = -1
        for (r in first - n - 1..first + n + 1) load(r)
        acc.fill(0)
        for (k in -n..n) {
            val h = ring[slot(first + k)]
            for (i in acc.indices) acc[i] += h[i].toLong()
        }
    }

    fun next(): LongArray {
        val y = row
        val count = width * channels
        if (f == 0) for (i in 0 until count) sums[i] = 16 * acc[i]
        else {
            val low = ring[slot(y - n - 1)]
            val high = ring[slot(y + n + 1)]
            for (i in 0 until count) sums[i] = 16 * acc[i] + f * (low[i].toLong() + high[i])
        }
        row = y + 1
        load(y + n + 2)
        val add = ring[slot(y + n + 1)]
        val drop = ring[slot(y - n)]
        for (i in 0 until count) acc[i] += (add[i] - drop[i]).toLong()
        return sums
    }

    private fun slot(r: Int): Int = Math.floorMod(r, span)

    private fun load(virtual: Int) {
        val r = virtual.coerceIn(0, height - 1)
        val target = slot(virtual)
        if (r == lastRow) {
            System.arraycopy(ring[lastSlot], 0, ring[target], 0, width * channels)
        } else {
            input.row(r, line, pad * channels)
            val c = channels
            for (k in 0 until pad) {
                System.arraycopy(line, pad * c, line, k * c, c)
                System.arraycopy(line, (pad + width - 1) * c, line, (pad + width + k) * c, c)
            }
            horizontal(ring[target])
        }
        lastRow = r
        lastSlot = target
    }

    private fun horizontal(dst: IntArray) {
        val c = channels
        val taps = 2 * n + 1
        for (ch in 0 until c) {
            var start = (pad - n) * c + ch
            var s = 0
            var at = start
            repeat(taps) {
                s += line[at]
                at += c
            }
            var out = ch
            if (f == 0) {
                var high = start + taps * c
                for (x in 0 until width) {
                    dst[out] = 16 * s
                    out += c
                    if (x + 1 < width) s += line[high] - line[start]
                    start += c
                    high += c
                }
            } else {
                var low = start - c
                var high = start + taps * c
                for (x in 0 until width) {
                    dst[out] = 16 * s + f * (line[low] + line[high])
                    out += c
                    if (x + 1 < width) s += line[high] - line[start]
                    low += c
                    start += c
                    high += c
                }
            }
        }
    }
}

internal fun luma64(p: Int): Int = (54 * ((p shr 16) and 0xff) + 183 * ((p shr 8) and 0xff) + 19 * (p and 0xff) + 2) shr 2

internal fun anyTransparent(pixels: IntArray, size: Int): Boolean {
    for (i in 0 until size) if (pixels[i] ushr 24 == 0) return true
    return false
}

internal fun clampLevel(value: Int): Int = if (value < 0) 0 else if (value > 255) 255 else value
