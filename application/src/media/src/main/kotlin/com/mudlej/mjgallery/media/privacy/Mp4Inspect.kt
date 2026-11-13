package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel

internal object Mp4Inspect {
    private val TOP_LEVEL = setOf("ftyp", "moov", "mdat", "free", "skip", "wide")
    private val BRANDS = setOf("isom", "iso2", "iso4", "iso5", "iso6", "mp41", "mp42", "avc1", "3gp4", "3gp5", "3gp6")
    private val CHILDREN = mapOf(
        "moov" to setOf("mvhd", "trak", "meta", "udta", "mvex"),
        "trak" to setOf("tkhd", "edts", "mdia", "tref"),
        "edts" to setOf("elst"),
        "mdia" to setOf("mdhd", "hdlr", "minf"),
        "minf" to setOf("vmhd", "smhd", "dinf", "stbl"),
        "dinf" to setOf("dref"),
        "stbl" to setOf(
            "stsd", "stts", "ctts", "stss", "stsc", "stsz", "stz2", "stco", "co64", "sdtp", "sgpd", "sbgp", "cslg", "stps",
        ),
        "mvex" to setOf("mehd", "trex"),
        "udta" to setOf("meta"),
    )
    private val TRACK_REFERENCES = setOf("hint", "cdsc", "font", "hind", "vdep", "vplx", "subt", "sync")
    private val SAMPLE_ENTRIES = mapOf(
        "vide" to setOf("avc1", "avc3", "hvc1", "hev1", "dvh1", "dvhe", "mp4v", "s263", "h263", "vp08", "vp09", "av01"),
        "soun" to setOf("mp4a", "samr", "sawb", "sawp", "Opus", "fLaC", "ac-3", "ec-3", "ac-4", "mha1", "mhm1", "alac"),
    )
    private val ALLOWED_KEYS = setOf("com.android.version", "com.android.capture.fps")
    private val TIMED = setOf("mvhd", "tkhd", "mdhd")
    private const val META_LIMIT = 1L shl 20

    fun inspect(file: FileChannel) {
        walk(file)
    }

    fun creationTimes(file: FileChannel): List<Long> = walk(file)

    private fun walk(file: FileChannel): List<Long> {
        val top = file.isoBoxes(0, file.size())
        val ftyp = top.firstOrNull()?.takeIf { it.type == "ftyp" } ?: throw StripRejected("Missing ftyp")
        top.forEach { if (it.type !in TOP_LEVEL) throw StripRejected("Unexpected top-level box ${it.type}") }
        val brand = head(file, ftyp, 4).fourCc()
        if (brand !in BRANDS) throw StripRejected("Unexpected brand '$brand'")
        val moov = top.singleOrNull { it.type == "moov" } ?: throw StripRejected("Expected exactly one moov")
        return mutableListOf<Long>().also { visit(file, moov, null, it) }
    }

    private fun visit(file: FileChannel, parent: IsoBox, handler: String?, times: MutableList<Long>) {
        val allowed = CHILDREN.getValue(parent.type)
        val children = file.isoBoxes(parent.payloadStart, parent.end)
        val trackHandler = if (parent.type == "mdia") trackHandler(file, children) else handler
        for (child in children) {
            if (child.type !in allowed) throw StripRejected("Unexpected box '${child.type}' in ${parent.type}")
            when (child.type) {
                in TIMED -> times += creationTime(file, child)
                "meta" -> checkMeta(file, child)
                "tref" -> checkTrackReferences(file, child)
                "dref" -> checkDataReferences(file, child)
                "stsd" -> checkSampleEntries(file, child, trackHandler)
                in CHILDREN -> visit(file, child, trackHandler, times)
            }
        }
    }

    private fun trackHandler(file: FileChannel, children: List<IsoBox>): String {
        val hdlr = children.singleOrNull { it.type == "hdlr" } ?: throw StripRejected("Expected one track handler")
        return handler(head(file, hdlr, 12)).also {
            if (it !in SAMPLE_ENTRIES) throw StripRejected("Unexpected handler '$it'")
        }
    }

    private fun creationTime(file: FileChannel, box: IsoBox): Long {
        val body = file.readFully(box.payloadStart, minOf(12L, box.end - box.payloadStart).toInt()).cursor()
        return when (body.u8()) {
            0 -> body.also { it.u24() }.u32()
            1 -> body.also { it.u24() }.u64()
            else -> throw StripRejected("Unsupported ${box.type} version")
        }
    }

