package com.mudlej.mjgallery.media.edit

import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackAwareSeekMap
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal class DecodedFrame(val pixels: IntArray, val width: Int, val height: Int, val tenBit: Boolean)

@OptIn(UnstableApi::class)
internal object VideoFrameDecoder {
    private const val READ_BUDGET = 64L shl 20
    private const val TIMEOUT_US = 10_000L
    private const val IDLE_LIMIT = 600
    private const val KEYS_PAST = 2
    private const val MIN_INPUT_BYTES = 4 shl 20

    fun decode(channel: FileChannel, frameUs: Long, fromStart: Boolean, alive: () -> Unit = {}): DecodedFrame? {
        val size = channel.size()
        val candidates = VideoExtraction.extractors()
        val extractor = candidates.firstOrNull { sniffs(it, channel, size) }
        candidates.filter { it !== extractor }.forEach { runCatching { it.release() } }
        extractor ?: return null
        try {
            val output = Collector()
            extractor.init(output)
            val holder = PositionHolder()
            val reader = Reader(channel, size, extractor, holder)
            while (!output.prepared()) {
                alive()
                if (!reader.step() || reader.used > READ_BUDGET) return null
            }
            val seekMap = checkNotNull(output.seekMap)
            fun start() {
                output.samples.clear()
                if (fromStart || !seekMap.isSeekable) reader.restart(0, 0) else {
                    val points = (seekMap as? TrackAwareSeekMap)?.getSeekPoints(frameUs, output.videoId) ?: seekMap.getSeekPoints(frameUs)
                    reader.restart(points.first.position, frameUs)
                }
                output.discardPartial()
            }
            val next: () -> Sample? = next@{
                while (output.samples.isEmpty()) if (!reader.step()) return@next null
                output.samples.removeFirst()
            }
            start()
            val target = nearest(frameUs, next) ?: return null
            start()
            return decode(checkNotNull(output.format), target, next, alive)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun nearest(frameUs: Long, next: () -> Sample?): Long? {
        var best: Long? = null
        var started = false
        var keysPast = 0
        while (keysPast < KEYS_PAST) {
            val sample = next() ?: break
            if (!started && !sample.key) continue
            started = true
            if (sample.key && sample.timeUs > frameUs) keysPast++
            if (best == null || abs(sample.timeUs - frameUs) < abs(best - frameUs)) best = sample.timeUs
            if (best == frameUs) break
        }
        return best
    }

    private fun decode(format: Format, frameUs: Long, next: () -> Sample?, alive: () -> Unit): DecodedFrame? {
        val media = MediaFormatUtil.createMediaFormatFromFormat(format).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, max(MIN_INPUT_BYTES, max(format.maxInputSize, format.width * format.height * 2)))
            removeKey(MediaFormat.KEY_ROTATION)
        }
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(media)
        val codec = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(media.mime())
        try {
            codec.configure(media, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var started = false
            var inputDone = false
            var keysPast = 0
            var idle = 0
            while (idle < IDLE_LIMIT) {
                alive()
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        var sample = next()
                        while (sample != null && !started && !sample.key) sample = next()
                        if (sample == null || keysPast >= KEYS_PAST) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            started = true
                            if (sample.key && sample.timeUs > frameUs) keysPast++
                            val buffer = checkNotNull(codec.getInputBuffer(index))
                            buffer.clear()
                            buffer.put(sample.bytes)
                            codec.queueInputBuffer(index, 0, sample.bytes.size, sample.timeUs,
                                if (sample.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index >= 0) {
                    idle = 0
                    if (info.size > 0 && info.presentationTimeUs == frameUs) {
                        val image = codec.getOutputImage(index) ?: return null
                        return image.use { convert(it, colour(codec.outputFormat, media, format)) }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return null
                } else if (inputDone) idle++
            }
            return null
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private class Colour(val yScale: Int, val yOffset: Int, val cScale: Int, val rv: Int, val gu: Int, val gv: Int, val bu: Int)

    private fun colour(output: MediaFormat, input: MediaFormat, format: Format): Colour {
        fun key(name: String) = output.int(name) ?: input.int(name)
        val standard = key(MediaFormat.KEY_COLOR_STANDARD) ?: when {
            format.colorInfo?.colorSpace == C.COLOR_SPACE_BT2020 -> MediaFormat.COLOR_STANDARD_BT2020
            format.height >= 720 -> MediaFormat.COLOR_STANDARD_BT709
            else -> MediaFormat.COLOR_STANDARD_BT601_PAL
        }
        val full = (key(MediaFormat.KEY_COLOR_RANGE) ?: format.colorInfo?.colorRange) == MediaFormat.COLOR_RANGE_FULL
        val (rv, gu, gv, bu) = when (standard) {
            MediaFormat.COLOR_STANDARD_BT709 -> listOf(1.5748, 0.187324, 0.468124, 1.8556)
            MediaFormat.COLOR_STANDARD_BT2020 -> listOf(1.4746, 0.164553, 0.571353, 1.8814)
            else -> listOf(1.402, 0.344136, 0.714136, 1.772)
        }
        fun fixed(value: Double) = Math.round(value * 1024).toInt()
        return if (full) Colour(1024, 0, 1024, fixed(rv), fixed(gu), fixed(gv), fixed(bu))
        else Colour(fixed(255.0 / 219), 16, fixed(255.0 / 224), fixed(rv), fixed(gu), fixed(gv), fixed(bu))
    }

    private fun convert(image: Image, colour: Colour): DecodedFrame {
        val crop = image.cropRect
        val width = crop.width()
        val height = crop.height()
        val tenBit = image.format == ImageFormat.YCBCR_P010
        require(image.format == ImageFormat.YUV_420_888 || tenBit) { "image format ${image.format}" }
        val (yPlane, uPlane, vPlane) = image.planes
        val pixels = IntArray(width * height)
        val shift = if (tenBit) 8 else 0
        for (row in 0 until height) {
            val y = row + crop.top
            for (column in 0 until width) {
                val x = column + crop.left
                val luma = sample(yPlane, x, y, tenBit, shift)
                val u = sample(uPlane, x / 2, y / 2, tenBit, shift) - 128
                val v = sample(vPlane, x / 2, y / 2, tenBit, shift) - 128
                val l = (luma - colour.yOffset) * colour.yScale
                val cu = u * colour.cScale shr 10
                val cv = v * colour.cScale shr 10
                val r = (l + colour.rv * cv) shr 10
                val g = (l - colour.gu * cu - colour.gv * cv) shr 10
                val b = (l + colour.bu * cu) shr 10
                pixels[row * width + column] = (0xff shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)
            }
        }
        return DecodedFrame(pixels, width, height, tenBit)
    }

    private fun sample(plane: Image.Plane, x: Int, y: Int, tenBit: Boolean, shift: Int): Int {
        val buffer = plane.buffer
        val at = y * plane.rowStride + x * plane.pixelStride
        return if (tenBit) ((buffer.get(at).toInt() and 0xff) or ((buffer.get(at + 1).toInt() and 0xff) shl 8)) shr shift
        else buffer.get(at).toInt() and 0xff
    }

    private fun clamp(value: Int) = min(255, max(0, value))

    private fun sniffs(extractor: Extractor, channel: FileChannel, size: Long): Boolean = try {
        extractor.sniff(DefaultExtractorInput(ChannelData(channel, 0), 0, size))
    } catch (_: EOFException) {
        false
    } catch (_: ParserException) {
        false
    }

    private class Sample(val timeUs: Long, val key: Boolean, val bytes: ByteArray)

    private class Reader(private val channel: FileChannel, private val size: Long, private val extractor: Extractor,
        private val holder: PositionHolder) {
        private var data = ChannelData(channel, 0)
        private var input = DefaultExtractorInput(data, 0, size)
        val used: Long get() = data.read

        fun step(): Boolean = when (extractor.read(input, holder)) {
            Extractor.RESULT_END_OF_INPUT -> false
            Extractor.RESULT_SEEK -> { at(holder.position); true }
            else -> true
        }

        fun restart(position: Long, timeUs: Long) {
            extractor.seek(position, timeUs)
            at(position)
        }

        private fun at(position: Long) {
            data = ChannelData(channel, position, data.read)
            input = DefaultExtractorInput(data, position, size)
        }
    }

    private class ChannelData(private val channel: FileChannel, private var position: Long, var read: Long = 0) : DataReader {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val count = channel.read(ByteBuffer.wrap(buffer, offset, length), position)
            if (count <= 0) return C.RESULT_END_OF_INPUT
            position += count
            read += count
            return count
        }
    }

    private class Collector : ExtractorOutput {
        var videoId = -1
        var format: Format? = null
        var seekMap: SeekMap? = null
        private var ended = false
        val samples = ArrayDeque<Sample>()
        private var pending = ByteArray(1 shl 20)
        private var written = 0
        private val scratch = ByteArray(1 shl 16)

        fun prepared() = ended && seekMap != null && format != null

        fun discardPartial() {
            written = 0
        }

        override fun track(id: Int, type: Int): TrackOutput =
            if (type == C.TRACK_TYPE_VIDEO && (videoId < 0 || videoId == id)) { videoId = id; video } else skipped

        override fun endTracks() {
            ended = true
        }

        override fun seekMap(seekMap: SeekMap) {
            this.seekMap = seekMap
        }

        private fun room(length: Int) {
            if (written + length > pending.size) pending = pending.copyOf(max(pending.size * 2, written + length))
        }

        private val video = object : TrackOutput {
            override fun format(format: Format) {
                this@Collector.format = format
            }

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                room(length)
                val read = input.read(pending, written, length)
                if (read == C.RESULT_END_OF_INPUT) {
                    if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                    throw EOFException()
                }
                written += read
                return read
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                room(length)
                data.readBytes(pending, written, length)
                written += length
            }

            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                val start = written - offset - size
                if (start >= 0) samples.addLast(Sample(timeUs, flags and C.BUFFER_FLAG_KEY_FRAME != 0, pending.copyOfRange(start, start + size)))
                System.arraycopy(pending, written - offset, pending, 0, offset)
                written = offset
            }
        }

        private val skipped = object : TrackOutput {
            override fun format(format: Format) = Unit

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                val read = input.read(scratch, 0, min(length, scratch.size))
                if (read == C.RESULT_END_OF_INPUT) {
                    if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                    throw EOFException()
                }
                return read
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)

            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
        }
    }
}
