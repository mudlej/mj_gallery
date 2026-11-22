package com.mudlej.mjgallery.media.privacy

import java.io.File
import java.io.RandomAccessFile

internal object HeifFinish {
    fun clearFree(file: File) {
        RandomAccessFile(file, "rw").use { target ->
            val channel = target.channel
            for (box in channel.isoBoxes(0, channel.size())) {
                if (box.type != "free" && box.type != "skip") continue
                channel.position(box.payloadStart)
                channel.writeZeros(box.end - box.payloadStart)
            }
        }
    }

    fun tag(file: File, icc: ByteArray) {
        val output = File(file.parentFile, file.name + ".colr")
        try {
            RandomAccessFile(file, "r").use { source ->
                val channel = source.channel
                val boxes = channel.isoBoxes(0, channel.size())
                val metaBox = boxes.singleOrNull { it.type == "meta" } ?: throw StripRejected("Expected exactly one meta box")
                val meta = HeifMeta(channel.readFully(metaBox.start, metaBox.size.toInt()))
                val property = isoBox("colr", ByteWriter().ascii("prof").bytes(icc).toByteArray())
                val grown = rewrite(meta, property, 0, metaBox.end)
                val delta = grown.size - metaBox.size
                val shifted = rewrite(meta, property, delta, metaBox.end)
                if (shifted.size.toLong() != grown.size.toLong()) throw StripRejected("Meta size changed while shifting")
                RandomAccessFile(output, "rw").use { target ->
                    val out = target.channel
                    out.truncate(0)
                    for (box in boxes) {
                        if (box.type == "meta") out.writeFully(shifted) else channel.copyRange(out, box.start, box.size)
                    }
                    out.force(true)
                }
            }
            if (!output.renameTo(file)) throw StripRejected("Cannot replace ${file.name}")
        } finally {
            output.delete()
        }
    }

    private fun rewrite(meta: HeifMeta, property: ByteArray, delta: Long, metaEnd: Long): ByteArray {
        if (meta.children.none { it.type == "iprp" }) throw StripRejected("No item properties")
        val body = ByteWriter().bytes(meta.header)
        for (child in meta.children) {
            when (child.type) {
                "iprp" -> body.bytes(properties(meta, child, property))
                "iloc" -> body.bytes(locations(meta, child, delta, metaEnd))
                else -> body.bytes(meta.bytes.range(child))
            }
        }
        return isoBox("meta", body.toByteArray())
    }

    private fun properties(meta: HeifMeta, iprp: IsoBox, property: ByteArray): ByteArray {
        if (meta.associations.size != 1) throw StripRejected("Expected one ipma box")
        val bytes = meta.bytes
        val body = ByteWriter()
        val index = meta.properties.size + 1
        for (box in bytes.isoChildren(iprp)) {
            if (box.type == "ipco") {
                val ipco = ByteWriter()
                bytes.isoChildren(box).forEach { ipco.bytes(bytes.range(it)) }
                body.bytes(isoBox("ipco", ipco.bytes(property).toByteArray()))
            } else body.bytes(associations(meta, index))
        }
        return isoBox("iprp", body.toByteArray())
    }

    private fun associations(meta: HeifMeta, index: Int): ByteArray {
        val ipma = meta.associations.single()
        val wide = ipma.flags and 1 != 0
        if (index > if (wide) 0x7FFF else 0x7F) throw StripRejected("Too many properties")
        val tagged = setOf(meta.primary) + meta.references.filter { it.type == "dimg" && it.from == meta.primary }.flatMap { it.to }
        if (tagged.any { id -> ipma.entries.count { it.first == id } != 1 }) throw StripRejected("An image has no single association entry")
        val out = ByteWriter().u32(ipma.entries.size.toLong())
        for ((id, raw) in ipma.entries) {
            if (id !in tagged) {
                out.bytes(raw)
                continue
            }
            val idSize = if (ipma.version == 1) 4 else 2
            val count = raw[idSize].toInt() and 0xff
            if (count == 0xff) throw StripRejected("Too many associations")
            out.bytes(raw.copyOf(idSize)).u8(count + 1).bytes(raw.copyOfRange(idSize + 1, raw.size))
            if (wide) out.u16(index) else out.u8(index)
        }
        return isoFullBox("ipma", ipma.version, ipma.flags, out.toByteArray())
    }

    private fun locations(meta: HeifMeta, iloc: IsoBox, delta: Long, metaEnd: Long): ByteArray {
        val header = meta.locationsHeader
        val version = header[0].toInt()
        val offsetSize = (header[4].toInt() and 0xff) ushr 4
        val lengthSize = header[4].toInt() and 15
        val baseSize = (header[5].toInt() and 0xff) ushr 4
        val indexSize = if (version > 0) header[5].toInt() and 15 else 0
        val out = ByteWriter().bytes(header)
        if (version < 2) out.u16(meta.locations.size) else out.u32(meta.locations.size.toLong())
        for (location in meta.locations) {
            val entry = location.raw.cursor()
            out.bytes(entry.take(if (version < 2) 2 else 4))
            if (version > 0) out.u16(entry.u16())
            out.u16(entry.u16())
            val behind = location.method == 0 && location.extents.any { it.offset >= metaEnd }
            if (behind && location.extents.any { it.offset < metaEnd }) throw StripRejected("Item ${location.id} spans the meta box")
            val moves = behind && delta != 0L
            val base = entry.sized(baseSize)
            if (moves && baseSize == 0 && offsetSize == 0) throw StripRejected("No offset field to move")
            out.sized(if (moves && baseSize > 0) base + delta else base, baseSize)
            val extents = entry.u16()
            out.u16(extents)
            repeat(extents) {
                if (indexSize > 0) out.sized(entry.sized(indexSize), indexSize)
                val offset = entry.sized(offsetSize)
                out.sized(if (moves && baseSize == 0) offset + delta else offset, offsetSize)
                out.sized(entry.sized(lengthSize), lengthSize)
            }
            entry.expectEnd()
        }
        val box = isoBox("iloc", out.toByteArray())
        if (box.size.toLong() != iloc.size) throw StripRejected("iloc size changed")
        return box
    }

    private fun ByteWriter.sized(value: Long, size: Int) = when (size) {
        0 -> if (value == 0L) this else throw StripRejected("Offset needs a field")
        4 -> if (value in 0..0xffffffffL) u32(value) else throw StripRejected("Offset out of range")
        8 -> u64(value)
        else -> throw StripRejected("Unsupported field size $size")
    }
}
