package com.mudlej.mjgallery.media.privacy

internal class HeifExtent(val offset: Long, val length: Long) {
    val end: Long get() = offset + length

    fun overlaps(other: HeifExtent): Boolean = offset < other.end && other.offset < end
}

internal class HeifItem(val id: Long, val type: String, val raw: ByteArray)

internal class HeifLocation(
    val id: Long,
    val method: Int,
    val dataReference: Int,
    val extents: List<HeifExtent>,
    val raw: ByteArray,
)

internal class HeifReference(val type: String, val from: Long, val to: List<Long>)

internal class HeifAssociations(val version: Int, val flags: Int, val entries: List<Pair<Long, ByteArray>>)

internal class HeifMeta(val bytes: ByteArray) {
    val header: ByteArray
    val children: List<IsoBox>
    var primary = -1L
        private set
    var itemsHeader = ByteArray(0)
        private set
    var items: List<HeifItem> = emptyList()
        private set
    var locationsHeader = ByteArray(0)
        private set
    var locations: List<HeifLocation> = emptyList()
        private set
    var referencesHeader = ByteArray(0)
        private set
    var references: List<HeifReference> = emptyList()
        private set
    var properties: List<String> = emptyList()
        private set
    var propertyBoxes: List<IsoBox> = emptyList()
        private set
    var associations: List<HeifAssociations> = emptyList()
        private set
    var idat: ByteArray? = null
        private set
    val groupIds = mutableSetOf<Long>()
    val groupEntities = mutableSetOf<Long>()

    init {
        val top = bytes.isoBoxes(0, bytes.size)
        if (top.size != 1 || top[0].type != "meta") throw StripRejected("Bad meta box")
        val cursor = bytes.payloadCursor(top[0])
        header = cursor.take(4)
        if (header[0] != 0.toByte()) throw StripRejected("Unsupported meta version")
        children = bytes.isoBoxes(cursor.at, bytes.size)
        val seen = mutableSetOf<String>()
        var handler: String? = null
        for (child in children) {
            if (child.type != "free" && !seen.add(child.type)) throw StripRejected("Duplicate meta child ${child.type}")
            val body = bytes.payloadCursor(child)
            when (child.type) {
                "hdlr" -> {
                    body.skip(8)
                    handler = body.fourCc()
                }
                "pitm" -> parsePrimary(body)
                "iinf" -> parseItems(body)
                "iloc" -> parseLocations(body)
                "iref" -> parseReferences(body)
                "iprp" -> parseProperties(child)
                "idat" -> idat = body.take(body.remaining)
                "dinf" -> checkDataInformation(child)
                "grpl" -> parseGroups(child)
                "free" -> Unit
                else -> throw StripRejected("Unexpected meta child ${child.type}")
            }
        }
        if (handler != "pict") throw StripRejected("Not an image handler")
        if (!seen.containsAll(listOf("pitm", "iinf", "iloc"))) throw StripRejected("Incomplete meta box")
    }

    private fun parsePrimary(body: ArrayCursor) {
        val version = body.u8()
        body.u24()
        primary = when (version) {
            0 -> body.u16().toLong()
            1 -> body.u32()
            else -> throw StripRejected("Unsupported pitm version")
        }
        body.expectEnd()
    }

    private fun parseItems(body: ArrayCursor) {
        itemsHeader = body.take(4)
        val count = if (itemsHeader[0] == 0.toByte()) body.u16().toLong() else body.u32()
        val boxes = bytes.isoBoxes(body.at, body.end)
        if (boxes.size.toLong() != count) throw StripRejected("Item count mismatch")
        items = boxes.map { box ->
            if (box.type != "infe") throw StripRejected("Unexpected iinf child ${box.type}")
            val entry = bytes.payloadCursor(box)
            val version = entry.u8()
            entry.u24()
            val id = when (version) {
                2 -> entry.u16().toLong()
                3 -> entry.u32()
                else -> throw StripRejected("Unsupported infe version $version")
            }
            if (entry.u16() != 0) throw StripRejected("Protected item $id")
            HeifItem(id, entry.fourCc(), bytes.range(box))
        }
    }

