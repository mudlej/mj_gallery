package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel

internal object HeifDepth {
    fun deep(file: FileChannel): Boolean {
        val box = file.isoBoxes(0, file.size()).singleOrNull { it.type == "meta" } ?: return false
        if (box.size > META_LIMIT) throw StripRejected("Meta box too large")
        return deep(HeifMeta(file.readFully(box.start, box.size.toInt())))
    }

    fun deep(meta: HeifMeta): Boolean {
        val items = setOf(meta.primary) + meta.references.filter { it.type == "dimg" && it.from == meta.primary }.flatMap { it.to }
        val indices = meta.associations.flatMap { ipma ->
            ipma.entries.filter { (id, _) -> id in items }.flatMap { (_, raw) -> propertyIndices(raw, ipma.version, ipma.flags) }
        }.toSet()
        return indices.any { index -> meta.propertyBoxes.getOrNull(index - 1)?.let { deep(meta.bytes, it) } == true }
    }

    private fun deep(bytes: ByteArray, box: IsoBox): Boolean {
        val start = box.payloadStart.toInt()
        val length = (box.end - box.payloadStart).toInt()
        fun at(offset: Int): Int = if (offset < length) bytes[start + offset].toInt() and 0xff else 0
        return when (box.type) {
            "pixi" -> (0 until at(4)).any { at(5 + it) > 8 }
            "hvcC" -> (at(17) and 7) > 0 || (at(18) and 7) > 0
            "av1C" -> (at(2) and 0x40) != 0
            else -> false
        }
    }

    private const val META_LIMIT = 16L shl 20
}

internal fun propertyIndices(raw: ByteArray, version: Int, flags: Int): List<Int> {
    val cursor = raw.cursor()
    if (version == 1) cursor.u32() else cursor.u16()
    return List(cursor.u8()) { if (flags and 1 != 0) cursor.u16() and 0x7FFF else cursor.u8() and 0x7F }
}