    private fun checkSampleEntries(file: FileChannel, stsd: IsoBox, handler: String?) {
        val count = head(file, stsd, 8).also { it.skip(4) }.u32()
        val entries = file.isoBoxes(stsd.payloadStart + 8, stsd.end)
        if (entries.isEmpty() || entries.size.toLong() != count) throw StripRejected("Bad sample description count")
        val allowed = SAMPLE_ENTRIES[handler] ?: throw StripRejected("Sample description outside a track")
        entries.forEach { if (it.type !in allowed) throw StripRejected("Unexpected sample entry '${it.type}'") }
    }

    private fun checkDataReferences(file: FileChannel, dref: IsoBox) {
        val count = head(file, dref, 8).also { it.skip(4) }.u32()
        val entries = file.isoBoxes(dref.payloadStart + 8, dref.end)
        if (entries.size.toLong() != count) throw StripRejected("Bad data reference count")
        for (entry in entries) {
            val body = file.readFully(entry.payloadStart, (entry.end - entry.payloadStart).coerceAtMost(META_LIMIT).toInt())
            val flags = body.cursor().also { it.u8() }.u24()
            val strings = body.copyOfRange(4, body.size)
            val selfContained = flags and 1 != 0 && strings.all { it == 0.toByte() }
            if (entry.type !in setOf("url ", "urn ") || !selfContained) throw StripRejected("External data reference")
        }
    }

    private fun checkTrackReferences(file: FileChannel, tref: IsoBox) {
        for (reference in file.isoBoxes(tref.payloadStart, tref.end)) {
            val bad = reference.type !in TRACK_REFERENCES || (reference.end - reference.payloadStart) % 4 != 0L
            if (bad) throw StripRejected("Unexpected track reference '${reference.type}'")
        }
    }

    private fun checkMeta(file: FileChannel, box: IsoBox) {
        if (box.end - box.payloadStart > META_LIMIT) throw StripRejected("meta box too large")
        val payload = file.readFully(box.payloadStart, (box.end - box.payloadStart).toInt())
        val start = if (payload.size >= 4 && payload.cursor().u32() == 0L) 4 else 0
        val children = payload.isoBoxes(start, payload.size)
        val keys = children.filter { it.type == "keys" }
        if (keys.size > 1) throw StripRejected("Multiple keys boxes")
        val keyCount = keys.firstOrNull()?.let { checkKeys(payload, it) } ?: 0
        for (child in children) {
            when (child.type) {
                "hdlr" -> {
                    val handler = handler(payload.payloadCursor(child))
                    if (handler != "mdta") throw StripRejected("Unexpected meta handler '$handler'")
                }
                "ilst" -> checkItems(payload, child, keyCount)
                "keys" -> Unit
                else -> throw StripRejected("Unexpected meta child '${child.type}'")
            }
        }
    }

    private fun checkKeys(payload: ByteArray, box: IsoBox): Int {
        val body = payload.payloadCursor(box)
        body.skip(4)
        val count = body.u32()
        if (count > body.remaining) throw StripRejected("Bad keys count")
        repeat(count.toInt()) {
            val size = body.u32()
            if (size < 8 || size - 8 > body.remaining) throw StripRejected("Bad key size")
            if (body.fourCc() != "mdta") throw StripRejected("Unexpected key namespace")
            val name = String(body.take((size - 8).toInt()), Charsets.UTF_8)
            if (name !in ALLOWED_KEYS) throw StripRejected("Unexpected metadata key '$name'")
        }
        body.expectEnd()
        return count.toInt()
    }

    private fun checkItems(payload: ByteArray, ilst: IsoBox, keyCount: Int) {
        for (item in payload.isoChildren(ilst)) {
            val index = payload.cursor(item.start.toInt() + 4).u32()
            if (index !in 1L..keyCount) throw StripRejected("Unexpected metadata item")
            payload.isoChildren(item).forEach { if (it.type != "data") throw StripRejected("Unexpected item child ${it.type}") }
        }
    }

    private fun head(file: FileChannel, box: IsoBox, length: Int): ArrayCursor {
        if (box.end - box.payloadStart < length) throw StripRejected("Truncated ${box.type}")
        return file.readFully(box.payloadStart, length).cursor()
    }

    private fun handler(body: ArrayCursor): String {
        body.skip(8)
        return body.fourCc()
    }
}
