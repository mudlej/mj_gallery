package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.max

internal class LossyError(private val width: Int) {
    private var rows = 0
    private var sum = 0L
    private var count = 0L
    var region = 0.0
        private set
    var blockLuma = 0.0
        private set
    var blockChroma = 0.0
        private set
    val mean: Double get() = if (count == 0L) 0.0 else sum.toDouble() / (count * 3)

    fun add(expected: IntArray, actual: IntArray, height: Int) {
        require(rows % REGION == 0) { "A band after a partial region" }
        for (index in 0 until width * height) {
            val e = expected[index]
            val a = actual[index]
            sum += abs((e shr 16 and 0xff) - (a shr 16 and 0xff)) + abs((e shr 8 and 0xff) - (a shr 8 and 0xff)) +
                abs((e and 0xff) - (a and 0xff))
        }
        count += width.toLong() * height
        for (top in 0 until height step BLOCK) for (left in 0 until width step BLOCK) block(expected, actual, left, top, height)
        for (top in 0 until height step REGION) for (left in 0 until width step REGION) {
            region = max(region, regionLuma(expected, actual, left, top, height))
        }
        rows += height
    }

    fun within(bound: LossyBound): Boolean = region <= bound.region && blockLuma <= bound.blockLuma && blockChroma <= bound.blockChroma

    override fun toString() = "region=${"%.2f".format(region)} blockLuma=${"%.2f".format(blockLuma)} " +
        "blockChroma=${"%.2f".format(blockChroma)} mean=${"%.2f".format(mean)}"

    private fun block(expected: IntArray, actual: IntArray, left: Int, top: Int, height: Int) {
        val right = minOf(width, left + BLOCK)
        val bottom = minOf(height, top + BLOCK)
        var y = 0L
        var cb = 0L
        var cr = 0L
        for (row in top until bottom) for (x in left until right) {
            val at = row * width + x
            y += luma(expected[at]) - luma(actual[at])
            cb += blue(expected[at]) - blue(actual[at])
            cr += red(expected[at]) - red(actual[at])
        }
        val n = ((right - left) * (bottom - top)).toDouble()
        blockLuma = max(blockLuma, abs(y) / n)
        blockChroma = max(blockChroma, max(abs(cb), abs(cr)) / n)
    }

    private fun regionLuma(expected: IntArray, actual: IntArray, left: Int, top: Int, height: Int): Double {
        val right = minOf(width, left + REGION)
        val bottom = minOf(height, top + REGION)
        var difference = 0L
        for (y in top until bottom) for (x in left until right) {
            val at = y * width + x
            difference += abs(luma(expected[at]) - luma(actual[at]))
        }
        return difference.toDouble() / ((right - left) * (bottom - top))
    }

    companion object {
        const val BLOCK = 8
        const val REGION = 64

        fun luma(color: Int): Int = (77 * (color shr 16 and 0xff) + 150 * (color shr 8 and 0xff) + 29 * (color and 0xff) + 128) shr 8
        private fun blue(color: Int): Int = -43 * (color shr 16 and 0xff) - 85 * (color shr 8 and 0xff) + 128 * (color and 0xff) shr 8
        private fun red(color: Int): Int = 128 * (color shr 16 and 0xff) - 107 * (color shr 8 and 0xff) - 21 * (color and 0xff) shr 8
    }
}

internal data class LossyBound(val region: Double, val blockLuma: Double, val blockChroma: Double)
