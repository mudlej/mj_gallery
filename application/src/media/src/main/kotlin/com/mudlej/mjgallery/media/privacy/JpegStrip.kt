package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel

internal object JpegStrip : ContainerStrip {
    private const val SOI = 0xD8
    private const val EOI = 0xD9
    private const val SOS = 0xDA
    private const val DNL = 0xDC
    private const val APP0 = 0xE0
    private const val APP1 = 0xE1
    private const val APP2 = 0xE2
    private const val APP14 = 0xEE
    private const val APP15 = 0xEF
    private const val COM = 0xFE
    private const val ADOBE_LENGTH = 12
    private const val JFIF_LENGTH = 14
    private val TABLES = setOf(0xC4, 0xCC, 0xDB, 0xDD)
    private val JFIF = "JFIF\u0000".latin1()
    private val ICC = "ICC_PROFILE\u0000".latin1()
    private val ADOBE = "Adobe".latin1()

    private class Segment(val marker: Int, val start: Long, val end: Long)

    override fun strip(source: FileChannel, output: FileChannel) {
        val segments = segments(source)
        val exif = segments.asSequence().filter { it.marker == APP1 }.map { payload(source, it) }
            .firstOrNull { it.startsWith(EXIF_PREFIX) }
        val orientation = exif?.let(::exifOrientation) ?: 1
        val app1 = if (orientation in 2..8) segment(APP1, EXIF_PREFIX + ExifTiff.minimal(orientation)) else null
        val jfifFirst = segments.getOrNull(1)?.let { it.marker == APP0 && isJfif(payload(source, it)) } == true
        output.position(0)
        output.writeFully(byteArrayOf(0xFF.toByte(), SOI.toByte()))
        if (!jfifFirst) app1?.let(output::writeFully)
        var jfifWritten = false
        for ((index, segment) in segments.withIndex()) {
            if (index == 0) continue
            when (segment.marker) {
                APP0 -> {
                    val payload = payload(source, segment)
                    if (!jfifWritten && isJfif(payload)) {
                        output.writeFully(segment(APP0, payload.copyOf(JFIF_LENGTH).also { it[12] = 0; it[13] = 0 }))
                        jfifWritten = true
                        if (index == 1) app1?.let(output::writeFully)
                    }
                }
                APP2 -> if (payload(source, segment).startsWith(ICC)) copy(source, output, segment)
                APP14 -> {
                    val payload = payload(source, segment)
                    if (payload.startsWith(ADOBE)) {
                        if (payload.size != ADOBE_LENGTH) throw StripRejected("Unexpected Adobe segment")
                        copy(source, output, segment)
                    }
                }
                in APP0..APP15, COM -> Unit
                else -> copy(source, output, segment)
            }
        }
        output.finishOutput()
    }

    override fun inspect(file: FileChannel) {
        val segments = segments(file)
        if (segments.last().end != file.size()) throw StripRejected("Data after EOI")
        var app0 = 0
        var app1 = 0
        for (segment in segments.drop(1)) {
            when (segment.marker) {
                APP0 -> {
                    val payload = payload(file, segment)
                    val clean = payload.size == JFIF_LENGTH && payload.startsWith(JFIF) && payload[12] == 0.toByte() &&
                        payload[13] == 0.toByte()
                    if (++app0 > 1 || !clean) throw StripRejected("Unexpected APP0")
                }
                APP1 -> {
                    val payload = payload(file, segment)
                    val clean = payload.startsWith(EXIF_PREFIX) &&
                        ExifTiff.isMinimal(payload.copyOfRange(EXIF_PREFIX.size, payload.size))
                    if (++app1 > 1 || !clean) throw StripRejected("Unexpected APP1")
                }
                APP2 -> if (!payload(file, segment).startsWith(ICC)) throw StripRejected("Unexpected APP2")
                APP14 -> {
                    val payload = payload(file, segment)
                    if (payload.size != ADOBE_LENGTH || !payload.startsWith(ADOBE)) throw StripRejected("Unexpected APP14")
                }
                in APP0..APP15, COM -> throw StripRejected("Unexpected marker ${segment.marker}")
            }
        }
    }

    private fun segments(file: FileChannel): List<Segment> {
        val size = file.size()
        if (size < 4 || byte(file, 0) != 0xFF || byte(file, 1) != SOI) throw StripRejected("Not a JPEG")
        val segments = mutableListOf(Segment(SOI, 0, 2))
        var at = 2L
        var frame = false
        var scan = false
        while (true) {
            if (byte(file, at) != 0xFF) throw StripRejected("Expected marker at $at")
            var codeAt = at + 1
            var code = byte(file, codeAt)
            while (code == 0xFF) code = byte(file, ++codeAt)
            val start = codeAt - 1
            when {
                code == EOI -> {
                    if (!scan) throw StripRejected("EOI before any scan")
                    segments += Segment(EOI, start, codeAt + 1)
                    return segments
                }
                code == SOS -> {
                    if (!frame) throw StripRejected("Scan before frame")
                    val end = entropyEnd(file, lengthEnd(file, codeAt))
                    segments += Segment(SOS, start, end)
                    scan = true
                    at = end
                }
                isFrame(code) -> {
                    if (frame) throw StripRejected("Multiple frames")
                    frame = true
                    at = lengthEnd(file, codeAt).also { segments += Segment(code, start, it) }
                }
                code in TABLES || code in APP0..APP15 || code == COM || code == DNL ->
                    at = lengthEnd(file, codeAt).also { segments += Segment(code, start, it) }
                else -> throw StripRejected("Unsupported marker $code at $start")
            }
        }
    }

    private fun isFrame(code: Int) = code in 0xC0..0xCF && code != 0xC4 && code != 0xC8 && code != 0xCC

    private fun lengthEnd(file: FileChannel, codeAt: Long): Long {
        val length = file.readFully(codeAt + 1, 2).cursor().u16()
        if (length < 2) throw StripRejected("Bad segment length at $codeAt")
        return (codeAt + 1 + length).also { if (it > file.size()) throw StripRejected("Truncated segment at $codeAt") }
    }

    private fun entropyEnd(file: FileChannel, start: Long): Long {
        val cursor = ChannelCursor(file, start)
        while (true) {
            if (cursor.require() != 0xFF) continue
            val marker = cursor.position - 1
            var code = cursor.require()
            var filled = false
            while (code == 0xFF) {
                filled = true
                code = cursor.require()
            }
            when (code) {
                0 -> if (filled) throw StripRejected("Bad stuffing at $marker")
                in 0xD0..0xD7 -> Unit
                else -> return marker
            }
        }
    }

    private fun byte(file: FileChannel, at: Long): Int = file.readFully(at, 1)[0].toInt() and 0xff

    private fun payload(file: FileChannel, segment: Segment): ByteArray =
        file.readFully(segment.start + 4, (segment.end - segment.start - 4).toInt())

    private fun copy(source: FileChannel, output: FileChannel, segment: Segment) =
        source.copyRange(output, segment.start, segment.end - segment.start)

    private fun isJfif(payload: ByteArray) = payload.size >= JFIF_LENGTH && payload.startsWith(JFIF)

    private fun segment(marker: Int, payload: ByteArray): ByteArray =
        ByteWriter().u8(0xFF).u8(marker).u16(payload.size + 2).bytes(payload).toByteArray()
}
