package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel

internal object HeifAlpha {
    private val ALPHA_URNS = listOf("urn:mpeg:mpegB:cicp:systems:auxiliary:alpha", "urn:mpeg:hevc:2015:auxid:1")

    fun declared(file: FileChannel): Boolean {
        val boxes = file.isoBoxes(0, file.size())
        val box = boxes.singleOrNull { it.type == "meta" } ?: return false
        if (box.size > META_LIMIT) throw StripRejected("Meta box too large")
        return declared(HeifMeta(file.readFully(box.start, box.size.toInt())))
    }

    fun declared(meta: HeifMeta): Boolean {
        val auxiliaries = meta.references.filter { it.type == "auxl" && meta.primary in it.to }.map { it.from }.toSet()
        if (auxiliaries.isEmpty()) return false
        val alpha = meta.propertyBoxes.mapIndexedNotNull { index, box ->
            if (box.type != "auxC" || box.end - box.payloadStart < 4) return@mapIndexedNotNull null
            val text = String(meta.bytes, box.payloadStart.toInt() + 4, (box.end - box.payloadStart - 4).toInt(), Charsets.ISO_8859_1)
            (index + 1).takeIf { ALPHA_URNS.any { urn -> text.startsWith(urn) } }
        }.toSet()
        if (alpha.isEmpty()) return false
        return meta.associations.any { ipma ->
            ipma.entries.any { (id, raw) -> id in auxiliaries && propertyIndices(raw, ipma.version, ipma.flags).any { it in alpha } }
        }
    }

    private const val META_LIMIT = 16L shl 20
}
