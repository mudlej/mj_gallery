package com.mudlej.mjgallery.media.edit

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoPartSoundTest {
    private val rate = 1_000

    private fun run(leadUs: Long, lengthUs: Long, frames: Int, chunk: Int = 7): ShortArray {
        val processor = VideoPartSound(leadUs, lengthUs)
        processor.configure(AudioFormat(rate, 1, C.ENCODING_PCM_16BIT))
        processor.flush()
        assertTrue(processor.isActive)
        val out = ArrayList<Short>()
        fun drain() {
            val output = processor.output.order(ByteOrder.nativeOrder())
            while (output.remaining() >= 2) out += output.short
        }
        var at = 0
        while (at < frames) {
            val count = minOf(chunk, frames - at)
            val buffer = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder())
            for (index in at until at + count) buffer.putShort((index + 1).toShort())
            buffer.flip()
            processor.queueInput(buffer)
            assertEquals(0, buffer.remaining())
            drain()
            at += count
        }
        processor.queueEndOfStream()
        drain()
        assertTrue(processor.isEnded)
        return out.toShortArray()
    }

    @Test fun `the sound starts after the lead and ends exactly at the stretch's length`() {
        val out = run(leadUs = 12_000, lengthUs = 50_000, frames = 60)
        assertEquals(50, out.size)
        assertEquals(List(12) { 0.toShort() } + (1..38).map { it.toShort() }, out.toList())
    }

    @Test fun `a short sound is filled with silence and a zero lead passes the sound as it is`() {
        val out = run(leadUs = 0, lengthUs = 50_000, frames = 30)
        assertEquals((1..30).map { it.toShort() } + List(20) { 0.toShort() }, out.toList())
        assertEquals((1..40).map { it.toShort() }, run(leadUs = 0, lengthUs = 40_000, frames = 40, chunk = 40).toList())
    }

    @Test fun `a lead longer than the stretch leaves only silence`() {
        assertEquals(List(20) { 0.toShort() }, run(leadUs = 90_000, lengthUs = 20_000, frames = 30).toList())
        assertEquals(List(20) { 0.toShort() }, run(leadUs = 5_000, lengthUs = 20_000, frames = 0).toList())
    }
}
