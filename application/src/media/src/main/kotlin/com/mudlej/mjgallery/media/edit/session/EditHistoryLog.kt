package com.mudlej.mjgallery.media.edit.session

import java.nio.ByteBuffer
import java.util.zip.CRC32

internal object EditHistoryLog {
    const val VERSION = 1
    const val HEADER_BYTES = 6
    private const val MAGIC = 0x4D4A454C
    private const val FRAME_HEAD = 8

    fun header(): ByteArray = ByteBuffer.allocate(HEADER_BYTES).putInt(MAGIC).putShort(VERSION.toShort()).array()

    fun frame(position: Int, entry: ByteArray): ByteArray {
        val payload = ByteBuffer.allocate(4 + entry.size).putInt(position).put(entry).array()
        val crc = CRC32().apply { update(payload) }.value.toInt()
        return ByteBuffer.allocate(FRAME_HEAD + payload.size).putInt(payload.size).putInt(crc).put(payload).array()
    }

    class Frame(val position: Int, val offset: Int, val length: Int)

    sealed interface Scan {
        class Valid(val frames: List<Frame>, val end: Int, val torn: Boolean) : Scan
        data object Corrupt : Scan
    }

    fun scan(bytes: ByteArray): Scan {
        if (bytes.size < HEADER_BYTES) return Scan.Valid(emptyList(), 0, bytes.isNotEmpty())
        val buffer = ByteBuffer.wrap(bytes)
        if (buffer.int != MAGIC || buffer.short.toInt() and 0xffff != VERSION) return Scan.Corrupt
        val frames = ArrayList<Frame>()
        var at = HEADER_BYTES
        while (at < bytes.size) {
            val left = bytes.size - at
            if (left < FRAME_HEAD) return Scan.Valid(frames, at, true)
            val length = buffer.getInt(at)
            val crc = buffer.getInt(at + 4)
            if (length < 4) return if ((at until bytes.size).all { bytes[it] == 0.toByte() }) Scan.Valid(frames, at, true) else Scan.Corrupt
            if (length > left - FRAME_HEAD) return Scan.Valid(frames, at, true)
            val start = at + FRAME_HEAD
            val actual = CRC32().apply { update(bytes, start, length) }.value.toInt()
            val end = start + length
            if (actual != crc) return if (end == bytes.size) Scan.Valid(frames, at, true) else Scan.Corrupt
            frames += Frame(buffer.getInt(start), start + 4, length - 4)
            at = end
        }
        return Scan.Valid(frames, at, false)
    }
}
