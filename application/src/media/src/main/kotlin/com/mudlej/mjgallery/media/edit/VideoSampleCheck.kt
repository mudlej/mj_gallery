package com.mudlej.mjgallery.media.edit

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.util.Log
import android.view.Surface
import com.mudlej.mjgallery.media.privacy.IsoBox
import com.mudlej.mjgallery.media.privacy.cursor
import com.mudlej.mjgallery.media.privacy.isoBoxes
import com.mudlej.mjgallery.media.privacy.readFully
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.math.abs

internal class WrittenSample(val timeUs: Long, val sync: Boolean, val bytes: Long = 0)

internal class Mp4PictureTrack(val samples: Int, val hiddenBefore: Boolean, val hiddenAfter: Boolean)

internal object VideoSampleCheck {
    private const val TAG = "VideoEditVerify"
    private const val TIME_TOLERANCE_US = 1_000L
    private const val LEADING_FRAMES = 4
    private const val TIMEOUT_US = 10_000L

    fun check(file: File, plan: VideoExportPlan, ran: VideoPictures): List<WrittenSample> {
        val samples = structure(file, plan.format)
        plan.expectedPictures?.let { expected -> check(samples.size == expected) { "pictures ${samples.size}, expected $expected" } }
        val cut = plan.cut ?: return samples
        val sourceEndUs = minOf(cut.completeUs, plan.clipEndUs ?: Long.MAX_VALUE) - cut.firstKeptUs
        val endUs = if (sourceEndUs >= Long.MAX_VALUE / 8) Long.MAX_VALUE / 8 else plan.outputUs(sourceEndUs)
        val joinUs = cut.nextKeyUs?.minus(cut.firstKeptUs)
        val expected = cut.timesUs.map { it - cut.firstKeptUs }.filterIndexed { index, _ -> index % plan.frameStep == 0 }
            .map(plan::outputUs).filter { it < endUs }
        val sorted = samples.map { it.timeUs }.sorted()
        val written = sorted.filter { it < endUs + TIME_TOLERANCE_US }.take(expected.size + 1)
        check(written.size >= expected.size && expected.indices.all { abs(written[it] - expected[it]) <= TIME_TOLERANCE_US }) {
            "first times ${written.take(8)}, expected ${expected.take(8)}"
        }
        if (expected.isEmpty()) return samples
        val join = joinUs?.takeIf { ran == VideoPictures.JOINED }?.let { at -> expected.indexOfFirst { it >= at } }?.takeIf { it >= 0 } ?: 0
        decode(file, samples, expected[minOf(expected.lastIndex, join + LEADING_FRAMES)])
        return samples
    }

    fun structure(file: File, format: VideoOutputFormat): List<WrittenSample> {
        val samples = walk(file)
        check(samples.isNotEmpty() && samples.first().sync) { "first picture is not a key frame" }
        check(samples.map { it.timeUs }.toSet().size == samples.size) { "two pictures share a time" }
        check(samples.minOf { it.timeUs } >= 0) { "a picture before zero" }
        if (format != VideoOutputFormat.WEBM) {
            val track = mp4(file) ?: return samples.also { check(false) { "no picture track in the sample table" } }
            check(track.samples == samples.size) { "sample table lists ${track.samples}, reader returns ${samples.size}" }
            check(!track.hiddenBefore && !track.hiddenAfter) { "edit list hides pictures" }
        }
        return samples
    }

