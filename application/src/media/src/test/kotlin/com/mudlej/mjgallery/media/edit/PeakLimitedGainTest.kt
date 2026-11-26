package com.mudlej.mjgallery.media.edit

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sin
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PeakLimitedGainTest {
    private val rate = 48_000
    private val ceiling = PeakLimitedGain.CEILING

    private fun run(input: DoubleArray, gain: Double, channels: Int, chunks: List<Int> = listOf(input.size / channels)): DoubleArray {
        val limiter = PeakLimitedGain(gain, channels, rate)
        val output = DoubleArray(input.size + limiter.lookahead * channels)
        var at = 0
        var written = 0
        var chunk = 0
        while (at < input.size) {
            val length = minOf(chunks[chunk++ % chunks.size] * channels, input.size - at)
            written += limiter.process(input, at, length, output, written)
            at += length
        }
        written += limiter.finish(output, written)
        assertEquals(input.size, written, "samples in and out")
        return output.copyOf(written)
    }

    private fun sine(frames: Int, channels: Int, amplitude: Double, hz: Double = 440.0) = DoubleArray(frames * channels) {
        amplitude * sin(2 * PI * hz * (it / channels) / rate + (it % channels))
    }

    private fun pcm16(frames: Int, channels: Int, seed: Int = 7) = Random(seed).let { random ->
        DoubleArray(frames * channels) { random.nextInt(-32768, 32768) / 32768.0 }.also {
            it[0] = -1.0
            it[1] = 32767 / 32768.0
        }
    }

    private fun shorts(values: DoubleArray) = IntArray(values.size) { round(values[it] * 32768).toInt() }

    @Test fun `at or below full volume the output is exactly the scaled and rounded input`() {
        val input = pcm16(9_001, 2)
        for (volume in listOf(0, 1, 35, 50, 99, 100)) {
            val gain = volumeGain(volume).toDouble()
            val expected = IntArray(input.size) { round(round(input[it] * 32768) * gain).toInt() }
            assertArrayEquals(expected, shorts(run(input, gain, 2, listOf(1, 480, 7))), "volume $volume")
        }
        assertArrayEquals(IntArray(input.size), shorts(run(input, 0.0, 2)))
        assertArrayEquals(shorts(input), shorts(run(input, 1.0, 2)))
    }

    @Test fun `a boosted full scale sine stays under the ceiling and never flips sign`() {
        for (volume in listOf(150, 200)) for (channels in listOf(1, 2, 6)) {
            val input = sine(24_000, channels, 32767 / 32768.0, hz = 97.0)
            val output = run(input, volumeGain(volume).toDouble(), channels, listOf(333))
            for (index in input.indices) {
                assertTrue(abs(output[index]) <= ceiling + 1e-12, "$volume% $channels ch sample $index = ${output[index]}")
                assertTrue(output[index] == 0.0 || sign(output[index]) == sign(input[index]), "$volume% sign at $index")
            }
            val loudest = output.maxOf { abs(it) }
            assertTrue(loudest > ceiling * 0.99, "$volume% reaches the ceiling: $loudest")
            assertTrue(shorts(output).all { it in -32768..32767 })
        }
    }

    @Test fun `a quiet signal is boosted by exactly the gain`() {
        for (volume in listOf(101, 150, 200)) {
            val gain = volumeGain(volume).toDouble()
            val input = sine(10_000, 2, ceiling / gain * 0.999)
            val output = run(input, gain, 2, listOf(17, 1024))
            assertArrayEquals(DoubleArray(input.size) { input[it] * gain }, output, "volume $volume")
        }
    }

    @Test fun `any chunking gives the same output`() {
        val input = sine(20_000, 2, 0.9, hz = 1234.0).also { it[20_001] = 1.0; it[30_000] = -1.0 }
        val whole = run(input, 2.0, 2)
        for (chunks in listOf(listOf(1), listOf(3, 5, 7), listOf(239, 240, 241), listOf(4096), listOf(19_999))) {
            assertArrayEquals(whole, run(input, 2.0, 2, chunks), "$chunks")
        }
    }

    @Test fun `streams shorter than the look-ahead and empty streams keep their length`() {
        for (frames in listOf(0, 1, 2, 239, 240, 241)) for (channels in listOf(1, 2, 6)) {
            val input = sine(frames, channels, 0.8)
            val output = run(input, 2.0, channels, listOf(1, 3))
            assertTrue(output.all { abs(it) <= ceiling + 1e-12 }, "$frames frames $channels ch")
        }
    }

    @Test fun `channels are limited together so the stereo balance holds`() {
        val frames = 9_600
        val input = DoubleArray(frames * 2) { if (it % 2 == 0) 0.9 * sin(2 * PI * 220 * (it / 2) / rate) else 0.0 }
        for (index in 1 until input.size step 2) input[index] = input[index - 1] * 0.25
        val output = run(input, 2.0, 2)
        for (frame in 0 until frames) {
            val left = output[2 * frame]
            val right = output[2 * frame + 1]
            assertEquals(left * 0.25, right, 1e-12, "frame $frame")
        }
    }

    @Test fun `silence stays silent`() {
        val input = DoubleArray(6 * 5_000)
        assertArrayEquals(input, run(input, 2.0, 6, listOf(11)))
    }

    @Test fun `an impulse is caught by the look-ahead and the gain returns to exactly linear`() {
        val frames = rate * 3
        val input = DoubleArray(frames) { 0.01 * sin(2 * PI * 300 * it / rate) }
        input[1_000] = 1.0
        val output = run(input, 2.0, 1, listOf(64))
        assertTrue(abs(output[1_000] - ceiling) < 1e-8, "impulse ${output[1_000]}")
        assertTrue(abs(output[900] / (input[900] * 2)) < 1.0, "reduction starts before the impulse")
        assertEquals(input[999 - 240] * 2, output[999 - 240], "nothing changes before the look-ahead")
        for (index in rate * 3 / 2 until frames) assertEquals(input[index] * 2, output[index], "sample $index")
    }

    @Test fun `a gain change applies from the next frame without a gap`() {
        val limiter = PeakLimitedGain(1.0, 1, rate)
        val input = DoubleArray(1_000) { 0.25 }
        val output = DoubleArray(2_000)
        var written = limiter.process(input, 0, 1_000, output, 0)
        limiter.gain = 2.0
        written += limiter.process(input, 0, 1_000, output, written)
        written += limiter.finish(output, written)
        assertEquals(2_000, written)
        assertTrue(output.copyOfRange(0, 1_000).all { it == 0.25 })
        assertTrue(output.copyOfRange(1_000, 2_000).all { it == 0.5 })
    }
}
