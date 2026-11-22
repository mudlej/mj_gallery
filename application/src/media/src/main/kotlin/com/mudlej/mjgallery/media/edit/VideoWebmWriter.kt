package com.mudlej.mjgallery.media.edit

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Muxer
import androidx.media3.muxer.MuxerException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(UnstableApi::class)
internal class VideoWebmWriter(path: String) : Muxer {
    private class Track(val number: Int, val format: Format, val video: Boolean) {
        var lastUs = -1L
        var stepUs = 0L
    }

    private class Sample(val track: Track, val timeUs: Long, val key: Boolean, val data: ByteArray)

    private val file = try {
        RandomAccessFile(path, "rw").apply { setLength(0) }
    } catch (failure: IOException) {
        throw MuxerException("WebM output unavailable", failure)
    }
    private val tracks = ArrayList<Track>()
    private val pending = ArrayList<Sample>()
    private var pendingBytes = 0L
    private val cues = ByteArrayOutputStream()
    private var segmentStart = 0L
    private var seekHeadAt = 0L
    private var infoAt = 0L
    private var tracksAt = 0L
    private var durationAt = 0L
    private var started = false
    private var closed = false

    override fun addTrack(format: Format): Int {
        if (started) throw MuxerException("Track added after samples", IllegalStateException())
        if (Math.floorMod(format.rotationDegrees, 360) != 0) {
            throw MuxerException("WebM cannot hold rotation ${format.rotationDegrees}", IllegalArgumentException())
        }
        val mime = format.sampleMimeType
        if (mime !in VideoOutputFormat.WEBM.video && mime !in VideoOutputFormat.WEBM.audio) {
            throw MuxerException("WebM cannot hold $mime", IllegalArgumentException())
        }
        tracks += Track(tracks.size + 1, format, MimeTypes.isVideo(mime))
        return tracks.size - 1
    }

    override fun writeSampleData(trackId: Int, data: ByteBuffer, bufferInfo: BufferInfo) {
        val track = tracks[trackId]
        if (bufferInfo.size == 0) return
        if (bufferInfo.presentationTimeUs < 0) throw MuxerException("Negative time ${bufferInfo.presentationTimeUs}", IllegalStateException())
        io {
            if (!started) header()
            val key = !track.video || bufferInfo.flags and C.BUFFER_FLAG_KEY_FRAME != 0
            if ((track.video && key && pending.any { it.track.video }) || pendingBytes > CLUSTER_BYTES) cluster()
            val bytes = ByteArray(bufferInfo.size).also { data.duplicate().get(it) }
            if (track.lastUs >= 0 && bufferInfo.presentationTimeUs > track.lastUs) track.stepUs = bufferInfo.presentationTimeUs - track.lastUs
            track.lastUs = maxOf(track.lastUs, bufferInfo.presentationTimeUs)
            pending += Sample(track, bufferInfo.presentationTimeUs, key, bytes)
            pendingBytes += bytes.size
        }
    }

    override fun addMetadataEntry(metadataEntry: Metadata.Entry) = Unit

    override fun close() {
        if (closed) return
        closed = true
        try {
            io {
                if (!started) header()
                cluster()
                val cuesAt = file.filePointer
                file.write(element(CUES, cues.toByteArray()))
                val end = file.filePointer
                file.seek(segmentStart - 8)
                file.write(ByteBuffer.allocate(8).putLong(end - segmentStart or (1L shl 56)).array())
                file.seek(seekHeadAt)
                file.write(seekHead(infoAt - segmentStart, tracksAt - segmentStart, cuesAt - segmentStart))
                val durationUs = tracks.maxOfOrNull { if (it.lastUs < 0) 0 else it.lastUs + it.stepUs } ?: 0
                file.seek(durationAt)
                file.write(ByteBuffer.allocate(8).putDouble(durationUs / 1000.0).array())
            }
        } finally {
            runCatching { file.close() }
        }
    }

