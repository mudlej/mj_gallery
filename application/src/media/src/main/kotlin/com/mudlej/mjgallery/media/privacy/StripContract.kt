package com.mudlej.mjgallery.media.privacy

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

internal class StripRejected(message: String) : IOException(message)

internal interface ContainerStrip {
    fun strip(source: FileChannel, output: FileChannel)

    fun inspect(file: FileChannel)
}

internal fun FileChannel.readFully(position: Long, length: Int): ByteArray {
    if (length < 0 || position < 0 || position + length > size()) throw StripRejected("Truncated at $position")
    val buffer = ByteBuffer.allocate(length)
    var at = position
    while (buffer.hasRemaining()) {
        val read = read(buffer, at)
        if (read < 0) throw StripRejected("Truncated at $at")
        at += read
    }
    return buffer.array()
}

internal fun FileChannel.writeFully(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
    val buffer = ByteBuffer.wrap(bytes, offset, length)
    while (buffer.hasRemaining()) write(buffer)
}

internal fun FileChannel.copyRange(output: FileChannel, position: Long, length: Long) {
    if (length < 0 || position < 0 || position + length > size()) throw StripRejected("Truncated at $position")
    var done = 0L
    while (done < length) {
        val moved = transferTo(position + done, length - done, output)
        if (moved <= 0) throw StripRejected("Copy stalled at ${position + done}")
        done += moved
    }
}

internal object ExifTiff {
    private const val ORIENTATION = 0x0112

    fun orientation(tiff: ByteArray): Int = try {
        val order = when {
            tiff.size >= 8 && tiff[0] == 'I'.code.toByte() && tiff[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            tiff.size >= 8 && tiff[0] == 'M'.code.toByte() && tiff[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> null
        }
        if (order == null) 1 else {
            val buffer = ByteBuffer.wrap(tiff).order(order)
            val ifd = buffer.getInt(4)
            val count = buffer.getShort(ifd).toInt() and 0xffff
            (0 until count).firstNotNullOfOrNull { index ->
                val entry = ifd + 2 + index * 12
                if ((buffer.getShort(entry).toInt() and 0xffff) == ORIENTATION) buffer.getShort(entry + 8).toInt() and 0xffff else null
            }?.takeIf { it in 1..8 } ?: 1
        }
    } catch (_: IndexOutOfBoundsException) {
        1
    }

    fun minimal(orientation: Int): ByteArray {
        require(orientation in 2..8)
        return ByteBuffer.allocate(26).order(ByteOrder.BIG_ENDIAN).apply {
            put('M'.code.toByte()); put('M'.code.toByte()); putShort(42); putInt(8)
            putShort(1)
            putShort(ORIENTATION.toShort()); putShort(3); putInt(1); putShort(orientation.toShort()); putShort(0)
            putInt(0)
        }.array()
    }

    fun isMinimal(tiff: ByteArray): Boolean {
        val value = orientation(tiff)
        return value in 2..8 && tiff.contentEquals(minimal(value))
    }
}

internal val EXIF_PREFIX = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