    private fun parseLocations(body: ArrayCursor) {
        val start = body.at
        val version = body.u8()
        body.u24()
        if (version > 2) throw StripRejected("Unsupported iloc version $version")
        val sizes = body.u8()
        val baseSizes = body.u8()
        locationsHeader = bytes.copyOfRange(start, body.at)
        val offsetSize = sizes ushr 4
        val lengthSize = sizes and 15
        val baseSize = baseSizes ushr 4
        val indexSize = if (version > 0) baseSizes and 15 else 0
        val count = if (version < 2) body.u16().toLong() else body.u32()
        if (count > body.remaining) throw StripRejected("Location count too large")
        locations = List(count.toInt()) {
            val entryStart = body.at
            val id = if (version < 2) body.u16().toLong() else body.u32()
            val method = if (version > 0) body.u16() and 0xF else 0
            val dataReference = body.u16()
            val base = body.sized(baseSize)
            val extents = List(body.u16()) {
                if (indexSize > 0) body.sized(indexSize)
                val offset = body.sized(offsetSize)
                val length = body.sized(lengthSize)
                if (length == 0L) throw StripRejected("Unbounded extent for item $id")
                if (base > Long.MAX_VALUE - offset - length) throw StripRejected("Extent overflow for item $id")
                HeifExtent(base + offset, length)
            }
            HeifLocation(id, method, dataReference, extents, bytes.copyOfRange(entryStart, body.at))
        }
        body.expectEnd()
    }

    private fun parseReferences(body: ArrayCursor) {
        referencesHeader = body.take(4)
        val wide = when (referencesHeader[0].toInt()) {
            0 -> false
            1 -> true
            else -> throw StripRejected("Unsupported iref version")
        }
        references = bytes.isoBoxes(body.at, body.end).map { box ->
            val reference = bytes.payloadCursor(box)
            val from = reference.id(wide)
            val to = List(reference.u16()) { reference.id(wide) }
            reference.expectEnd()
            HeifReference(box.type, from, to)
        }
    }

    private fun parseProperties(iprp: IsoBox) {
        val boxes = bytes.isoChildren(iprp)
        val containers = boxes.filter { it.type == "ipco" }
        if (containers.size != 1 || boxes.any { it.type != "ipco" && it.type != "ipma" }) {
            throw StripRejected("Unexpected iprp layout")
        }
        propertyBoxes = bytes.isoChildren(containers[0])
        properties = propertyBoxes.map { it.type }
        associations = boxes.filter { it.type == "ipma" }.map(::parseAssociations)
    }

    private fun parseAssociations(box: IsoBox): HeifAssociations {
        val body = bytes.payloadCursor(box)
        val version = body.u8()
        val flags = body.u24()
        if (version > 1) throw StripRejected("Unsupported ipma version")
        val count = body.u32()
        if (count > body.remaining) throw StripRejected("Association count too large")
        val entries = List(count.toInt()) {
            val entryStart = body.at
            val id = body.id(version == 1)
            repeat(body.u8()) {
                val index = if (flags and 1 != 0) body.u16() and 0x7FFF else body.u8() and 0x7F
                if (index > properties.size) throw StripRejected("Missing property $index")
            }
            id to bytes.copyOfRange(entryStart, body.at)
        }
        body.expectEnd()
        return HeifAssociations(version, flags, entries)
    }

    private fun checkDataInformation(dinf: IsoBox) {
        val boxes = bytes.isoChildren(dinf)
        if (boxes.size != 1 || boxes[0].type != "dref") throw StripRejected("Unexpected dinf layout")
        val body = bytes.payloadCursor(boxes[0])
        val version = body.u8()
        body.u24()
        val count = body.u32()
        val entries = bytes.isoBoxes(body.at, body.end)
        if (version != 0 || entries.size.toLong() != count) throw StripRejected("Unexpected dref layout")
        for (entry in entries) {
            val flags = bytes.payloadCursor(entry).also { it.u8() }.u24()
            if (entry.type != "url " || entry.size != 12L || flags and 1 == 0) throw StripRejected("External data reference")
        }
    }

    private fun parseGroups(grpl: IsoBox) {
        for (box in bytes.isoChildren(grpl)) {
            val body = bytes.payloadCursor(box)
            body.skip(4)
            groupIds += body.u32()
            val count = body.u32()
            if (count * 4 > body.remaining) throw StripRejected("Bad entity group")
            repeat(count.toInt()) { groupEntities += body.u32() }
        }
    }

    private fun ArrayCursor.id(wide: Boolean): Long = if (wide) u32() else u16().toLong()
}
