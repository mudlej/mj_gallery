package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.domain.media.LocationDetails
import com.mudlej.mjgallery.media.details.parseIso6709
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal sealed interface ContainerLocation {
    object Absent : ContainerLocation
    object Unparsed : ContainerLocation
    data class Found(val coordinates: LocationDetails.Coordinates) : ContainerLocation
}

internal object VideoLocationBoxes {
    private const val XYZ = "©xyz"
    private const val APPLE_KEY = "com.apple.quicktime.location.ISO6709"
    private const val MAX_MOOV_BYTES = 64 shl 20

    private class Box(val type: String, val start: Int, val payload: Int, val end: Int)

    private class Malformed : RuntimeException(null, null, false, false)

    fun read(channel: FileChannel): ContainerLocation {
        val size = channel.size()
        var at = 0L
        val header = ByteBuffer.allocate(16)
        while (at + 8 <= size) {
            header.clear()
            channel.read(header, at)
            if (header.position() < 8) return ContainerLocation.Absent
            var length = header.getInt(0).toLong() and 0xffffffffL
            val type = String(header.array(), 4, 4, Charsets.ISO_8859_1)
            if (length == 1L) {
                if (header.position() < 16) return ContainerLocation.Absent
                length = header.getLong(8)
            } else if (length == 0L) {
                length = size - at
            }
            if (length < 8 || at + length > size) return ContainerLocation.Absent
            if (type == "moov") {
                if (length > MAX_MOOV_BYTES) return ContainerLocation.Unparsed
                val bytes = ByteBuffer.allocate(length.toInt())
                while (bytes.hasRemaining()) if (channel.read(bytes, at + bytes.position()) < 0) return ContainerLocation.Unparsed
                return fromMoov(bytes.array())
            }
            at += length
        }
        return ContainerLocation.Absent
    }

    fun fromMoov(moov: ByteArray): ContainerLocation = try {
        val root = boxes(moov, 0, moov.size).single { it.type == "moov" }
        val found = ArrayList<LocationDetails.Coordinates?>()
        for (child in boxes(moov, root.payload, root.end)) when (child.type) {
            "udta" -> for (box in boxes(moov, child.payload, child.end)) when (box.type) {
                XYZ -> found += xyz(moov, box)
                "loci" -> found += loci(moov, box)
                "meta" -> metaChildren(moov, box).firstOrNull { it.type == "ilst" }?.let { ilst ->
                    boxes(moov, ilst.payload, ilst.end).filter { it.type == XYZ }.forEach { found += data(moov, it) }
                }
            }
            "meta" -> apple(moov, child, found)
        }
        found.firstOrNull { it != null }?.let { ContainerLocation.Found(it) }
            ?: if (found.isEmpty()) ContainerLocation.Absent else ContainerLocation.Unparsed
    } catch (_: Malformed) {
        ContainerLocation.Unparsed
    } catch (_: IndexOutOfBoundsException) {
        ContainerLocation.Unparsed
    } catch (_: NoSuchElementException) {
        ContainerLocation.Unparsed
    }

    private fun boxes(bytes: ByteArray, start: Int, end: Int): List<Box> {
        val result = ArrayList<Box>()
        var at = start
        while (end - at >= 8) {
            val length = u32(bytes, at)
            if (length == 0L) break
            if (length < 8 || length > end - at) throw Malformed()
            result += Box(String(bytes, at + 4, 4, Charsets.ISO_8859_1), at, at + 8, at + length.toInt())
            at += length.toInt()
        }
        return result
    }

    private fun u32(bytes: ByteArray, at: Int): Long = ByteBuffer.wrap(bytes, at, 4).int.toLong() and 0xffffffffL

    private fun u16(bytes: ByteArray, at: Int): Int = ((bytes[at].toInt() and 0xff) shl 8) or (bytes[at + 1].toInt() and 0xff)

    private fun text(bytes: ByteArray, from: Int, to: Int) = String(bytes, from, maxOf(0, to - from), Charsets.UTF_8).trimEnd('\u0000')

    private fun xyz(bytes: ByteArray, box: Box): LocationDetails.Coordinates? {
        val length = u16(bytes, box.payload)
        val from = box.payload + 4
        return parseIso6709(text(bytes, from, minOf(box.end, from + length)))
    }

    private fun loci(bytes: ByteArray, box: Box): LocationDetails.Coordinates? {
        var at = box.payload + 6
        if (at + 1 < box.end && bytes[at] == 0xFE.toByte() && bytes[at + 1] == 0xFF.toByte()) {
            at += 2
            while (u16(bytes, at) != 0) at += 2
            at += 2
        } else {
            while (bytes[at].toInt() != 0) at++
            at++
        }
        at++
        if (at + 8 > box.end) throw Malformed()
        val longitude = u32(bytes, at).toInt() / 65536.0
        val latitude = u32(bytes, at + 4).toInt() / 65536.0
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        return LocationDetails.Coordinates(latitude, longitude)
    }

    private fun metaChildren(bytes: ByteArray, meta: Box): List<Box> {
        val full = meta.payload + 12 <= meta.end && String(bytes, meta.payload + 8, 4, Charsets.ISO_8859_1) == "hdlr"
        return boxes(bytes, if (full) meta.payload + 4 else meta.payload, meta.end)
    }

    private fun data(bytes: ByteArray, item: Box): LocationDetails.Coordinates? {
        val data = boxes(bytes, item.payload, item.end).firstOrNull { it.type == "data" } ?: return null
        return parseIso6709(text(bytes, data.payload + 8, data.end))
    }

    private fun apple(bytes: ByteArray, meta: Box, found: MutableList<LocationDetails.Coordinates?>) {
        val children = metaChildren(bytes, meta)
        val keys = children.firstOrNull { it.type == "keys" } ?: return
        val ilst = children.firstOrNull { it.type == "ilst" } ?: return
        var at = keys.payload + 8
        var index = 0
        for (key in 1..u32(bytes, keys.payload + 4)) {
            val size = u32(bytes, at).toInt()
            if (size < 8 || at + size > keys.end) throw Malformed()
            if (text(bytes, at + 8, at + size) == APPLE_KEY) index = key.toInt()
            at += size
        }
        if (index == 0) return
        val item = boxes(bytes, ilst.payload, ilst.end).firstOrNull { u32(bytes, it.start + 4) == index.toLong() } ?: return
        found += data(bytes, item)
    }
}
