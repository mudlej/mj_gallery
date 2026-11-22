package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel

internal object WebmInspect {
    private const val EBML = 0x1A45DFA3L
    private const val DOC_TYPE = 0x4282L
    private const val SEGMENT = 0x18538067L
    private const val SEEK_HEAD = 0x114D9B74L
    private const val SEEK = 0x4DBBL
    private const val INFO = 0x1549A966L
    private const val TRACKS = 0x1654AE6BL
    private const val TRACK_ENTRY = 0xAEL
    private const val CODEC_ID = 0x86L
    private const val CODEC_PRIVATE = 0x63A2L
    private const val VIDEO = 0xE0L
    private const val AUDIO = 0xE1L
    private const val COLOUR = 0x55B0L
    private const val MASTERING = 0x55D0L
    private const val CLUSTER = 0x1F43B675L
    private const val BLOCK_GROUP = 0xA0L
    private const val CODEC_DELAY = 0x56AAL
    private const val SEEK_PRE_ROLL = 0x56BBL
    private const val SAMPLING_FREQUENCY = 0xB5L
    private const val CHANNELS = 0x9FL
    private const val BIT_DEPTH = 0x6264L
    private const val PIXEL_WIDTH = 0xB0L
    private const val PIXEL_HEIGHT = 0xBAL
    private const val CUES = 0x1C53BB6BL
    private const val CUE_POINT = 0xBBL
    private const val CUE_TRACK_POSITIONS = 0xB7L
    private const val VOID = 0xECL
    private const val CRC = 0xBFL
    private const val VALUE_LIMIT = 1 shl 20
    private val CODECS = setOf("V_VP8", "V_VP9", "V_AV1", "A_VORBIS", "A_OPUS")

    private val MASTERS: Map<Long, Set<Long>> = mapOf(
        EBML to setOf(0x4286L, 0x42F7L, 0x42F2L, 0x42F3L, DOC_TYPE, 0x4287L, 0x4285L),
        SEGMENT to setOf(SEEK_HEAD, INFO, TRACKS, CLUSTER, CUES),
        SEEK_HEAD to setOf(SEEK),
        SEEK to setOf(0x53ABL, 0x53ACL),
        INFO to setOf(0x2AD7B1L, 0x4489L, 0x4D80L, 0x5741L, 0x73A4L),
        TRACKS to setOf(TRACK_ENTRY),
        TRACK_ENTRY to setOf(
            0xD7L, 0x73C5L, 0x83L, 0xB9L, 0x88L, 0x55AAL, 0x9CL, 0x6DE7L, 0x6DF8L, 0x23E383L, 0x23314FL, 0x55EEL,
            CODEC_ID, CODEC_PRIVATE, 0x56AAL, 0x56BBL, 0x22B59CL, VIDEO, AUDIO,
        ),
        VIDEO to setOf(
            0x9AL, 0x53B8L, 0x53C0L, 0xB0L, 0xBAL, 0x54AAL, 0x54BBL, 0x54CCL, 0x54DDL, 0x54B0L, 0x54BAL, 0x54B2L,
            0x54B3L, 0x2383E3L, COLOUR,
        ),
        COLOUR to (0x55B1L..0x55BDL).toSet() + MASTERING,
        MASTERING to (0x55D1L..0x55DAL).toSet(),
        AUDIO to setOf(0xB5L, 0x78B5L, 0x9FL, 0x6264L),
        CLUSTER to setOf(0xE7L, 0xA3L, BLOCK_GROUP, 0xABL, 0xA7L),
        CUES to setOf(CUE_POINT),
        CUE_POINT to setOf(0xB3L, CUE_TRACK_POSITIONS),
        CUE_TRACK_POSITIONS to setOf(0xF7L, 0xF1L, 0xF0L, 0xB2L, 0x5378L),
    )

    private class Element(val id: Long, val dataStart: Long, val end: Long, val unknownSize: Boolean)

    fun inspect(file: FileChannel) {
        val size = file.size()
        val header = element(file, 0, size)
        if (header.id != EBML || header.unknownSize) throw StripRejected("Not a WebM")
        walk(file, EBML, header.dataStart, header.end, open = false)
        if (docType(file, header) != "webm") throw StripRejected("Not a WebM")
        val segment = element(file, header.end, size)
        if (segment.id != SEGMENT) throw StripRejected("Expected Segment")
        walk(file, SEGMENT, segment.dataStart, segment.end, open = false)
        if (segment.end != size) throw StripRejected("Data after Segment")
    }

