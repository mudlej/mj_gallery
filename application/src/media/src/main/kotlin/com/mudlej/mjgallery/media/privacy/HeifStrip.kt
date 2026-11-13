package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel

internal object HeifStrip : ContainerStrip {
    private const val META_LIMIT = 16L shl 20
    private const val MIN_FREE = 8L
    private val TOP_LEVEL = setOf("ftyp", "meta", "mdat", "free", "skip")
    private val REMOVED_TYPES = setOf("Exif", "mime", "uri ")
    private val ITEM_TYPES = setOf("hvc1", "hvt1", "av01", "avc1", "vvc1", "grid", "iden", "iovl", "tmap", "unci")
    private val PROPERTIES = setOf(
        "hvcC", "av1C", "avcC", "vvcC", "lhvC", "ispe", "colr", "pixi", "irot", "imir", "clap", "auxC", "rloc", "lsel",
        "a1op", "a1lx", "clli", "mdcv", "cclv", "amve", "pasp", "iscl", "ccst", "tols", "oinf", "uncC", "cmpd",
    )
    private val INPUT_REFERENCES = setOf("dimg", "base")

    private class Layout(val boxes: List<IsoBox>, val meta: IsoBox, val parsed: HeifMeta)

    override fun strip(source: FileChannel, output: FileChannel) {
        val layout = layout(source)
        val meta = layout.parsed
        val removed = removedItems(meta)
        if (meta.primary in removed) throw StripRejected("Primary item would be removed")
        if (meta.groupEntities.any { it in removed }) throw StripRejected("Entity group uses a removed item")
        val brokenInput = meta.references.any {
            it.type in INPUT_REFERENCES && it.from !in removed && it.to.any(removed::contains)
        }
        if (brokenInput) throw StripRejected("Kept derived item uses a removed input")
        val kept = meta.locations.filter { it.id !in removed }
        for (method in 0..1) {
            val keptExtents = kept.filter { it.method == method }.flatMap { it.extents }
            val clash = meta.locations.filter { it.id in removed && it.method == method }.flatMap { it.extents }
                .any { gone -> keptExtents.any(gone::overlaps) }
            if (clash) throw StripRejected("Removed data overlaps a kept item")
        }
        val rewritten = rewriteMeta(meta, removed, kept)
        val delta = layout.meta.size - rewritten.size
        if (delta < 0 || delta in 1 until MIN_FREE) throw StripRejected("Cannot pad meta by $delta bytes")
        val fileExtents = kept.filter { it.method == 0 }.flatMap { it.extents }.sortedBy { it.offset }
        output.position(0)
        for (box in layout.boxes) {
            when (box.type) {
                "ftyp" -> source.copyRange(output, box.start, box.size)
                "meta" -> {
                    output.writeFully(rewritten)
                    if (delta > 0) {
                        output.writeFully(ByteWriter().u32(delta).ascii("free").toByteArray())
                        output.writeZeros(delta - MIN_FREE)
                    }
                }
                "mdat" -> {
                    source.copyRange(output, box.start, box.headerSize.toLong())
                    writeExtents(source, output, box.payloadStart, box.end, fileExtents)
                }
                else -> {
                    source.copyRange(output, box.start, box.headerSize.toLong())
                    output.writeZeros(box.size - box.headerSize)
                }
            }
        }
        if (output.position() != source.size()) throw StripRejected("Output size changed")
        output.finishOutput()
    }

    override fun inspect(file: FileChannel) {
        val layout = layout(file)
        val meta = layout.parsed
        if (removedItems(meta).isNotEmpty()) throw StripRejected("Metadata or thumbnail items remain")
        if (meta.children.any { it.type == "free" }) throw StripRejected("Unexpected free box in meta")
        val fileExtents = meta.locations.filter { it.method == 0 }.flatMap { it.extents }.sortedBy { it.offset }
        for (box in layout.boxes) {
            when (box.type) {
                "mdat" -> forEachGap(box.payloadStart, box.end, fileExtents) { from, to -> file.requireZeros(from, to) }
                "free", "skip" -> file.requireZeros(box.payloadStart, box.end)
            }
        }
        val idat = meta.idat ?: return
        val idatExtents = meta.locations.filter { it.method == 1 }.flatMap { it.extents }.sortedBy { it.offset }
        forEachGap(0, idat.size.toLong(), idatExtents) { from, to ->
            if ((from.toInt() until to.toInt()).any { idat[it] != 0.toByte() }) throw StripRejected("Unexpected idat data")
        }
    }

