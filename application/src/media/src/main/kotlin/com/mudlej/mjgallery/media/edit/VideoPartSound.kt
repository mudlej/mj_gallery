package com.mudlej.mjgallery.media.edit

import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
internal class VideoPartSound(private val leadUs: Long, private val lengthUs: Long) : BaseAudioProcessor() {
    private var lead = 0L
    private var remaining = 0L

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (!Util.isEncodingLinearPcm(inputAudioFormat.encoding)) throw UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun onFlush() {
        if (inputAudioFormat == AudioFormat.NOT_SET) return
        remaining = Util.durationUsToSampleCount(lengthUs, inputAudioFormat.sampleRate)
        lead = Util.durationUsToSampleCount(leadUs.coerceAtLeast(0), inputAudioFormat.sampleRate).coerceAtMost(remaining)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frame = inputAudioFormat.bytesPerFrame
        val available = inputBuffer.remaining() / frame
        if (available == 0 && lead == 0L) return
        val silence = lead
        val kept = minOf(available.toLong(), remaining - silence).coerceAtLeast(0)
        lead = 0
        remaining -= silence + kept
        if (silence + kept == 0L) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val output = replaceOutputBuffer(((silence + kept) * frame).toInt())
        repeat((silence * frame).toInt()) { output.put(0) }
        val end = inputBuffer.limit()
        inputBuffer.limit(inputBuffer.position() + (kept * frame).toInt())
        output.put(inputBuffer)
        inputBuffer.limit(end)
        inputBuffer.position(end)
        output.flip()
    }

    override fun onQueueEndOfStream() {
        if (remaining <= 0) return
        val output = replaceOutputBuffer((remaining * inputAudioFormat.bytesPerFrame).toInt())
        repeat((remaining * inputAudioFormat.bytesPerFrame).toInt()) { output.put(0) }
        remaining = 0
        output.flip()
    }

    override fun onReset() {
        lead = 0
        remaining = 0
    }
}