    fun checkTrackEntries(file: FileChannel) {
        val size = file.size()
        val header = element(file, 0, size)
        val segment = element(file, header.end, size)
        if (header.id != EBML || segment.id != SEGMENT) throw StripRejected("Not a WebM")
        var entries = 0
        var at = segment.dataStart
        while (at < segment.end && entries == 0) {
            val child = element(file, at, segment.end)
            if (child.id == TRACKS) {
                children(file, child).filter { it.id == TRACK_ENTRY }.forEach { checkEntry(file, it) }
                entries = children(file, child).count { it.id == TRACK_ENTRY }
            }
            if (child.unknownSize) break
            at = child.end
        }
        if (entries == 0) throw StripRejected("No track entries")
    }

    private fun checkEntry(file: FileChannel, entry: Element) {
        val fields = children(file, entry).associateBy { it.id }
        val codec = fields[CODEC_ID]?.let { text(file, it) } ?: throw StripRejected("Track without CodecID")
        if (codec in setOf("A_OPUS", "A_VORBIS") && CODEC_PRIVATE !in fields) throw StripRejected("$codec without CodecPrivate")
        if (codec == "A_OPUS" && (CODEC_DELAY !in fields || SEEK_PRE_ROLL !in fields)) throw StripRejected("Opus without CodecDelay or SeekPreRoll")
        val private = fields[CODEC_PRIVATE]?.let { value(file, it) }
        if (codec == "A_OPUS" && private?.let { it.size >= 19 && String(it, 0, 8, Charsets.US_ASCII) == "OpusHead" } != true) {
            throw StripRejected("Opus CodecPrivate is not an OpusHead")
        }
        if (codec == "A_VORBIS" && private?.firstOrNull() != 2.toByte()) throw StripRejected("Vorbis CodecPrivate is not three laced headers")
        if (codec.startsWith("A_")) {
            val audio = children(file, fields[AUDIO] ?: throw StripRejected("$codec without Audio")).associateBy { it.id }
            val rate = audio[SAMPLING_FREQUENCY]?.let { float(file, it) } ?: throw StripRejected("No SamplingFrequency")
            if (!(rate > 0.0)) throw StripRejected("SamplingFrequency $rate")
            val channels = audio[CHANNELS]?.let { unsigned(file, it) } ?: 1
            if (channels !in 1..8) throw StripRejected("Channels $channels")
            audio[BIT_DEPTH]?.let { if (it.end - it.dataStart > 1 || unsigned(file, it) !in 1..32) throw StripRejected("Bad BitDepth") }
        }
        if (codec.startsWith("V_")) {
            val video = children(file, fields[VIDEO] ?: throw StripRejected("$codec without Video")).associateBy { it.id }
            val width = video[PIXEL_WIDTH]?.let { unsigned(file, it) } ?: 0
            val height = video[PIXEL_HEIGHT]?.let { unsigned(file, it) } ?: 0
            if (width <= 0 || height <= 0) throw StripRejected("Picture size $width x $height")
        }
    }

    private fun children(file: FileChannel, parent: Element): List<Element> = buildList {
        var at = parent.dataStart
        while (at < parent.end) {
            val child = element(file, at, parent.end)
            add(child)
            at = child.end
        }
    }

    private fun unsigned(file: FileChannel, element: Element): Long {
        val bytes = value(file, element)
        if (bytes.size > 8) throw StripRejected("Integer too long")
        return bytes.fold(0L) { total, byte -> (total shl 8) or (byte.toLong() and 0xff) }
    }

    private fun float(file: FileChannel, element: Element): Double {
        val bytes = value(file, element)
        return when (bytes.size) {
            4 -> java.nio.ByteBuffer.wrap(bytes).float.toDouble()
            8 -> java.nio.ByteBuffer.wrap(bytes).double
            else -> throw StripRejected("Float of ${bytes.size} bytes")
        }
    }