    private fun layout(file: FileChannel): Layout {
        val boxes = file.isoBoxes(0, file.size())
        if (boxes.firstOrNull()?.type != "ftyp") throw StripRejected("Missing ftyp")
        boxes.firstOrNull { it.type !in TOP_LEVEL }?.let { throw StripRejected("Unexpected top-level box ${it.type}") }
        val meta = boxes.singleOrNull { it.type == "meta" } ?: throw StripRejected("Expected exactly one meta box")
        if (meta.size > META_LIMIT) throw StripRejected("Meta box too large")
        val parsed = HeifMeta(file.readFully(meta.start, meta.size.toInt()))
        validate(parsed, boxes.filter { it.type == "mdat" })
        return Layout(boxes, meta, parsed)
    }

    private fun validate(meta: HeifMeta, mdats: List<IsoBox>) {
        val ids = meta.items.map { it.id }.toSet()
        if (ids.size != meta.items.size) throw StripRejected("Duplicate item")
        meta.items.forEach {
            if (it.type !in ITEM_TYPES && it.type !in REMOVED_TYPES) throw StripRejected("Unsupported item type ${it.type}")
        }
        meta.properties.forEach { if (it !in PROPERTIES) throw StripRejected("Unsupported property $it") }
        if (meta.primary !in ids) throw StripRejected("Missing primary item")
        val located = meta.locations.map { it.id }
        if (located.toSet().size != located.size || located.any { it !in ids }) throw StripRejected("Bad iloc items")
        if (meta.references.any { it.from !in ids || it.to.any { id -> id !in ids } }) throw StripRejected("Bad iref items")
        if (meta.groupEntities.any { it !in ids }) throw StripRejected("Bad entity group")
        meta.associations.flatMap { it.entries }.forEach { (id, _) ->
            if (id !in ids && id !in meta.groupIds) throw StripRejected("Bad ipma item $id")
        }
        for (location in meta.locations) {
            if (location.dataReference != 0) throw StripRejected("External data for item ${location.id}")
            when (location.method) {
                0 -> location.extents.forEach { extent ->
                    if (mdats.none { extent.offset >= it.payloadStart && extent.end <= it.end }) {
                        throw StripRejected("Extent outside mdat for item ${location.id}")
                    }
                }
                1 -> {
                    val size = meta.idat?.size ?: throw StripRejected("Missing idat")
                    if (location.extents.any { it.end > size }) throw StripRejected("Extent outside idat")
                }
                else -> throw StripRejected("Construction method ${location.method} for item ${location.id}")
            }
        }
    }

    private fun removedItems(meta: HeifMeta): Set<Long> {
        val removed = meta.items.filter { it.type in REMOVED_TYPES }.map { it.id }.toMutableSet()
        meta.references.filter { it.type == "thmb" }.forEach { removed += it.from }
        do {
            var changed = false
            for (item in meta.items) {
                if (item.id in removed || item.id == meta.primary) continue
                val users = meta.references.filter { it.type in INPUT_REFERENCES && item.id in it.to }
                val targets = meta.references.filter { it.type !in INPUT_REFERENCES && it.from == item.id }
                val unusedInput = users.isNotEmpty() && users.all { it.from in removed }
                val detached = targets.isNotEmpty() && targets.all { it.to.all(removed::contains) }
                if (unusedInput || detached) {
                    removed += item.id
                    changed = true
                }
            }
        } while (changed)
        return removed
    }

