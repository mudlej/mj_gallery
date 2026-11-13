package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class Mp4InspectTest {
    private val mdat = isoBox("mdat", ascii("samples"))
    private val mvhd = isoFullBox("mvhd", 0, 0, concat(bin { u32(1234); u32(1234); u32(1000); u32(0) }, ByteArray(80)))
    private val tkhd = isoFullBox("tkhd", 0, 3, concat(bin { u32(2345); u32(2345); u32(1) }, ByteArray(68)))
    private val mdhd = isoFullBox("mdhd", 1, 0, bin { u64(5678); u64(5678); u32(1000); u64(0); u16(0); u16(0) })
    private val edts = isoBox("edts", isoFullBox("elst", 0, 0, bin { u32(1); u32(1000); u32(0); u32(0x00010000) }))
    private val url = isoFullBox("url ", 0, 1, ByteArray(0))

    private fun ftyp(brand: String = "mp42") = isoBox("ftyp", concat(ascii(brand), bin { u32(0) }, ascii("isom"), ascii(brand)))

    private fun hdlr(type: String) = isoFullBox("hdlr", 0, 0, concat(bin { u32(0) }, ascii(type), ByteArray(12), ascii("Handler\u0000")))

    private fun full(type: String, vararg payload: ByteArray) = isoFullBox(type, 0, 0, concat(*payload))

    private fun dinf(vararg entries: ByteArray) = isoBox("dinf", full("dref", bin { u32(entries.size.toLong()) }, *entries))

    private fun stsd(vararg entries: String) =
        full("stsd", bin { u32(entries.size.toLong()) }, *entries.map { isoBox(it, ByteArray(16)) }.toTypedArray())

    private fun stbl(entry: String, vararg extra: ByteArray): ByteArray {
        val tables = listOf("stts", "stss", "ctts", "stsc", "stsz", "stco", "sdtp").map { full(it, bin { u32(0) }) }
        return isoBox("stbl", concat(stsd(entry), *tables.toTypedArray(), *extra))
    }

    private fun track(
        handler: String = "vide",
        entry: String = if (handler == "soun") "mp4a" else "avc1",
        minfExtra: ByteArray = ByteArray(0),
        trakExtra: ByteArray = ByteArray(0),
        dataReference: ByteArray = url,
    ): ByteArray {
        val header = if (handler == "soun") full("smhd", ByteArray(4)) else isoFullBox("vmhd", 0, 1, ByteArray(8))
        val minf = isoBox("minf", concat(header, dinf(dataReference), stbl(entry), minfExtra))
        return isoBox("trak", concat(tkhd, edts, isoBox("mdia", concat(mdhd, hdlr(handler), minf)), trakExtra))
    }

    private fun keys(vararg names: String) = full("keys", bin {
        u32(names.size.toLong())
        names.forEach { u32(8L + it.length); ascii("mdta"); ascii(it) }
    })

    private fun item(index: Int, value: String) =
        isoBox(String(bin { u32(index.toLong()) }, Charsets.ISO_8859_1), isoBox("data", concat(bin { u32(1); u32(0) }, ascii(value))))

    private fun meta(vararg children: ByteArray, fullBox: Boolean = false): ByteArray {
        val body = concat(hdlr("mdta"), *children)
        return if (fullBox) isoFullBox("meta", 0, 0, body) else isoBox("meta", body)
    }

    private val androidMeta =
        meta(keys("com.android.version", "com.android.capture.fps"), isoBox("ilst", concat(item(1, "14"), item(2, "240"))))

    private fun file(vararg moovChildren: ByteArray, top: ByteArray = ByteArray(0), brand: String = "mp42") =
        concat(ftyp(brand), mdat, isoBox("moov", concat(mvhd, *moovChildren)), top)

    @Test
    fun `a clean MediaMuxer layout passes and exposes creation times`() {
        val clean = file(track(), track("soun"), androidMeta)
        inspect(clean)
        assertEquals(listOf(1234L, 2345L, 5678L, 2345L, 5678L), withFile(clean) { Mp4Inspect.creationTimes(it) })
        inspect(file(track(), meta(keys("com.android.version"), isoBox("ilst", item(1, "14")), fullBox = true)))
        inspect(file(track(), isoBox("udta", androidMeta), top = isoBox("free", ByteArray(4))))
        inspect(file(track(trakExtra = isoBox("tref", isoBox("sync", bin { u32(2) }))), track("soun")))
        inspect(file(track(), isoBox("mvex", concat(full("mehd", bin { u32(0) }), full("trex", ByteArray(20))))))
        inspect(file(track(dataReference = isoFullBox("urn ", 0, 1, byteArrayOf(0, 0)))))
    }

    @Test
    fun `3GP output with the same structure passes`() {
        for (brand in listOf("3gp4", "3gp5", "3gp6")) inspect(file(track(entry = "s263"), track("soun", entry = "samr"), brand = brand))
        assertMp4Rejected(file(track(), brand = "qt  "))
        assertMp4Rejected(file(track(), brand = "heic"))
    }

    @Test
    fun `unknown boxes are rejected at every level`() {
        assertMp4Rejected(file(track(), isoBox("smta", ByteArray(8))))
        assertMp4Rejected(file(track(trakExtra = isoBox("load", ByteArray(16)))))
        assertMp4Rejected(file(track(trakExtra = isoBox("udta", meta()))))
        assertMp4Rejected(file(track(), isoBox("udta", isoBox("titl", ascii("Secret")))))
        assertMp4Rejected(file(track(), isoBox("udta", isoBox("©xyz", ascii("+37.0000-122.0000/")))))
        assertMp4Rejected(file(track(), isoBox("udta", isoBox("loci", ByteArray(12)))))
        assertMp4Rejected(file(track(), isoBox("uuid", ByteArray(32))))
        assertMp4Rejected(file(track(), isoBox("XMP_", ascii("<x:xmpmeta/>"))))
        assertMp4Rejected(file(track(minfExtra = hdlr("alis"))))
        assertMp4Rejected(file(track(minfExtra = isoBox("xyz ", ByteArray(4)))))
        assertMp4Rejected(file(track(minfExtra = stbl("avc1", isoBox("abcd", ByteArray(4))))))
        assertMp4Rejected(file(track(trakExtra = isoBox("tref", isoBox("chap", bin { u32(2) })))))
    }

    @Test
    fun `text tracks, foreign sample entries and external data are rejected`() {
        assertMp4Rejected(file(track(), track("meta", entry = "mett")))
        assertMp4Rejected(file(track("text", entry = "tx3g")))
        assertMp4Rejected(file(track("soun", entry = "tx3g")))
        assertMp4Rejected(file(track("soun", entry = "avc1")))
        assertMp4Rejected(file(track(entry = "mp4a")))
        assertMp4Rejected(file(track(dataReference = isoFullBox("url ", 0, 1, ascii("http://x\u0000")))))
        assertMp4Rejected(file(track(dataReference = isoFullBox("url ", 0, 0, ByteArray(0)))))
        assertMp4Rejected(file(track(dataReference = isoFullBox("urn ", 0, 1, ascii("SecretName\u0000\u0000")))))
    }

    @Test
    fun `metadata keys outside the allowlist are rejected`() {
        for (key in listOf("com.android.manufacturer", "com.android.model", "com.apple.quicktime.location.ISO6709")) {
            assertMp4Rejected(file(track(), meta(keys(key), isoBox("ilst", item(1, "Secret")))))
        }
        assertMp4Rejected(file(track(), meta(keys("com.android.version"), isoBox("ilst", item(2, "14")))))
        assertMp4Rejected(file(track(), meta(isoBox("ilst", isoBox("©day", ByteArray(8))))))
        assertMp4Rejected(file(track(), meta(isoBox("xml ", ascii("<xmp/>")))))
        assertMp4Rejected(file(track(), meta(isoBox("free", ByteArray(4)))))
        assertMp4Rejected(file(track(), isoBox("meta", concat(hdlr("mdir"), isoBox("ilst", ByteArray(0))))))
    }

    @Test
    fun `unexpected top-level layout and truncation are rejected`() {
        assertMp4Rejected(file(track(), top = isoBox("junk", ByteArray(0))))
        assertMp4Rejected(file(track(), top = isoBox("moov", ByteArray(0))))
        assertMp4Rejected(file(track(), top = byteArrayOf(0, 0)))
        assertMp4Rejected(concat(ftyp(), mdat))
        assertMp4Rejected(concat(mdat, ftyp(), isoBox("moov", mvhd)))
        val whole = file(track())
        assertMp4Rejected(whole.copyOf(whole.size - 3))
    }

    private fun inspect(bytes: ByteArray) = withFile(bytes) { Mp4Inspect.inspect(it) }

    private fun assertMp4Rejected(bytes: ByteArray) = assertRejected { inspect(bytes) }
}
