package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel

internal object WebpStrip : ContainerStrip {
    private val KEPT = setOf("VP8 ", "VP8L", "VP8X", "ALPH", "ANIM", "ANMF", "ICCP")
    private val FRAME = setOf("ALPH", "VP8 ", "VP8L")
    private const val FLAG_EXIF = 0x08
    private const val FLAG_XMP = 0x04
    private const val VP8X_SIZE = 10L
    private const val FRAME_HEADER = 16
    private const val EXIF_READ_LIMIT = 1L shl 20

    private class Chunk(val type: String, val start: Long, val size: Long) {
        val dataStart: Long get() = start + 8
        val end: Long get() = dataStart + size + (size and 1)
    }

    override fun strip(source: FileChannel, output: FileChannel) {
        val chunks = chunks(source)
        val extended = chunks.first().type == "VP8X"
        val orientation = if (!extended) 1 else chunks.firstOrNull { it.type == "EXIF" }
            ?.let { exifOrientation(source.readFully(it.dataStart, minOf(it.size, EXIF_READ_LIMIT).toInt())) } ?: 1
        val exif = orientation in 2..8
        output.position(0)
        output.writeFully(ByteArray(12))
        for (chunk in chunks) {
            when (chunk.type) {
                "VP8X" -> {
                    val data = source.readFully(chunk.dataStart, VP8X_SIZE.toInt())
                    val flags = (data[0].toInt() and (FLAG_EXIF or FLAG_XMP).inv()) or (if (exif) FLAG_EXIF else 0)
                    data[0] = flags.toByte()
                    output.writeFully(header("VP8X", VP8X_SIZE))
                    output.writeFully(data)
                }
                in KEPT -> {
                    source.copyRange(output, chunk.start, 8 + chunk.size)
                    if (chunk.size % 2 == 1L) output.writeFully(byteArrayOf(0))
                }
            }
        }
        if (exif) {
            output.writeFully(header("EXIF", 26))
            output.writeFully(ExifTiff.minimal(orientation))
        }
        val end = output.position()
        if (end - 8 > 0xffffffffL) throw StripRejected("WebP too large")
        output.writeAt(ByteWriter().ascii("RIFF").u32le(end - 8).ascii("WEBP").toByteArray(), 0)
        output.finishOutput()
    }

    override fun inspect(file: FileChannel) {
        val chunks = chunks(file)
        val vp8x = chunks.first().takeIf { it.type == "VP8X" }
        val flags = vp8x?.let { file.readFully(it.dataStart, 1)[0].toInt() and 0xff } ?: 0
        var exif = 0
        for (chunk in chunks) {
            when (chunk.type) {
                "EXIF" -> {
                    val clean = vp8x != null && chunk.size == 26L && ExifTiff.isMinimal(file.readFully(chunk.dataStart, 26))
                    if (++exif > 1 || !clean) throw StripRejected("Unexpected EXIF chunk")
                }
                !in KEPT -> throw StripRejected("Unexpected chunk ${chunk.type}")
            }
            if (chunk.size % 2 == 1L && file.readFully(chunk.end - 1, 1)[0] != 0.toByte()) {
                throw StripRejected("Non-zero padding in ${chunk.type}")
            }
        }
        if (flags and FLAG_XMP != 0) throw StripRejected("XMP flag set")
        if ((flags and FLAG_EXIF != 0) != (exif == 1)) throw StripRejected("EXIF flag mismatch")
    }

    private fun chunks(file: FileChannel): List<Chunk> {
        val size = file.size()
        if (size < 12) throw StripRejected("Not a WebP")
        val head = file.readFully(0, 12).cursor()
        if (head.fourCc() != "RIFF") throw StripRejected("Not a WebP")
        val total = head.u32le() + 8
        if (head.fourCc() != "WEBP") throw StripRejected("Not a WebP")
        if (total > size) throw StripRejected("Truncated RIFF")
        if (total < size) throw StripRejected("Data after RIFF")
        val chunks = walk(file, 12, total)
        val first = chunks.firstOrNull() ?: throw StripRejected("Empty WebP")
        if (first.type !in setOf("VP8X", "VP8 ", "VP8L")) throw StripRejected("Unexpected first chunk ${first.type}")
        if (chunks.drop(1).any { it.type == "VP8X" }) throw StripRejected("Misplaced VP8X")
        if (first.type == "VP8X" && first.size != VP8X_SIZE) throw StripRejected("Bad VP8X size")
        for (frame in chunks.filter { it.type == "ANMF" }) {
            if (frame.size < FRAME_HEADER) throw StripRejected("Bad ANMF size")
            walk(file, frame.dataStart + FRAME_HEADER, frame.dataStart + frame.size).forEach {
                if (it.type !in FRAME) throw StripRejected("Unexpected frame chunk ${it.type}")
            }
        }
        return chunks
    }

    private fun walk(file: FileChannel, from: Long, to: Long): List<Chunk> {
        val chunks = mutableListOf<Chunk>()
        var at = from
        while (at < to) {
            if (to - at < 8) throw StripRejected("Truncated chunk at $at")
            val header = file.readFully(at, 8).cursor()
            val chunk = Chunk(header.fourCc(), at, header.u32le())
            if (chunk.end > to) throw StripRejected("Truncated chunk ${chunk.type}")
            chunks += chunk
            at = chunk.end
        }
        return chunks
    }

    private fun header(type: String, size: Long) = ByteWriter().ascii(type).u32le(size).toByteArray()
}