    fun walk(file: File): List<WrittenSample> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("video/") }
            extractor.selectTrack(track)
            val samples = ArrayList<WrittenSample>()
            while (extractor.sampleTrackIndex >= 0) {
                samples += WrittenSample(extractor.sampleTime, extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0,
                    extractor.sampleSize)
                extractor.advance()
            }
            return samples
        } finally {
            extractor.release()
        }
    }

    private fun decode(file: File, samples: List<WrittenSample>, throughUs: Long) {
        val wanted = samples.map { it.timeUs }.filter { it <= throughUs }.toMutableSet()
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("video/") }
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)
            codec = (if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(format.mime())).apply {
                configure(format, surface, null, 0)
                start()
            }
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (wanted.isNotEmpty()) {
                if (!inputDone) {
                    val input = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (input >= 0) {
                        val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
                        if (size < 0 || extractor.sampleTime > throughUs + 30 * TIMEOUT_US) {
                            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index >= 0) {
                    idle = 0
                    if (info.size > 0 || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) wanted -= info.presentationTimeUs
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (++idle > 500) break
            }
            check(wanted.isEmpty()) { "pictures not decoded: ${wanted.sorted().take(8)}" }
        } catch (failure: IllegalStateException) {
            check(false) { "decoder failed: $failure" }
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            surface.release()
            texture.release()
            extractor.release()
        }
    }

    fun mp4(file: File): Mp4PictureTrack? = RandomAccessFile(file, "r").use { access ->
        val channel = access.channel
        val moov = channel.isoBoxes(0, channel.size()).firstOrNull { it.type == "moov" } ?: return null
        val movieScale = channel.children(moov).firstOrNull { it.type == "mvhd" }?.let { channel.timescale(it) } ?: return null
        channel.children(moov).filter { it.type == "trak" }.firstNotNullOfOrNull { trak -> picture(channel, trak, movieScale) }
    }

    private fun picture(channel: FileChannel, trak: IsoBox, movieScale: Long): Mp4PictureTrack? {
        val trakChildren = channel.children(trak)
        val mdia = trakChildren.firstOrNull { it.type == "mdia" } ?: return null
        val mdiaChildren = channel.children(mdia)
        val handler = mdiaChildren.firstOrNull { it.type == "hdlr" }?.let { String(channel.readFully(it.payloadStart + 8, 4), Charsets.US_ASCII) }
        if (handler != "vide") return null
        val mediaScale = mdiaChildren.firstOrNull { it.type == "mdhd" }?.let { channel.timescale(it) } ?: return null
        val stbl = channel.children(mdiaChildren.first { it.type == "minf" }).first { it.type == "stbl" }
        val tables = channel.children(stbl).associateBy { it.type }
        val count = tables["stsz"]?.let { channel.body(it).apply { skip(4) }.u32().toInt() } ?: return null
        val decode = LongArray(count)
        tables["stts"]?.let { box ->
            val body = channel.body(box)
            var sample = 0
            var time = 0L
            repeat(body.u32().toInt()) {
                val run = body.u32().toInt()
                val delta = body.u32()
                repeat(run) { if (sample < count) decode[sample++] = time.also { time += delta } }
            }
        }
        val presentation = decode.copyOf()
        tables["ctts"]?.let { box ->
            val body = channel.body(box)
            var sample = 0
            repeat(body.u32().toInt()) {
                val run = body.u32().toInt()
                val offset = body.u32().toInt().toLong()
                repeat(run) { if (sample < count) presentation[sample++] += offset }
            }
        }
        val first = presentation.minOrNull() ?: 0L
        val last = presentation.maxOrNull() ?: 0L
        val edits = trakChildren.firstOrNull { it.type == "edts" }?.let { edts ->
            channel.children(edts).firstOrNull { it.type == "elst" }?.let { elst ->
                val body = channel.readFully(elst.payloadStart, (elst.end - elst.payloadStart).toInt()).cursor()
                val version = body.u8().also { body.u24() }
                List(body.u32().toInt()) {
                    val duration = if (version == 1) (body.u32() shl 32) or body.u32() else body.u32()
                    val media = if (version == 1) (body.u32() shl 32) or body.u32() else body.u32().toInt().toLong()
                    body.skip(4)
                    duration to media
                }
            }
        }.orEmpty().filter { it.second != -1L }
        val hiddenBefore = edits.size > 1 || edits.any { it.second > first }
        val shownEnd = edits.singleOrNull()?.let { (duration, media) -> media + duration * mediaScale / movieScale }
        val frame = if (count > 1) (last - first) / (count - 1) else 0L
        val hiddenAfter = shownEnd != null && shownEnd < last - frame / 2
        if (hiddenBefore || hiddenAfter) Log.w(TAG, "picture edits $edits, presentation $first..$last at $mediaScale")
        return Mp4PictureTrack(count, hiddenBefore, hiddenAfter)
    }

    private fun FileChannel.children(box: IsoBox) = isoBoxes(box.payloadStart, box.end)

    private fun FileChannel.body(box: IsoBox) = readFully(box.payloadStart, (box.end - box.payloadStart).toInt()).cursor().apply { skip(4) }

    private fun FileChannel.timescale(box: IsoBox): Long {
        val body = readFully(box.payloadStart, minOf(32L, box.end - box.payloadStart).toInt()).cursor()
        val version = body.u8().also { body.u24() }
        body.skip(if (version == 1) 16 else 8)
        return body.u32()
    }

    private inline fun check(value: Boolean, reason: () -> String) {
        if (!value) {
            Log.w(TAG, reason())
            throw Refusal(EditFailure.VERIFY_FAILED)
        }
    }
}
