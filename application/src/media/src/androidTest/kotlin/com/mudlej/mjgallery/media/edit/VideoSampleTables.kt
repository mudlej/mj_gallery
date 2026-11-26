package com.mudlej.mjgallery.media.edit

import android.media.MediaCodec
import android.media.MediaCodecList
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

internal class CodedPicture(val timeUs: Long, val sync: Boolean, val bytes: ByteArray)

internal object VideoSampleTables {
    fun platform(file: File): Pair<MediaFormat, List<CodedPicture>> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("video/") }
            extractor.selectTrack(track)
            val buffer = ByteBuffer.allocate(4 shl 20)
            val pictures = ArrayList<CodedPicture>()
            while (extractor.sampleTrackIndex >= 0) {
                val size = extractor.readSampleData(buffer, 0)
                pictures += CodedPicture(extractor.sampleTime, extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0,
                    ByteArray(size).also { buffer.position(0); buffer.get(it) })
                extractor.advance()
            }
            return extractor.getTrackFormat(track) to pictures
        } finally {
            extractor.release()
        }
    }

    @OptIn(UnstableApi::class)
    fun media3(file: File): List<CutSample> = RandomAccessFile(file, "r").use { access ->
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
        val samples = ArrayList<CutSample>()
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
                        if (mine) samples += CutSample(timeUs, flags and C.BUFFER_FLAG_KEY_FRAME != 0)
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
        samples
    }

    fun decode(format: MediaFormat, pictures: List<CodedPicture>): Map<Long, Int> = pictures(format, pictures).mapValues { it.value[0] }

    fun pictures(format: MediaFormat, pictures: List<CodedPicture>): Map<Long, IntArray> {
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)
        val codec = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(format.mime())
        codec.configure(format, null, null, 0)
        codec.start()
        val decoded = LinkedHashMap<Long, IntArray>()
        val info = MediaCodec.BufferInfo()
        var next = 0
        var ended = false
        var idle = 0
        try {
            while (idle < 300) {
                if (!ended) {
                    val input = codec.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        if (next == pictures.size) {
                            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            ended = true
                        } else {
                            val picture = pictures[next++]
                            checkNotNull(codec.getInputBuffer(input)).apply { clear(); put(picture.bytes) }
                            codec.queueInputBuffer(input, 0, picture.bytes.size, picture.timeUs, 0)
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index >= 0) {
                    idle = 0
                    if (info.size > 0) codec.getOutputImage(index)?.use { decoded[info.presentationTimeUs] = signature(it) }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else idle++
            }
        } catch (_: IllegalStateException) {
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        return decoded
    }

    private fun signature(image: android.media.Image): IntArray {
        val crop = image.cropRect
        val plane = image.planes[0]
        val (top, bottom) = VideoFixtures.band(crop.height())
        val rows = (0 until 6).map { crop.top + (2 * it + 1) * crop.height() / 12 }.filter { it < top - 4 || it > bottom + 4 }
        val grid = rows.flatMap { y ->
            (0 until 6).map { (crop.left + (2 * it + 1) * crop.width() / 12).let { x ->
                plane.buffer.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xff } }
        }
        return (listOf(band(image)) + grid).toIntArray()
    }

    fun keep(context: android.content.Context, file: File, name: String, folder: String = "mj-s4b") {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/$folder")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
        resolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } }
    }

    fun indexes(file: File): List<Int?> {
        val (format, coded) = platform(file)
        val decoded = decode(format, coded)
        return coded.map { it.timeUs }.sorted().map { decoded[it] }
    }

    fun same(a: IntArray?, b: IntArray?, tolerance: Int = 12): Boolean =
        a != null && b != null && a.size == b.size && a[0] == b[0] && (1 until a.size).all { kotlin.math.abs(a[it] - b[it]) <= tolerance }

    fun band(image: android.media.Image): Int {
        val crop = image.cropRect
        val plane = image.planes[0]
        val (top, bottom) = VideoFixtures.band(crop.height())
        val y = crop.top + (top + bottom) / 2
        var value = 0
        for (cell in 0 until 8) {
            val x = crop.left + (2 * cell + 1) * crop.width() / 16
            val luma = plane.buffer.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xff
            value = value shl 1 or if (luma > 128) 1 else 0
        }
        return value
    }
}
