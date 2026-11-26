package com.mudlej.mjgallery.media.edit

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.round

internal fun volumeGain(volume: Int): Float = volume / 100f

@OptIn(UnstableApi::class)
internal class VolumeProcessor(gain: Float) : BaseAudioProcessor() {
    @Volatile private var requested = gain.toDouble()
    @Volatile var frames = 0L
        private set
    @Volatile var encoding = C.ENCODING_INVALID
        private set
    private var limiter: PeakLimitedGain? = null
    private var samples = DoubleArray(0)
    private var limited = DoubleArray(0)

    var gain: Float
        get() = requested.toFloat()
        set(value) {
            requested = value.toDouble()
        }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val limiter = checkNotNull(limiter)
        limiter.gain = requested
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val count = inputBuffer.remaining() / if (float) 4 else 2
        if (count == 0) return
        if (samples.size < count) {
            samples = DoubleArray(count)
            limited = DoubleArray(count)
        }
        for (index in 0 until count) samples[index] = if (float) inputBuffer.float.toDouble() else inputBuffer.short / FULL_SCALE
        write(limited, limiter.process(samples, 0, count, limited, 0), float)
        frames += count / inputAudioFormat.channelCount
    }

    override fun onQueueEndOfStream() {
        val limiter = limiter ?: return
        val tail = DoubleArray(limiter.lookahead * inputAudioFormat.channelCount)
        write(tail, limiter.finish(tail, 0), inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT)
    }

    override fun onFlush() {
        encoding = inputAudioFormat.encoding
        limiter = if (inputAudioFormat == AudioFormat.NOT_SET) null else {
            PeakLimitedGain(requested, inputAudioFormat.channelCount, inputAudioFormat.sampleRate)
        }
    }

    override fun onReset() {
        limiter = null
        samples = DoubleArray(0)
        limited = DoubleArray(0)
    }

    private fun write(values: DoubleArray, count: Int, float: Boolean) {
        if (count == 0) return
        val output = replaceOutputBuffer(count * if (float) 4 else 2)
        for (index in 0 until count) {
            if (float) output.putFloat(values[index].toFloat()) else output.putShort(toShort(values[index]))
        }
        output.flip()
    }

    companion object {
        private const val FULL_SCALE = 32768.0

        fun toShort(value: Double): Short =
            round(value * FULL_SCALE).coerceIn(Short.MIN_VALUE.toDouble(), Short.MAX_VALUE.toDouble()).toInt().toShort()
    }
}