    private fun header() {
        started = true
        file.write(element(EBML, uint(0x4286, 1) + uint(0x42F7, 1) + uint(0x42F2, 4) + uint(0x42F3, 8) + string(0x4282, "webm") +
            uint(0x4287, 4) + uint(0x4285, 2)))
        file.write(id(SEGMENT) + ByteArray(8))
        segmentStart = file.filePointer
        seekHeadAt = file.filePointer
        file.write(seekHead(0, 0, 0))
        infoAt = file.filePointer
        val info = uint(0x2AD7B1, 1_000_000) + string(0x4D80, APP) + string(0x5741, APP)
        durationAt = infoAt + id(INFO).size + size(info.size + 11).size + info.size + 3
        file.write(element(INFO, info + id(0x4489) + byteArrayOf(0x88.toByte()) + ByteArray(8)))
        tracksAt = file.filePointer
        file.write(element(TRACKS, tracks.fold(ByteArray(0)) { all, track -> all + entry(track) }))
    }

    private fun entry(track: Track): ByteArray {
        val format = track.format
        var body = uint(0xD7, track.number.toLong()) + uint(0x73C5, track.number.toLong()) + uint(0x83, if (track.video) 1L else 2L) +
            uint(0x9C, 0) + string(0x86, CODEC_IDS.getValue(checkNotNull(format.sampleMimeType)))
        private(format)?.let { body += element(0x63A2, it) }
        if (format.sampleMimeType == VideoCodecs.OPUS) opus(format).let { body += uint(0x56AA, it.delayNs) + uint(0x56BB, it.preRollNs) }
        body += if (track.video) {
            element(0xE0, uint(0xB0, format.width.toLong()) + uint(0xBA, format.height.toLong()) + (colour(format.colorInfo) ?: ByteArray(0)))
        } else element(0xE1, float(0xB5, format.sampleRate.toDouble()) + uint(0x9F, format.channelCount.toLong()))
        return element(0xAE, body)
    }

    private fun private(format: Format): ByteArray? = when (format.sampleMimeType) {
        VideoCodecs.OPUS -> opus(format).head
        VideoCodecs.VORBIS -> vorbis(format)
        else -> format.initializationData.firstOrNull()
    }

    private fun vorbis(format: Format): ByteArray {
        val (identification, setup) = format.initializationData.takeIf { it.size >= 2 }
            ?: throw MuxerException("Vorbis without headers", IllegalArgumentException())
        val vendor = APP.toByteArray(Charsets.UTF_8)
        val comment = byteArrayOf(3) + "vorbis".toByteArray(Charsets.US_ASCII) + littleInt(vendor.size) + vendor + littleInt(0) + byteArrayOf(1)
        fun lace(length: Int) = ByteArray(length / 255) { 0xFF.toByte() } + byteArrayOf((length % 255).toByte())
        return byteArrayOf(2) + lace(identification.size) + lace(comment.size) + identification + comment + setup
    }

    private class Opus(val head: ByteArray, val delayNs: Long, val preRollNs: Long)

    private fun opus(format: Format): Opus {
        val first = format.initializationData.firstOrNull() ?: throw MuxerException("Opus without OpusHead", IllegalArgumentException())
        val records = HashMap<String, ByteArray>()
        if (first.size >= 16 && String(first, 0, 8, Charsets.US_ASCII) == "AOPUSHDR") {
            var at = 0
            while (at + 16 <= first.size) {
                val length = ByteBuffer.wrap(first, at + 8, 8).order(ByteOrder.LITTLE_ENDIAN).long
                if (length < 0 || at + 16 + length > first.size) throw MuxerException("Bad Opus header record", IllegalArgumentException())
                records[String(first, at, 8, Charsets.US_ASCII)] = first.copyOfRange(at + 16, at + 16 + length.toInt())
                at += 16 + length.toInt()
            }
        }
        val head = records["AOPUSHDR"] ?: first
        if (head.size < 19 || String(head, 0, 8, Charsets.US_ASCII) != "OpusHead") throw MuxerException("Opus without OpusHead", IllegalArgumentException())
        val preSkipNs = ((head[11].toLong() and 0xff) shl 8 or (head[10].toLong() and 0xff)) * 1_000_000_000 / 48_000
        val delay = (records["AOPUSDLY"] ?: format.initializationData.getOrNull(1))?.takeIf { it.size == 8 }?.let(::littleLong) ?: preSkipNs
        val preRoll = (records["AOPUSPRL"] ?: format.initializationData.getOrNull(2))?.takeIf { it.size == 8 }?.let(::littleLong) ?: SEEK_PRE_ROLL_NS
        return Opus(head, delay, preRoll)
    }

