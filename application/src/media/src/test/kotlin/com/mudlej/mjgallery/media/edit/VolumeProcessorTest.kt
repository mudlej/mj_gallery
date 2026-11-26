package com.mudlej.mjgallery.media.edit

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sin
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VolumeProcessorTest {
    private val rate = 44_100

    private fun configured(gain: Float, encoding: Int, channels: Int = 2) = VolumeProcessor(gain).apply {
        assertEquals(AudioFormat(rate, channels, encoding), configure(AudioFormat(rate, channels, encoding)))
        flush()
        assertTrue(isActive)
    }

    private fun drain(processor: VolumeProcessor, out: ByteBuffer) {
        val output = processor.output
        out.put(output)
    }

    private fun shorts(processor: VolumeProcessor, input: ShortArray, chunk: Int): ShortArray {
        val out = ByteBuffer.allocate(input.size * 2 + 4096).order(ByteOrder.nativeOrder())
        var at = 0
        while (at < input.size) {
            val count = minOf(chunk, input.size - at)
            val buffer = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder())
            for (index in at until at + count) buffer.putShort(input[index])
            buffer.flip()
            processor.queueInput(buffer)
            assertEquals(0, buffer.remaining())
            drain(processor, out)
            at += count
        }
        processor.queueEndOfStream()
        drain(processor, out)
        assertTrue(processor.isEnded)
        out.flip()
        return ShortArray(out.remaining() / 2) { out.short }
    }

    private fun tone(frames: Int, amplitude: Double) =
        ShortArray(frames * 2) { (amplitude * 32767 * sin(2 * PI * 440 * (it / 2) / rate)).toInt().toShort() }

    @Test fun `sixteen bit audio is scaled exactly at and below full volume`() {
        val input = tone(5_000, 1.0).also { it[0] = Short.MIN_VALUE; it[1] = Short.MAX_VALUE }
        for (volume in listOf(0, 50, 73, 100)) {
            val gain = volumeGain(volume)
            val expected = ShortArray(input.size) { round(input[it] * gain.toDouble()).toInt().toShort() }
            assertArrayEquals(expected, shorts(configured(gain, C.ENCODING_PCM_16BIT), input, 1_002), "volume $volume")
        }
    }

    @Test fun `sixteen bit audio boosted to double never wraps and keeps every sample`() {
        val input = tone(9_000, 0.9)
        val output = shorts(configured(2f, C.ENCODING_PCM_16BIT), input, 734)
        assertEquals(input.size, output.size)
        val ceiling = PeakLimitedGain.CEILING * 32768
        for (index in input.indices) {
            assertTrue(abs(output[index].toInt()) <= ceiling + 1, "sample $index = ${output[index]}")
            assertTrue(output[index].toInt() == 0 || (output[index] > 0) == (input[index] > 0), "sign at $index")
        }
    }

    @Test fun `float audio is scaled exactly at half and limited when doubled`() {
        val frames = 4_000
        val input = FloatArray(frames * 2) { (0.8 * sin(2 * PI * 300 * (it / 2) / rate)).toFloat() }
        fun run(gain: Float): FloatArray {
            val processor = configured(gain, C.ENCODING_PCM_FLOAT)
            val buffer = ByteBuffer.allocateDirect(input.size * 4).order(ByteOrder.nativeOrder())
            input.forEach(buffer::putFloat)
            buffer.flip()
            val out = ByteBuffer.allocate(input.size * 4).order(ByteOrder.nativeOrder())
            processor.queueInput(buffer)
            drain(processor, out)
            processor.queueEndOfStream()
            drain(processor, out)
            out.flip()
            return FloatArray(out.remaining() / 4) { out.float }
        }
        assertArrayEquals(FloatArray(input.size) { (input[it].toDouble() * 0.5).toFloat() }, run(0.5f))
        val doubled = run(2f)
        assertEquals(input.size, doubled.size)
        assertTrue(doubled.all { abs(it) <= PeakLimitedGain.CEILING + 1e-6 })
    }

    @Test fun `other encodings fail loudly instead of passing through unscaled`() {
        for (encoding in listOf(C.ENCODING_PCM_8BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN)) {
            assertThrows(UnhandledAudioFormatException::class.java) { VolumeProcessor(1.5f).configure(AudioFormat(rate, 2, encoding)) }
        }
    }

    @Test fun `a gain set while playing applies to the following buffers`() {
        val processor = configured(1f, C.ENCODING_PCM_16BIT, channels = 1)
        processor.gain = 0.5f
        val output = shorts(processor, ShortArray(2_000) { 1_000 }, 500)
        assertTrue(output.all { it.toInt() == 500 })
        assertEquals(2_000L, processor.frames)
    }
}
