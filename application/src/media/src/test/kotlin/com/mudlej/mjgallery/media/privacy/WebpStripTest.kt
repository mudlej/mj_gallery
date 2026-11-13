package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Test

class WebpStripTest {
    private val iccp = chunk("ICCP", ascii("icc-profile"))
    private val alph = chunk("ALPH", ascii("al"))
    private val vp8 = chunk("VP8 ", ascii("vp8da"))
    private val vp8l = chunk("VP8L", ascii("lossless"))
    private val exif = chunk("EXIF", concat(EXIF_PREFIX, privateExif(6)))
    private val bareExif = chunk("EXIF", privateExif(3))
    private val xmp = chunk("XMP ", ascii("<x:xmpmeta>SecretXmp</x:xmpmeta>"))
    private val unknown = chunk("ABCD", ascii("SecretUnknown"))

    @Test
    fun `strip drops exif, xmp and unknown chunks, fixes VP8X flags and keeps minimal orientation`() {
        val input = riff(vp8x(0x20 or 0x10 or 0x08 or 0x04), iccp, alph, vp8, exif, xmp, unknown)
        val output = WebpStrip.stripBytes(input)
        assertBytes(riff(vp8x(0x20 or 0x10 or 0x08), iccp, alph, vp8, chunk("EXIF", ExifTiff.minimal(6))), output)
        assertNoPrivateExif(output)
        assertAbsent(output, "SecretXmp", "SecretUnknown", "XMP ")
        WebpStrip.inspectBytes(output)
        val dirtyPad = riff(vp8x(0), vp8).also { it[it.size - 1] = 9 }
        assertBytes(riff(vp8x(0), vp8), WebpStrip.stripBytes(dirtyPad))
    }

    @Test
    fun `exif without the Exif prefix is read and upright images lose the EXIF flag`() {
        assertBytes(
            riff(vp8x(0x08), vp8l, chunk("EXIF", ExifTiff.minimal(3))),
            WebpStrip.stripBytes(riff(vp8x(0x08), vp8l, bareExif)),
        )
        val upright = chunk("EXIF", privateExif(1))
        val output = WebpStrip.stripBytes(riff(vp8x(0x10 or 0x08 or 0x04), alph, vp8l, upright, xmp))
        assertBytes(riff(vp8x(0x10), alph, vp8l), output)
        WebpStrip.inspectBytes(output)
    }

    @Test
    fun `simple format drops exif without inventing VP8X`() {
        val output = WebpStrip.stripBytes(riff(vp8l, exif, xmp))
        assertBytes(riff(vp8l), output)
        WebpStrip.inspectBytes(output)
    }

    @Test
    fun `animated frames are kept`() {
        val anim = chunk("ANIM", bin { u32(0); u16(0) })
        val frame = chunk("ANMF", concat(ByteArray(16) { 1 }, vp8l))
        val output = WebpStrip.stripBytes(riff(vp8x(0x02 or 0x04), anim, frame, frame, xmp))
        assertBytes(riff(vp8x(0x02), anim, frame, frame), output)
        WebpStrip.inspectBytes(output)
        WebpStrip.assertStripRejected(riff(vp8x(0x02), anim, chunk("ANMF", concat(ByteArray(16), unknown))))
    }

    @Test
    fun `inspect rejects metadata chunks, stale flags and extra exif`() {
        WebpStrip.assertInspectRejected(riff(vp8x(0x20 or 0x08 or 0x04), iccp, vp8, exif, xmp))
        WebpStrip.assertInspectRejected(riff(vp8x(0x04), vp8))
        WebpStrip.assertInspectRejected(riff(vp8x(0x08), vp8))
        WebpStrip.assertInspectRejected(riff(vp8x(0), vp8, chunk("EXIF", ExifTiff.minimal(6))))
        WebpStrip.assertInspectRejected(riff(vp8l, chunk("EXIF", ExifTiff.minimal(6))))
        WebpStrip.assertInspectRejected(riff(vp8x(0), vp8, unknown))
        val minimal = chunk("EXIF", ExifTiff.minimal(6))
        WebpStrip.assertInspectRejected(riff(vp8x(0x08), vp8, minimal, minimal))
        val dirtyPad = riff(vp8).also { it[it.size - 1] = 9 }
        WebpStrip.assertInspectRejected(dirtyPad)
    }

    @Test
    fun `truncated, trailing and malformed files are rejected`() {
        val whole = riff(vp8x(0), vp8)
        for (cut in listOf(4, 11, 13, whole.size - 1)) WebpStrip.assertStripRejected(whole.copyOf(cut))
        WebpStrip.assertStripRejected(concat(whole, ascii("SecretTrailer")))
        WebpStrip.assertStripRejected(riff(vp8, vp8x(0)))
        WebpStrip.assertStripRejected(riff(exif, vp8))
        WebpStrip.assertStripRejected(riff(chunk("VP8X", ByteArray(12)), vp8))
        WebpStrip.assertStripRejected(riff())
        WebpStrip.assertStripRejected(concat(ascii("RIFF"), bin { u32le(4) }, ascii("WAVE")))
    }

    private fun vp8x(flags: Int) = chunk("VP8X", bin { u8(flags); u8(0); u8(0); u8(0); u24le(0); u24le(0) })

    private fun chunk(type: String, data: ByteArray) = bin {
        ascii(type); u32le(data.size.toLong()); bytes(data)
        if (data.size % 2 == 1) u8(0)
    }

    private fun riff(vararg chunks: ByteArray): ByteArray {
        val body = concat(*chunks)
        return concat(ascii("RIFF"), bin { u32le(body.size + 4L) }, ascii("WEBP"), body)
    }
}