    private fun walk(file: FileChannel, parent: Long, from: Long, to: Long, open: Boolean): Long {
        val allowed = MASTERS.getValue(parent)
        var at = from
        while (at < to) {
            val child = element(file, at, to)
            if (child.id !in allowed && child.id != VOID && child.id != CRC) {
                if (open && child.id in MASTERS.getValue(SEGMENT)) return at
                throw StripRejected("Unexpected WebM element 0x${child.id.toString(16)} in 0x${parent.toString(16)}")
            }
            if (child.unknownSize) {
                if (parent != SEGMENT || child.id != CLUSTER) throw StripRejected("Unknown size for 0x${child.id.toString(16)}")
                at = walk(file, CLUSTER, child.dataStart, to, open = true)
                continue
            }
            when (child.id) {
                VOID -> file.requireZeros(child.dataStart, child.end)
                CRC -> if (child.end - child.dataStart != 4L) throw StripRejected("Bad CRC-32 element")
                TRACK_ENTRY -> checkTrack(file, child)
                in MASTERS -> walk(file, child.id, child.dataStart, child.end, open = false)
            }
            at = child.end
        }
        return at
    }

    private fun checkTrack(file: FileChannel, track: Element) {
        walk(file, TRACK_ENTRY, track.dataStart, track.end, open = false)
        var codec: String? = null
        var private: ByteArray? = null
        var at = track.dataStart
        while (at < track.end) {
            val child = element(file, at, track.end)
            when (child.id) {
                CODEC_ID -> codec = text(file, child)
                CODEC_PRIVATE -> private = value(file, child)
            }
            at = child.end
        }
        if (codec !in CODECS) throw StripRejected("Unexpected codec '$codec'")
        if (codec == "A_VORBIS") private?.let(::checkVorbisComments)
    }

    private fun checkVorbisComments(private: ByteArray) {
        val cursor = private.cursor()
        val count = cursor.u8() + 1
        val sizes = MutableList(count - 1) {
            var size = 0
            do {
                val lace = cursor.u8()
                size += lace
            } while (lace == 255)
            size
        }
        sizes += (cursor.remaining - sizes.sum()).also { if (it < 0) throw StripRejected("Bad Vorbis lacing") }
        for (size in sizes) {
            val packet = cursor.take(size)
            if (packet.size < 7 || packet[0] != 3.toByte() || String(packet, 1, 6, Charsets.ISO_8859_1) != "vorbis") continue
            val comment = packet.cursor(7)
            val vendor = comment.u32le()
            if (vendor > comment.remaining) throw StripRejected("Bad Vorbis comment header")
            comment.skip(vendor.toInt())
            if (comment.u32le() != 0L) throw StripRejected("Vorbis comments present")
        }
    }

    private fun docType(file: FileChannel, header: Element): String? {
        var at = header.dataStart
        var type: String? = null
        while (at < header.end) {
            val child = element(file, at, header.end)
            if (child.id == DOC_TYPE) type = text(file, child)
            at = child.end
        }
        return type
    }

    private fun element(file: FileChannel, at: Long, to: Long): Element {
        if (to - at < 2) throw StripRejected("Truncated WebM element at $at")
        val head = file.readFully(at, minOf(12L, to - at).toInt())
        val idLength = vintLength(head[0], 4, at)
        if (idLength > head.size) throw StripRejected("Truncated WebM element at $at")
        var id = 0L
        for (index in 0 until idLength) id = (id shl 8) or (head[index].toLong() and 0xff)
        if (idLength >= head.size) throw StripRejected("Truncated WebM element at $at")
        val sizeLength = vintLength(head[idLength], 8, at)
        if (idLength + sizeLength > head.size) throw StripRejected("Truncated WebM element at $at")
        var size = (head[idLength].toLong() and 0xff) and (0xffL ushr sizeLength)
        for (index in 1 until sizeLength) size = (size shl 8) or (head[idLength + index].toLong() and 0xff)
        val dataStart = at + idLength + sizeLength
        val unknown = size == (1L shl (7 * sizeLength)) - 1
        if (unknown) return Element(id, dataStart, to, true)
        if (size > to - dataStart) throw StripRejected("Truncated WebM element at $at")
        return Element(id, dataStart, dataStart + size, false)
    }

    private fun vintLength(first: Byte, max: Int, at: Long): Int {
        val value = first.toInt() and 0xff
        val length = Integer.numberOfLeadingZeros(value) - 23
        if (value == 0 || length > max) throw StripRejected("Bad EBML variable-length integer at $at")
        return length
    }

    private fun value(file: FileChannel, element: Element): ByteArray {
        val length = element.end - element.dataStart
        if (length > VALUE_LIMIT) throw StripRejected("WebM value too large")
        return file.readFully(element.dataStart, length.toInt())
    }

    private fun text(file: FileChannel, element: Element): String =
        String(value(file, element), Charsets.UTF_8).trimEnd('\u0000')
}
