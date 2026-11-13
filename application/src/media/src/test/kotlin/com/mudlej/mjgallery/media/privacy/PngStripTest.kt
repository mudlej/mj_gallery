package com.mudlej.mjgallery.media.privacy

import java.util.zip.CRC32
import org.junit.jupiter.api.Test

class PngStripTest {
    private val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val ihdr = chunk("IHDR", bin { u32(1); u32(1); u8(8); u8(2); u8(0); u8(0); u8(0) })
    private val iccp = chunk("iCCP", ascii("icc\u0000\u0000compressed-profile"))
    private val srgb = chunk("sRGB", byteArrayOf(0))
    private val phys = chunk("pHYs", bin { u32(2835); u32(2835); u8(1) })
    private val idatOne = chunk("IDAT", ascii("pixels-one"))
    private val idatTwo = chunk("IDAT", ascii("pixels-two"))
    private val iend = chunk("IEND", ByteArray(0))
    private val text = chunk("tEXt", ascii("Comment\u0000SecretText"))
    private val ztxt = chunk("zTXt", ascii("Author\u0000\u0000SecretZ"))
    private val itxt = chunk("iTXt", ascii("XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000SecretXmp"))
    private val time = chunk("tIME", bin { u16(2024); u8(5); u8(6); u8(7); u8(8); u8(9) })
    private val exif = chunk("eXIf", privateExif(6))
    private val unknown = chunk("prVt", ascii("SecretPrivate"))

    private fun original() = concat(
        signature, ihdr, text, iccp, srgb, ztxt, exif, time, phys, unknown, itxt, idatOne, idatTwo, text, iend,
        ascii("SecretTrailer"),
    )

    @Test
    fun `strip keeps allowlisted chunks verbatim and drops text, time, exif and unknown chunks`() {
        val output = PngStrip.stripBytes(original())
        assertBytes(concat(signature, ihdr, iccp, srgb, phys, chunk("eXIf", ExifTiff.minimal(6)), idatOne, idatTwo, iend), output)
        assertNoPrivateExif(output)
        assertAbsent(output, "SecretText", "SecretZ", "SecretXmp", "SecretPrivate", "SecretTrailer", "tIME")
        PngStrip.inspectBytes(output)
    }

    @Test
    fun `prefixed exif orientation is read and upright exif is dropped`() {
        val prefixed = chunk("eXIf", concat(EXIF_PREFIX, privateExif(8)))
        assertBytes(
            concat(signature, ihdr, chunk("eXIf", ExifTiff.minimal(8)), idatOne, iend),
            PngStrip.stripBytes(concat(signature, ihdr, prefixed, idatOne, iend)),
        )
        val upright = chunk("eXIf", privateExif(1))
        assertBytes(concat(signature, ihdr, idatOne, iend), PngStrip.stripBytes(concat(signature, ihdr, upright, idatOne, iend)))
    }

    @Test
    fun `animated png keeps its control chunks and gets orientation before the first frame`() {
        val actl = chunk("acTL", bin { u32(2); u32(0) })
        val fctlOne = chunk("fcTL", ByteArray(26) { 1 })
        val fctlTwo = chunk("fcTL", ByteArray(26) { 2 })
        val fdat = chunk("fdAT", ascii("\u0000\u0000\u0000\u0003frame"))
        val output = PngStrip.stripBytes(concat(signature, ihdr, actl, fctlOne, exif, idatOne, fctlTwo, fdat, text, iend))
        assertBytes(concat(signature, ihdr, actl, chunk("eXIf", ExifTiff.minimal(6)), fctlOne, idatOne, fctlTwo, fdat, iend), output)
        PngStrip.inspectBytes(output)
    }

    @Test
    fun `inspect rejects metadata chunks, non-minimal exif, misplaced exif and trailing data`() {
        PngStrip.assertInspectRejected(original())
        val clean = PngStrip.stripBytes(original())
        PngStrip.assertInspectRejected(concat(clean, byteArrayOf(0)))
        for (bad in listOf(text, ztxt, itxt, time, unknown, exif)) PngStrip.assertInspectRejected(concat(signature, ihdr, bad, idatOne, iend))
        PngStrip.assertInspectRejected(concat(signature, ihdr, idatOne, chunk("eXIf", ExifTiff.minimal(6)), iend))
    }

    @Test
    fun `bad CRCs, truncation and unknown critical chunks are rejected`() {
        val corrupted = original().also { it[it.indexOf(ascii("pixels-one"))] = 'q'.code.toByte() }
        PngStrip.assertStripRejected(corrupted)
        val whole = concat(signature, ihdr, idatOne, iend)
        for (cut in listOf(4, 8, 12, 30, whole.size - 1)) PngStrip.assertStripRejected(whole.copyOf(cut))
        PngStrip.assertStripRejected(concat(signature, ihdr, chunk("ABCD", ascii("critical")), idatOne, iend))
        PngStrip.assertStripRejected(concat(signature, idatOne, ihdr, iend))
        PngStrip.assertStripRejected(concat(signature, ihdr, iend))
        PngStrip.assertStripRejected(concat(signature, ihdr, chunk("b@d!", ByteArray(0)), idatOne, iend))
        PngStrip.assertStripRejected(concat(signature, ihdr, bin { u32(0x80000000); ascii("IDAT") }, iend))
    }

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val crc = CRC32().apply { update(ascii(type)); update(data) }.value
        return bin { u32(data.size.toLong()); ascii(type); bytes(data); u32(crc) }
    }
}
