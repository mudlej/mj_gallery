package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel

internal class IsoBox(val type: String, val start: Long, val headerSize: Int, val size: Long) {
    val payloadStart: Long get() = start + headerSize
    val end: Long get() = start + size
}

internal fun parseIsoBoxes(start: Long, end: Long, read: (Long, Int) -> ByteArray): List<IsoBox> {
    val boxes = mutableListOf<IsoBox>()
    var at = start
    while (at < end) {
        if (end - at < 8) throw StripRejected("Truncated box at $at")
        val head = read(at, 8).cursor()
        var size = head.u32()
        val type = head.fourCc()
        var header = 8
        when (size) {
            1L -> {
                if (end - at < 16) throw StripRejected("Truncated box at $at")
                size = read(at + 8, 8).cursor().u64()
                header = 16
            }
            0L -> size = end - at
        }
        if (type == "uuid") header += 16
        if (size < header || size > end - at) throw StripRejected("Bad size for box '$type' at $at")
        boxes += IsoBox(type, at, header, size)
        at += size
    }
    return boxes
}

internal fun FileChannel.isoBoxes(start: Long, end: Long): List<IsoBox> =
    parseIsoBoxes(start, end) { position, length -> readFully(position, length) }

internal fun ByteArray.isoBoxes(start: Int, end: Int): List<IsoBox> {
    if (start < 0 || end > size || start > end) throw StripRejected("Bad box range $start..$end")
    return parseIsoBoxes(start.toLong(), end.toLong()) { position, length ->
        if (position + length > end) throw StripRejected("Truncated box at $position")
        copyOfRange(position.toInt(), position.toInt() + length)
    }
}

internal fun ByteArray.isoChildren(box: IsoBox): List<IsoBox> = isoBoxes(box.payloadStart.toInt(), box.end.toInt())

internal fun ByteArray.range(box: IsoBox): ByteArray = copyOfRange(box.start.toInt(), box.end.toInt())

internal fun ByteArray.payloadCursor(box: IsoBox): ArrayCursor = ArrayCursor(this, box.payloadStart.toInt(), box.end.toInt())

internal fun isoBox(type: String, payload: ByteArray): ByteArray {
    val size = 8L + payload.size
    if (size > 0xffffffffL) throw StripRejected("Box '$type' too large")
    return ByteWriter().u32(size).ascii(type).bytes(payload).toByteArray()
}

internal fun isoFullBox(type: String, version: Int, flags: Int, payload: ByteArray): ByteArray =
    isoBox(type, ByteWriter().u8(version).u24(flags).bytes(payload).toByteArray())
