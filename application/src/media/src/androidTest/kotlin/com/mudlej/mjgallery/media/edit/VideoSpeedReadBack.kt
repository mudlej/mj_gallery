package com.mudlej.mjgallery.media.edit

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder

internal class Pcm(val sampleRate: Int, val firstUs: Long, val samples: FloatArray) {
    val lengthUs: Long get() = samples.size * 1_000_000L / sampleRate

    fun frequency(fromUs: Long, toUs: Long): Double {
        val from = (fromUs * sampleRate / 1_000_000).toInt().coerceIn(0, samples.size - 2)
        val to = (toUs * sampleRate / 1_000_000).toInt().coerceIn(from + 1, samples.size - 1)
        val crossings = ArrayList<Double>()
        for (index in from until to) {
            val a = samples[index]
            val b = samples[index + 1]
            if (a < 0f && b >= 0f) crossings += index + a / (a - b).toDouble()
        }
        if (crossings.size < 2) return 0.0
        return (crossings.size - 1) * sampleRate / (crossings.last() - crossings.first())
    }
}

internal object VideoSpeedReadBack {
    fun pcm(file: File): Pcm {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var output = codec.outputFormat
        var first = Long.MAX_VALUE
        var inputDone = false
        var values = FloatArray(1 shl 16)
        var count = 0
        try {
            while (true) {
                if (!inputDone) {
                    val input = codec.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
                        if (size < 0) {
                            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            first = minOf(first, extractor.sampleTime)
                            codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) output = codec.outputFormat
                if (index >= 0) {
                    if (info.size > 0) {
                        val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val shorts = checkNotNull(codec.getOutputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val frames = shorts.remaining() / channels
                        if (count + frames > values.size) values = values.copyOf(maxOf(values.size * 2, count + frames))
                        for (frame in 0 until frames) values[count++] = shorts.get(frame * channels) / 32768f
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }
        return Pcm(output.getInteger(MediaFormat.KEY_SAMPLE_RATE), first, values.copyOf(count))
    }
}
