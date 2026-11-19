package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel
import java.util.zip.CRC32

internal object PngStrip : ContainerStrip {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val KEPT = setOf(
        "IHDR", "PLTE", "IDAT", "IEND", "tRNS", "cHRM", "gAMA", "iCCP", "sBIT", "sRGB", "cICP", "mDCV", "cLLI",
        "bKGD", "pHYs", "acTL", "fcTL", "fdAT",
    )
    private const val EXIF = "eXIf"
    private const val EXIF_READ_LIMIT = 1L shl 20

    private class Chunk(val type: String, val start: Long, val length: Long) {
        val end: Long get() = start + 12 + length
    }

    override fun strip(source: FileChannel, output: FileChannel) {
        val chunks = chunks(source)
        val orientation = chunks.firstOrNull { it.type == EXIF }
            ?.let { exifOrientation(source.readFully(it.start + 8, minOf(it.length, EXIF_READ_LIMIT).toInt())) } ?: 1
        output.position(0)
        output.writeFully(SIGNATURE)
        var pending = orientation in 2..8
        for (chunk in chunks) {
            if (pending && (chunk.type == "IDAT" || chunk.type == "fcTL")) {
                output.writeFully(chunk(EXIF, ExifTiff.minimal(orientation)))
                pending = false
            }
            when {
                chunk.type in KEPT -> source.copyRange(output, chunk.start, chunk.end - chunk.start)
                chunk.type[0] in 'A'..'Z' -> throw StripRejected("Unknown critical chunk ${chunk.type}")
            }
        }
        output.finishOutput()
    }

    override fun inspect(file: FileChannel) {
        val chunks = chunks(file)
        if (chunks.last().end != file.size()) throw StripRejected("Data after IEND")
        var exif = false
        var data = false
        for (chunk in chunks) {
            when (chunk.type) {
                EXIF -> {
                    val clean = !exif && !data && chunk.length == 26L &&
                        ExifTiff.isMinimal(file.readFully(chunk.start + 8, 26))
                    if (!clean) throw StripRejected("Unexpected eXIf")
                    exif = true
                }
                "IDAT" -> data = true
                !in KEPT -> throw StripRejected("Unexpected chunk ${chunk.type}")
            }
        }
    }

    private fun chunks(file: FileChannel): List<Chunk> {
        if (file.size() < 8 || !file.readFully(0, 8).contentEquals(SIGNATURE)) throw StripRejected("Not a PNG")
        val chunks = mutableListOf<Chunk>()
        var at = 8L
        var data = false
        while (true) {
            val header = file.readFully(at, 8).cursor()
            val length = header.u32()
            val type = header.fourCc()
            if (length > Int.MAX_VALUE) throw StripRejected("Chunk too long at $at")
            if (!type.all { it in 'A'..'Z' || it in 'a'..'z' }) throw StripRejected("Bad chunk type at $at")
            if (chunks.isEmpty() && type != "IHDR") throw StripRejected("IHDR must come first")
            val chunk = Chunk(type, at, length)
            if (chunk.end > file.size()) throw StripRejected("Truncated chunk $type")
            verifyCrc(file, chunk)
            chunks += chunk
            if (type == "IDAT") data = true
            if (type == "IEND") {
                if (!data) throw StripRejected("No image data")
                return chunks
            }
            at = chunk.end
        }
    }

    private fun verifyCrc(file: FileChannel, chunk: Chunk) {
        val crc = CRC32()
        var at = chunk.start + 4
        val end = chunk.end - 4
        while (at < end) {
            val step = minOf(end - at, 64L * 1024).toInt()
            crc.update(file.readFully(at, step))
            at += step
        }
        if (crc.value != file.readFully(end, 4).cursor().u32()) throw StripRejected("Bad CRC in ${chunk.type}")
    }

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val crc = CRC32().apply { update(type.latin1()); update(data) }
        return ByteWriter().u32(data.size.toLong()).ascii(type).bytes(data).u32(crc.value).toByteArray()
    }
}
