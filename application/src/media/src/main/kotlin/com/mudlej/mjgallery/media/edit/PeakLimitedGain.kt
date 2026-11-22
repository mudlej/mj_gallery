package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

internal class PeakLimitedGain(gain: Double, private val channels: Int, sampleRate: Int) {
    init {
        require(channels > 0 && sampleRate > 0 && gain >= 0)
    }

    var gain: Double = gain
        set(value) {
            require(value >= 0)
            field = value
        }

    val lookahead: Int = max(1, (sampleRate * LOOKAHEAD_S).roundToInt())
    private val window = lookahead + max(0, (sampleRate * HOLD_S).roundToInt())
    private val release = 1 - exp(-1.0 / (RELEASE_S * sampleRate))
    private val delay = DoubleArray(lookahead * channels)
    private val box = LongArray(lookahead)
    private val minIndex = LongArray(window + 1)
    private val minValue = LongArray(window + 1)
    private var minHead = 0
    private var minSize = 0
    private var boxSum = 0L
    private var envelope = ONE
    private var pushed = 0L
    private var real = 0L
    private val frame = DoubleArray(channels)

    init {
        reset()
    }

    fun reset() {
        delay.fill(0.0)
        box.fill(ONE)
        boxSum = ONE * lookahead
        envelope = ONE
        minHead = 0
        minSize = 0
        pushed = 0
        real = 0
    }

    fun process(input: DoubleArray, offset: Int, length: Int, output: DoubleArray, outOffset: Int): Int {
        require(length % channels == 0 && output.size - outOffset >= length)
        val ceiling = if (gain > 1.0) CEILING else Double.POSITIVE_INFINITY
        var at = offset
        var out = outOffset
        val end = offset + length
        while (at < end) {
            for (channel in 0 until channels) frame[channel] = input[at + channel] * gain
            at += channels
            real++
            if (push(frame, ceiling, output, out)) out += channels
        }
        return out - outOffset
    }

    fun finish(output: DoubleArray, outOffset: Int): Int {
        val pending = min(real, lookahead.toLong()).toInt()
        require(output.size - outOffset >= pending * channels)
        frame.fill(0.0)
        var out = outOffset
        if (pending > 0) repeat(lookahead) { if (push(frame, Double.POSITIVE_INFINITY, output, out)) out += channels }
        reset()
        return out - outOffset
    }

    private fun push(scaled: DoubleArray, ceiling: Double, output: DoubleArray, outOffset: Int): Boolean {
        var peak = 0.0
        for (value in scaled) peak = max(peak, abs(value))
        val required = if (peak > ceiling) floor(ceiling / peak * ONE).toLong() else ONE
        val n = pushed
        while (minSize > 0 && minValue[(minHead + minSize - 1) % minIndex.size] >= required) minSize--
        val tail = (minHead + minSize) % minIndex.size
        minIndex[tail] = n
        minValue[tail] = required
        minSize++
        while (minIndex[minHead] < n - window) {
            minHead = (minHead + 1) % minIndex.size
            minSize--
        }
        val held = minValue[minHead]
        envelope = when {
            held <= envelope || held - envelope <= SNAP -> held
            else -> min(held, envelope + max(1L, ceil((held - envelope) * release).toLong()))
        }
        val slot = (n % lookahead).toInt()
        boxSum += envelope - box[slot]
        box[slot] = envelope
        val emits = n >= lookahead && n - lookahead < real
        if (emits) {
            val applied = boxSum.toDouble() / (ONE * lookahead)
            for (channel in 0 until channels) output[outOffset + channel] = delay[slot * channels + channel] * applied
        }
        for (channel in 0 until channels) delay[slot * channels + channel] = scaled[channel]
        pushed++
        return emits
    }

    companion object {
        const val LOOKAHEAD_S = 0.005
        const val HOLD_S = 0.010
        const val RELEASE_S = 0.150
        val CEILING: Double = 10.0.pow(-1.0 / 20)
        private const val ONE = 1L shl 30
        private const val SNAP = ONE shr 12
    }
}
