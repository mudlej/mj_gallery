package com.mudlej.mjgallery.media.privacy

internal class HeifTestItem(
    val id: Int,
    val type: String,
    val data: ByteArray,
    val method: Int = 0,
    val sharesWith: Int? = null,
    val dataReference: Int = 0,
)

internal class HeifTestRef(val type: String, val from: Int, vararg val to: Int)

internal class HeifTestFile(val bytes: ByteArray, val dataAt: Map<Int, Long>, val items: List<HeifTestItem>) {
    fun item(id: Int) = items.single { it.id == id }
}

internal fun heifFile(
    items: List<HeifTestItem>,
    refs: List<HeifTestRef>,
    primary: Int,
    properties: List<String> = listOf("hvcC", "ispe"),
    associations: Map<Int, List<Int>> = emptyMap(),
    gap: ByteArray = ascii("SecretGap"),
    metaFree: Boolean = false,
    trailingBoxes: ByteArray = ByteArray(0),
    wide: Boolean = false,
    payloads: Map<String, ByteArray> = emptyMap(),
): HeifTestFile {
    val ftyp = isoBox("ftyp", concat(ascii("heic"), bin { u32(0) }, ascii("mif1"), ascii("heic")))
    fun layout(mdatPayload: Long): Pair<ByteArray, Map<Int, Long>> {
        val at = mutableMapOf<Int, Long>()
        var fileAt = mdatPayload
        var idatAt = 0L
        for (item in items.filter { it.sharesWith == null }) {
            if (item.method == 1) {
                at[item.id] = idatAt
                idatAt += item.data.size
            } else {
                at[item.id] = fileAt
                fileAt += item.data.size
            }
        }
        items.forEach { item -> item.sharesWith?.let { at[item.id] = at.getValue(it) } }
        return metaBox(items, refs, primary, properties, associations, metaFree, wide, at, payloads) to at
    }
    val mdatPayload = ftyp.size + layout(0).first.size + 8L
    val (meta, at) = layout(mdatPayload)
    val payload = concat(*items.filter { it.sharesWith == null && it.method != 1 }.map { it.data }.toTypedArray(), gap)
    return HeifTestFile(concat(ftyp, meta, isoBox("mdat", payload), trailingBoxes), at, items)
}

private fun metaBox(
    items: List<HeifTestItem>,
    refs: List<HeifTestRef>,
    primary: Int,
    properties: List<String>,
    associations: Map<Int, List<Int>>,
    metaFree: Boolean,
    wide: Boolean,
    at: Map<Int, Long>,
    payloads: Map<String, ByteArray>,
): ByteArray {
    fun ByteWriter.id(value: Int) = if (wide) u32(value.toLong()) else u16(value)
    val hdlr = isoFullBox("hdlr", 0, 0, concat(bin { u32(0) }, ascii("pict"), ByteArray(12), byteArrayOf(0)))
    val pitm = isoFullBox("pitm", 0, 0, bin { u16(primary) })
    val dinf = isoBox("dinf", isoFullBox("dref", 0, 0, concat(bin { u32(1) }, isoFullBox("url ", 0, 1, ByteArray(0)))))
    val iloc = isoFullBox("iloc", if (wide) 2 else 1, 0, bin {
        u8(0x44); u8(0)
        if (wide) u32(items.size.toLong()) else u16(items.size)
        for (item in items) {
            id(item.id); u16(item.method); u16(item.dataReference); u16(1)
            u32(at.getValue(item.id)); u32(item.data.size.toLong())
        }
    })
    val iinf = isoFullBox("iinf", if (wide) 1 else 0, 0, bin {
        if (wide) u32(items.size.toLong()) else u16(items.size)
        for (item in items) {
            bytes(isoFullBox("infe", if (wide) 3 else 2, 0, bin {
                id(item.id); u16(0); ascii(item.type); u8(0)
                if (item.type == "mime") { ascii("application/rdf+xml"); u8(0) }
            }))
        }
    })
    val iref = if (refs.isEmpty()) ByteArray(0) else isoFullBox("iref", if (wide) 1 else 0, 0, concat(*refs.map { ref ->
        isoBox(ref.type, bin { id(ref.from); u16(ref.to.size); ref.to.forEach { id(it) } })
    }.toTypedArray()))
    val ipco = isoBox("ipco", concat(*properties.map { isoBox(it, payloads[it] ?: ascii("prop")) }.toTypedArray()))
    val ipma = isoFullBox("ipma", if (wide) 1 else 0, if (wide) 1 else 0, bin {
        u32(associations.size.toLong())
        for ((itemId, indices) in associations) {
            id(itemId); u8(indices.size)
            indices.forEach { if (wide) u16(it or 0x8000) else u8(it or 0x80) }
        }
    })
    val idatData = items.filter { it.method == 1 && it.sharesWith == null }.map { it.data }
    val idat = if (idatData.isEmpty()) ByteArray(0) else isoBox("idat", concat(*idatData.toTypedArray()))
    val free = if (metaFree) isoBox("free", ascii("SecretFreeInMeta")) else ByteArray(0)
    return isoFullBox("meta", 0, 0, concat(hdlr, dinf, pitm, iloc, iinf, free, iref, isoBox("iprp", concat(ipco, ipma)), idat))
}

internal fun parsedHeifMeta(bytes: ByteArray): HeifMeta = withFile(bytes) { file ->
    val meta = file.isoBoxes(0, file.size()).single { it.type == "meta" }
    HeifMeta(file.readFully(meta.start, meta.size.toInt()))
}

internal fun topLevel(bytes: ByteArray): List<IsoBox> = withFile(bytes) { it.isoBoxes(0, it.size()) }
