package com.mudlej.mjgallery.media.edit

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

internal object VideoReadBack {
    class Sound(val firstUs: Long, val lengthUs: Long, val rms: Double, val sampleRate: Int, val channels: Int)

    fun sound(file: File): Sound {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("audio/") }
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(format.mime())
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var frames = 0L
        var sum = 0.0
        var count = 0L
        var first = Long.MAX_VALUE
        var inputDone = false
        var output = codec.outputFormat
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
                        frames += shorts.remaining() / channels
                        while (shorts.hasRemaining()) {
                            val value = shorts.get() / Short.MAX_VALUE.toDouble()
                            sum += value * value
                            count++
                        }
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
        val rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        return Sound(first, frames * 1_000_000 / rate, if (count > 0) sqrt(sum / count) else 0.0, rate,
            output.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
    }

    fun onsets(file: File, level: Double = 0.05, quietMs: Int = 15): List<Long> {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("audio/") }
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(format.mime())
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        val onsets = ArrayList<Long>()
        var output = codec.outputFormat
        var quiet = 0
        var inputDone = false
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
                        val rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val window = rate / 1000
                        val shorts = checkNotNull(codec.getOutputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val frames = shorts.remaining() / channels
                        var frame = 0
                        while (frame + window <= frames) {
                            var sum = 0.0
                            for (at in frame until frame + window) {
                                val value = shorts.get(at * channels) / Short.MAX_VALUE.toDouble()
                                sum += value * value
                            }
                            if (sqrt(sum / window) > level) {
                                if (quiet >= quietMs) onsets += info.presentationTimeUs + frame * 1_000_000L / rate
                                quiet = 0
                            } else quiet++
                            frame += window
                        }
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
        return onsets
    }

    @OptIn(UnstableApi::class)
    fun presentationTimes(file: File): List<Long> = RandomAccessFile(file, "r").use { access ->
        val channel = access.channel
        val reader = object : DataReader {
            var position = 0L

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                val read = channel.read(ByteBuffer.wrap(buffer, offset, length), position)
                if (read <= 0) return C.RESULT_END_OF_INPUT
                position += read
                return read
            }
        }
        val extractor = DefaultExtractorsFactory().createExtractors().first { candidate ->
            reader.position = 0
            runCatching { candidate.sniff(DefaultExtractorInput(reader, 0, channel.size())) }.getOrDefault(false)
        }
        val times = ArrayList<Long>()
        val scratch = ByteArray(1 shl 16)
        var video = -1
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                if (type == C.TRACK_TYPE_VIDEO && video < 0) video = id
                val mine = id == video
                return object : TrackOutput {
                    override fun format(format: Format) = Unit
                    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
                        input.read(scratch, 0, minOf(length, scratch.size)).also { if (it < 0 && !allowEndOfInput) throw java.io.EOFException() }
                    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        if (mine) times += timeUs
                    }
                }
            }

            override fun endTracks() = Unit

            override fun seekMap(seekMap: SeekMap) = Unit
        })
        reader.position = 0
        var input = DefaultExtractorInput(reader, 0, channel.size())
        val holder = PositionHolder()
        while (true) {
            when (extractor.read(input, holder)) {
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_SEEK -> {
                    reader.position = holder.position
                    input = DefaultExtractorInput(reader, holder.position, channel.size())
                }
            }
        }
        extractor.release()
        times.sorted()
    }
}
