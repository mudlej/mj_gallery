package com.mudlej.mjgallery.media.edit

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackAwareSeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.amr.AmrExtractor
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.flv.FlvExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.ts.PsExtractor
import androidx.media3.extractor.ts.TsExtractor
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.min

internal class ExtractedTrack(val type: Int, val format: Format, val durationUs: Long, val sampleTimesUs: List<Long>, val sampledBytes: Long = 0,
    val earliestUs: Long? = sampleTimesUs.minOrNull())

internal class SampleTimes(val pictures: LongArray, val sounds: LongArray)

internal class ExtractedMedia(
    val container: String,
    val tracks: List<ExtractedTrack>,
    val durationUs: Long,
    val seekable: Boolean,
    val sizeBytes: Long,
)

@OptIn(UnstableApi::class)
internal object VideoExtraction {
    const val MP2T = "video/mp2t"
    const val MP2P = "video/mp2p"
    const val AVI = "video/x-msvideo"
    const val FLV = "video/x-flv"
    const val OGG = "video/ogg"
    const val UNKNOWN = "application/octet-stream"
    private const val READ_BUDGET = 64L shl 20
    private const val TIMED_SAMPLES = 48
    private const val HEAD_BYTES = 64
    private const val WINDOW_SAMPLES = 4096