    private fun rewriteMeta(meta: HeifMeta, removed: Set<Long>, kept: List<HeifLocation>): ByteArray {
        val body = ByteWriter().bytes(meta.header)
        for (child in meta.children) {
            when (child.type) {
                "free" -> Unit
                "iinf" -> body.bytes(items(meta, removed))
                "iloc" -> body.bytes(locations(meta, kept))
                "iref" -> references(meta, removed)?.let(body::bytes)
                "iprp" -> body.bytes(properties(meta, child, removed))
                "idat" -> body.bytes(isoBox("idat", idat(meta, kept)))
                else -> body.bytes(meta.bytes.range(child))
            }
        }
        return isoBox("meta", body.toByteArray())
    }

    private fun items(meta: HeifMeta, removed: Set<Long>): ByteArray {
        val kept = meta.items.filter { it.id !in removed }
        val body = ByteWriter().bytes(meta.itemsHeader)
        if (meta.itemsHeader[0] == 0.toByte()) body.u16(kept.size) else body.u32(kept.size.toLong())
        kept.forEach { body.bytes(it.raw) }
        return isoBox("iinf", body.toByteArray())
    }

    private fun locations(meta: HeifMeta, kept: List<HeifLocation>): ByteArray {
        val body = ByteWriter().bytes(meta.locationsHeader)
        if (meta.locationsHeader[0] < 2) body.u16(kept.size) else body.u32(kept.size.toLong())
        kept.forEach { body.bytes(it.raw) }
        return isoBox("iloc", body.toByteArray())
    }

    private fun references(meta: HeifMeta, removed: Set<Long>): ByteArray? {
        val wide = meta.referencesHeader[0] == 1.toByte()
        val kept = meta.references.filter { it.from !in removed }
            .map { HeifReference(it.type, it.from, it.to.filter { id -> id !in removed }) }
            .filter { it.to.isNotEmpty() }
        if (kept.isEmpty()) return null
        val body = ByteWriter().bytes(meta.referencesHeader)
        for (reference in kept) {
            val entry = ByteWriter().id(reference.from, wide).u16(reference.to.size)
            reference.to.forEach { entry.id(it, wide) }
            body.bytes(isoBox(reference.type, entry.toByteArray()))
        }
        return isoBox("iref", body.toByteArray())
    }

    private fun properties(meta: HeifMeta, iprp: IsoBox, removed: Set<Long>): ByteArray {
        val body = ByteWriter()
        var index = 0
        for (box in meta.bytes.isoChildren(iprp)) {
            if (box.type == "ipco") {
                body.bytes(meta.bytes.range(box))
            } else {
                val associations = meta.associations[index++]
                val entries = associations.entries.filter { it.first !in removed }
                val ipma = ByteWriter().u8(associations.version).u24(associations.flags).u32(entries.size.toLong())
                entries.forEach { ipma.bytes(it.second) }
                body.bytes(isoBox("ipma", ipma.toByteArray()))
            }
        }
        return isoBox("iprp", body.toByteArray())
    }

    private fun idat(meta: HeifMeta, kept: List<HeifLocation>): ByteArray {
        val source = meta.idat ?: return ByteArray(0)
        val result = ByteArray(source.size)
        kept.filter { it.method == 1 }.flatMap { it.extents }.forEach {
            System.arraycopy(source, it.offset.toInt(), result, it.offset.toInt(), it.length.toInt())
        }
        return result
    }

    private fun writeExtents(source: FileChannel, output: FileChannel, from: Long, to: Long, extents: List<HeifExtent>) {
        var at = from
        for (extent in extents) {
            if (extent.offset < from || extent.end > to) continue
            if (extent.offset > at) {
                output.writeZeros(extent.offset - at)
                at = extent.offset
            }
            if (extent.end > at) {
                source.copyRange(output, at, extent.end - at)
                at = extent.end
            }
        }
        output.writeZeros(to - at)
    }

    private inline fun forEachGap(from: Long, to: Long, extents: List<HeifExtent>, gap: (Long, Long) -> Unit) {
        var at = from
        for (extent in extents) {
            if (extent.offset < from || extent.end > to) continue
            if (extent.offset > at) gap(at, extent.offset)
            at = maxOf(at, extent.end)
        }
        if (to > at) gap(at, to)
    }

    private fun ByteWriter.id(value: Long, wide: Boolean) = if (wide) u32(value) else u16(value.toInt())
}