    private fun colour(info: ColorInfo?): ByteArray? {
        if (info == null || !info.isDataSpaceValid) return null
        return element(0x55B0, uint(0x55B1, ColorInfo.colorSpaceToIsoMatrixCoefficients(info.colorSpace).toLong()) +
            uint(0x55B9, info.colorRange.toLong()) + uint(0x55BA, ColorInfo.colorTransferToIsoTransferCharacteristics(info.colorTransfer).toLong()) +
            uint(0x55BB, ColorInfo.colorSpaceToIsoColorPrimaries(info.colorSpace).toLong()))
    }

    private fun cluster() {
        if (pending.isEmpty()) return
        val samples = pending.sortedWith(compareBy({ it.timeUs }, { !it.track.video }))
        pending.clear()
        pendingBytes = 0
        val baseMs = samples.first().timeUs / 1000
        val blocks = ByteArrayOutputStream()
        blocks.write(uint(0xE7, baseMs))
        for (sample in samples) {
            val relative = sample.timeUs / 1000 - baseMs
            if (relative > Short.MAX_VALUE) throw MuxerException("Cluster longer than 32 s", IllegalStateException())
            val head = byteArrayOf((0x80 or sample.track.number).toByte(), (relative shr 8).toByte(), relative.toByte(),
                if (sample.key) 0x80.toByte() else 0)
            blocks.write(element(0xA3, head + sample.data))
        }
        val position = file.filePointer - segmentStart
        file.write(element(CLUSTER, blocks.toByteArray()))
        samples.firstOrNull { it.track.video && it.key }?.let { key ->
            cues.write(element(0xBB, uint(0xB3, key.timeUs / 1000) + element(0xB7, uint(0xF7, key.track.number.toLong()) + uint(0xF1, position))))
        }
    }

    private fun seekHead(info: Long, tracks: Long, cues: Long): ByteArray =
        element(SEEK_HEAD, listOf(INFO to info, TRACKS to tracks, CUES to cues).fold(ByteArray(0)) { all, (target, position) ->
            all + element(0x4DBB, element(0x53AB, id(target)) + id(0x53AC) + byteArrayOf(0x88.toByte()) + ByteBuffer.allocate(8).putLong(position).array())
        })

    private inline fun <T> io(block: () -> T): T = try {
        block()
    } catch (failure: IOException) {
        throw MuxerException("WebM write failed", failure)
    }

    private companion object {
        const val EBML = 0x1A45DFA3L
        const val SEGMENT = 0x18538067L
        const val SEEK_HEAD = 0x114D9B74L
        const val INFO = 0x1549A966L
        const val TRACKS = 0x1654AE6BL
        const val CLUSTER = 0x1F43B675L
        const val CUES = 0x1C53BB6BL
        const val APP = "MJ Gallery"
        const val SEEK_PRE_ROLL_NS = 80_000_000L
        const val CLUSTER_BYTES = 16L shl 20
        val CODEC_IDS = mapOf(VideoCodecs.VP8 to "V_VP8", VideoCodecs.VP9 to "V_VP9", VideoCodecs.OPUS to "A_OPUS", VideoCodecs.VORBIS to "A_VORBIS")

        fun id(value: Long): ByteArray {
            val length = (64 - java.lang.Long.numberOfLeadingZeros(value) + 7) / 8
            return ByteArray(length) { (value shr (8 * (length - 1 - it))).toByte() }
        }

        fun size(value: Int): ByteArray {
            var length = 1
            while (value.toLong() >= (1L shl (7 * length)) - 1) length++
            return ByteArray(length) { (value.toLong() shr (8 * (length - 1 - it))).toByte() }.also { it[0] = (it[0].toInt() or (0x80 shr (length - 1))).toByte() }
        }

        fun element(id: Long, body: ByteArray) = id(id) + size(body.size) + body

        fun uint(id: Long, value: Long): ByteArray {
            val length = maxOf(1, (64 - java.lang.Long.numberOfLeadingZeros(value) + 7) / 8)
            return element(id, ByteArray(length) { (value shr (8 * (length - 1 - it))).toByte() })
        }

        fun float(id: Long, value: Double) = element(id, ByteBuffer.allocate(8).putDouble(value).array())

        fun string(id: Long, value: String) = element(id, value.toByteArray(Charsets.UTF_8))

        fun littleLong(bytes: ByteArray): Long = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).long

        fun littleInt(value: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    }
}