    fun extractors(): Array<Extractor> = DefaultExtractorsFactory()
        .setAdtsExtractorFlags(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
        .setAmrExtractorFlags(AmrExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING).createExtractors()

    fun read(channel: FileChannel): ExtractedMedia? {
        val size = channel.size()
        val budget = Budget()
        val candidates = extractors()
        val extractor = candidates.firstOrNull { sniffs(it, channel, size, budget) }
        candidates.filter { it !== extractor }.forEach { runCatching { it.release() } }
        extractor ?: return null
        try {
            val output = Output()
            extractor.init(output)
            val holder = PositionHolder()
            var input = DefaultExtractorInput(ChannelReader(channel, 0, budget), 0, size)
            while (!output.complete() && budget.used < READ_BUDGET) {
                when (extractor.read(input, holder)) {
                    Extractor.RESULT_SEEK -> input = DefaultExtractorInput(ChannelReader(channel, holder.position, budget), holder.position, size)
                    Extractor.RESULT_END_OF_INPUT -> break
                }
            }
            val seekMap = output.seekMap
            val mp4 = extractor.underlyingImplementation as? Mp4Extractor
            val tracks = output.tracks.entries.mapNotNull { (id, track) ->
                val table = mp4?.getSampleTimestampsUs(id)?.minOrNull()
                track.format?.let {
                    ExtractedTrack(track.type, it, track.durationUs, track.times.toList(), track.bytes,
                        listOfNotNull(table, track.times.minOrNull()).minOrNull())
                }
            }
            return ExtractedMedia(container(extractor.underlyingImplementation, head(channel)), tracks,
                seekMap?.durationUs ?: C.TIME_UNSET, seekMap?.isSeekable == true, size)
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun cut(channel: FileChannel, startUs: Long): VideoCut? {
        val size = channel.size()
        val budget = Budget()
        val candidates = extractors()
        val extractor = candidates.firstOrNull { sniffs(it, channel, size, budget) }
        candidates.filter { it !== extractor }.forEach { runCatching { it.release() } }
        extractor ?: return null
        try {
            val output = Output()
            extractor.init(output)
            val holder = PositionHolder()
            var input = DefaultExtractorInput(ChannelReader(channel, 0, budget), 0, size)
            while (!output.prepared() && budget.used < READ_BUDGET) {
                when (extractor.read(input, holder)) {
                    Extractor.RESULT_SEEK -> input = DefaultExtractorInput(ChannelReader(channel, holder.position, budget), holder.position, size)
                    Extractor.RESULT_END_OF_INPUT -> break
                }
            }
            val seekMap = output.seekMap?.takeIf { output.prepared() && it.isSeekable } ?: return null
            val (id, track) = output.tracks.entries.firstOrNull { it.value.type == C.TRACK_TYPE_VIDEO }?.toPair() ?: return null
            fun window(timeUs: Long, enough: (List<CutSample>) -> Boolean): Pair<List<CutSample>, Boolean> {
                val samples = ArrayList<CutSample>()
                track.collected = samples
                val point = seekMap.getSeekPoints(timeUs).first
                extractor.seek(point.position, timeUs)
                val read = Budget()
                var at = DefaultExtractorInput(ChannelReader(channel, point.position, read), point.position, size)
                try {
                    while (!enough(samples)) {
                        if (read.used > READ_BUDGET || samples.size > WINDOW_SAMPLES) return samples to false
                        when (extractor.read(at, holder)) {
                            Extractor.RESULT_SEEK -> at = DefaultExtractorInput(ChannelReader(channel, holder.position, read), holder.position, size)
                            Extractor.RESULT_END_OF_INPUT -> return samples to true
                        }
                    }
                    return samples to false
                } finally {
                    track.collected = null
                }
            }
            val (samples, ended) = window(startUs) { VideoCuts.complete(it, startUs) }
            if (!ended && !VideoCuts.complete(samples, startUs)) return null
            val first = samples.filter { it.timeUs >= startUs }.minByOrNull { it.timeUs } ?: return null
            val lands = samples.firstOrNull() === first ||
                (first.sync && window(first.timeUs) { it.isNotEmpty() }.first.firstOrNull()?.timeUs == first.timeUs)
            val cut = VideoCuts.analyse(samples, startUs, ended, lands) ?: return null
            val mp4 = extractor.underlyingImplementation as? Mp4Extractor ?: return cut
            val points = (seekMap as? TrackAwareSeekMap)?.getSeekPoints(cut.firstKeptUs, id) ?: return cut
            val media3Key = when {
                cut.firstKeptUs == points.first.timeUs -> points.first.timeUs
                cut.firstKeptUs <= points.second.timeUs -> points.second.timeUs
                else -> null
            }
            val times = mp4.getSampleTimestampsUs(id)
            val index = Util.binarySearchCeil(times, cut.firstKeptUs, true, false)
            return cut.copy(media3NextKeyUs = media3Key, media3Snaps = index < times.size && times[index] == media3Key)
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun sampleTimes(channel: FileChannel): SampleTimes? {
        val size = channel.size()
        val budget = Budget()
        val candidates = extractors()
        val extractor = candidates.firstOrNull { sniffs(it, channel, size, budget) }
        candidates.filter { it !== extractor }.forEach { runCatching { it.release() } }
        extractor ?: return null
        try {
            val collected = ArrayList<CutSample>()
            val sounds = ArrayList<CutSample>()
            val output = Output(collected, sounds)
            extractor.init(output)
            val holder = PositionHolder()
            var input = DefaultExtractorInput(ChannelReader(channel, 0, budget), 0, size)
            val mp4 = extractor.underlyingImplementation as? Mp4Extractor
            while (true) {
                if (mp4 != null && output.prepared()) {
                    val id = output.tracks.entries.firstOrNull { it.value.type == C.TRACK_TYPE_VIDEO }?.key ?: return null
                    val sound = output.tracks.entries.firstOrNull { it.value.type == C.TRACK_TYPE_AUDIO }?.key
                    val pictures = mp4.getSampleTimestampsUs(id).copyOf().apply { sort() }.takeIf { it.isNotEmpty() } ?: return null
                    return SampleTimes(pictures, sound?.let { mp4.getSampleTimestampsUs(it).copyOf().apply { sort() } } ?: LongArray(0))
                }
                when (extractor.read(input, holder)) {
                    Extractor.RESULT_SEEK -> input = DefaultExtractorInput(ChannelReader(channel, holder.position, budget), holder.position, size)
                    Extractor.RESULT_END_OF_INPUT -> break
                }
            }
            val pictures = LongArray(collected.size) { collected[it].timeUs }.apply { sort() }.takeIf { it.isNotEmpty() } ?: return null
            return SampleTimes(pictures, LongArray(sounds.size) { sounds[it].timeUs }.apply { sort() })
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun head(channel: FileChannel): ByteArray {
        val buffer = ByteBuffer.allocate(HEAD_BYTES)
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, buffer.position().toLong()) <= 0) break
        }
        return buffer.array().copyOf(buffer.position())
    }

    private fun container(extractor: Extractor, head: ByteArray): String = when (extractor) {
        is Mp4Extractor, is FragmentedMp4Extractor, is MatroskaExtractor -> VideoContainers.sniff(head) ?: UNKNOWN
        is TsExtractor -> MP2T
        is PsExtractor -> MP2P
        is AviExtractor -> AVI
        is FlvExtractor -> FLV
        is OggExtractor -> OGG
        else -> UNKNOWN
    }

    private fun sniffs(extractor: Extractor, channel: FileChannel, size: Long, budget: Budget): Boolean = try {
        extractor.sniff(DefaultExtractorInput(ChannelReader(channel, 0, budget), 0, size))
    } catch (_: EOFException) {
        false
    } catch (_: ParserException) {
        false
    }

    private class Budget {
        var used = 0L
    }

    private class ChannelReader(private val channel: FileChannel, private var position: Long, private val budget: Budget) : DataReader {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val read = channel.read(ByteBuffer.wrap(buffer, offset, length), position)
            if (read <= 0) return C.RESULT_END_OF_INPUT
            position += read
            budget.used += read
            return read
        }
    }

    private class Output(private val pictures: MutableList<CutSample>? = null, private val sounds: MutableList<CutSample>? = null) :
        ExtractorOutput {
        val tracks = LinkedHashMap<Int, Track>()
        var ended = false
        var seekMap: SeekMap? = null
        private val scratch = ByteArray(1 shl 16)

        override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) {
            Track(type, scratch).also { track ->
                if (type == C.TRACK_TYPE_VIDEO && tracks.values.none { it.type == C.TRACK_TYPE_VIDEO }) track.collected = pictures
                if (type == C.TRACK_TYPE_AUDIO && tracks.values.none { it.type == C.TRACK_TYPE_AUDIO }) track.collected = sounds
            }
        }

        override fun endTracks() {
            ended = true
        }

        override fun seekMap(seekMap: SeekMap) {
            this.seekMap = seekMap
        }

        fun prepared(): Boolean = ended && seekMap != null && tracks.values.none { it.format == null }

        fun complete(): Boolean = prepared() && tracks.values.filter { it.type == C.TRACK_TYPE_VIDEO }.all { it.timed() }
    }

    private class Track(val type: Int, private val scratch: ByteArray) : TrackOutput {
        var format: Format? = null
        var durationUs = C.TIME_UNSET
        val times = ArrayList<Long>()
        var bytes = 0L
        var collected: MutableList<CutSample>? = null

        fun timed(): Boolean = (format?.frameRate ?: 0f) > 0f || times.size >= TIMED_SAMPLES

        override fun durationUs(durationUs: Long) {
            this.durationUs = durationUs
        }

        override fun format(format: Format) {
            this.format = format
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val read = input.read(scratch, 0, min(length, scratch.size))
            if (read == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                throw EOFException()
            }
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            data.skipBytes(length)
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            collected?.add(CutSample(timeUs, flags and C.BUFFER_FLAG_KEY_FRAME != 0))
            if (times.size < TIMED_SAMPLES) {
                times += timeUs
                bytes += size
            }
        }
    }
}
