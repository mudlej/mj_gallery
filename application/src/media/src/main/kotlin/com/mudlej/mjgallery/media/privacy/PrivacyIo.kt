package com.mudlej.mjgallery.media.privacy

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal class ByteWriter {
    private val out = ByteArrayOutputStream()
    val size: Int get() = out.size()

    fun u8(value: Int) = apply { out.write(value and 0xff) }
    fun u16(value: Int) = apply { u8(value ushr 8); u8(value) }
    fun u24(value: Int) = apply { u8(value ushr 16); u16(value and 0xffff) }
    fun u32(value: Long) = apply { u16((value ushr 16).toInt() and 0xffff); u16(value.toInt() and 0xffff) }
    fun u64(value: Long) = apply { u32(value ushr 32); u32(value and 0xffffffffL) }
    fun u16le(value: Int) = apply { u8(value); u8(value ushr 8) }
    fun u24le(value: Int) = apply { u16le(value and 0xffff); u8(value ushr 16) }
    fun u32le(value: Long) = apply { u16le(value.toInt() and 0xffff); u16le((value ushr 16).toInt() and 0xffff) }
    fun bytes(value: ByteArray) = apply { out.write(value, 0, value.size) }
    fun ascii(value: String) = bytes(value.latin1())
    fun toByteArray(): ByteArray = out.toByteArray()
}

internal class ArrayCursor(private val bytes: ByteArray, var at: Int, val end: Int) {
    init {
        if (at < 0 || end > bytes.size || at > end) throw StripRejected("Bad structure range $at..$end")
    }

    val remaining: Int get() = end - at

    private fun need(count: Int) {
        if (count < 0 || count > end - at) throw StripRejected("Truncated structure at $at")
    }

    fun u8(): Int {
        need(1)
        return bytes[at++].toInt() and 0xff
    }

    fun u16(): Int = (u8() shl 8) or u8()
    fun u24(): Int = (u8() shl 16) or u16()
    fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
    fun u64(): Long = ((u32() shl 32) or u32()).also { if (it < 0) throw StripRejected("Value out of range") }
    fun u16le(): Int = u8() or (u8() shl 8)
    fun u32le(): Long = u16le().toLong() or (u16le().toLong() shl 16)

    fun sized(size: Int): Long = when (size) {
        0 -> 0L
        4 -> u32()
        8 -> u64()
        else -> throw StripRejected("Unsupported field size $size")
    }

    fun fourCc(): String {
        need(4)
        return String(bytes, at, 4, Charsets.ISO_8859_1).also { at += 4 }
    }

    fun take(count: Int): ByteArray {
        need(count)
        return bytes.copyOfRange(at, at + count).also { at += count }
    }

    fun skip(count: Int) {
        need(count)
        at += count
    }

    fun expectEnd() {
        if (at != end) throw StripRejected("Unexpected bytes at $at")
    }
}

internal class ChannelCursor(private val channel: FileChannel, start: Long) {
    private val buffer: ByteBuffer = ByteBuffer.allocate(64 * 1024).apply { limit(0) }
    private var bufferStart = start

    val position: Long get() = bufferStart + buffer.position()

    fun next(): Int {
        if (!buffer.hasRemaining()) {
            bufferStart += buffer.limit()
            buffer.clear()
            val read = channel.read(buffer, bufferStart)
            buffer.flip()
            if (read <= 0) return -1
        }
        return buffer.get().toInt() and 0xff
    }

    fun require(): Int = next().also { if (it < 0) throw StripRejected("Truncated at $position") }

    fun bytes(count: Int): ByteArray = ByteArray(count) { require().toByte() }

    fun skip(count: Long) {
        val target = position + count
        if (count < 0 || target > channel.size()) throw StripRejected("Truncated at $position")
        bufferStart = target
        buffer.clear().limit(0)
    }
}

private val ZEROS = ByteArray(64 * 1024)

internal fun FileChannel.writeZeros(count: Long) {
    var left = count
    while (left > 0) {
        val step = minOf(left, ZEROS.size.toLong()).toInt()
        writeFully(ZEROS, 0, step)
        left -= step
    }
}

internal fun FileChannel.writeAt(bytes: ByteArray, position: Long) {
    val buffer = ByteBuffer.wrap(bytes)
    while (buffer.hasRemaining()) write(buffer, position + buffer.position())
}

internal fun FileChannel.requireZeros(from: Long, to: Long) {
    var at = from
    while (at < to) {
        val step = minOf(to - at, ZEROS.size.toLong()).toInt()
        if (readFully(at, step).any { it != 0.toByte() }) throw StripRejected("Unexpected data at $at")
        at += step
    }
}

internal fun FileChannel.finishOutput() {
    truncate(position())
}

internal fun String.latin1(): ByteArray = toByteArray(Charsets.ISO_8859_1)

internal fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

internal fun ByteArray.cursor(at: Int = 0): ArrayCursor = ArrayCursor(this, at, size)

internal fun exifOrientation(payload: ByteArray): Int =
    ExifTiff.orientation(if (payload.startsWith(EXIF_PREFIX)) payload.copyOfRange(EXIF_PREFIX.size, payload.size) else payload)
