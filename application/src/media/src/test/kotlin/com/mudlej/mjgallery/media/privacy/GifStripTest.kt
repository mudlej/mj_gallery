package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Test

class GifStripTest {
    private val screen = bin { u16le(1); u16le(1); u8(0x80); u8(0); u8(0) }
    private val palette = byteArrayOf(0, 0, 0, -1, -1, -1)
    private val netscape = concat(bin { u8(0x21); u8(0xFF); u8(11) }, ascii("NETSCAPE2.0"), bin { u8(3); u8(1); u16le(0); u8(0) })
    private val animexts = concat(bin { u8(0x21); u8(0xFF); u8(11) }, ascii("ANIMEXTS1.0"), bin { u8(5); u8(2); u32le(4096); u8(0) })
    private val comment = concat(bin { u8(0x21); u8(0xFE); u8(13) }, ascii("SecretComment"), byteArrayOf(0))
    private val xmp = concat(bin { u8(0x21); u8(0xFF); u8(11) }, ascii("XMP DataXMP"), bin { u8(9) }, ascii("SecretXmp"), byteArrayOf(0))
    private val iccApp = concat(bin { u8(0x21); u8(0xFF); u8(11) }, ascii("ICCRGBG1012"), bin { u8(9) }, ascii("SecretIcc"), byteArrayOf(0))
    private val plainText = concat(bin { u8(0x21); u8(0x01); u8(12) }, ByteArray(12), bin { u8(10) }, ascii("SecretText"), byteArrayOf(0))
    private val control = bin { u8(0x21); u8(0xF9); u8(4); u8(4); u16le(10); u8(0); u8(0) }
    private val image = bin { u8(0x2C); u16le(0); u16le(0); u16le(1); u16le(1); u8(0); u8(2); u8(2); u8(0x4C); u8(0x01); u8(0) }
    private val localImage = bin {
        u8(0x2C); u16le(0); u16le(0); u16le(1); u16le(1); u8(0x80); bytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        u8(2); u8(3); u8(0x4C); u8(0x01); u8(0x7F); u8(0)
    }
    private val trailer = byteArrayOf(0x3B)

    @Test
    fun `strip keeps frames and loop extensions and drops comments, text and other applications`() {
        val input = concat(
            ascii("GIF89a"), screen, palette, netscape, comment, xmp, control, image, plainText, iccApp, animexts, control,
            localImage, comment, trailer, ascii("SecretTrailer"),
        )
        val output = GifStrip.stripBytes(input)
        assertBytes(concat(ascii("GIF89a"), screen, palette, netscape, control, image, animexts, control, localImage, trailer), output)
        assertAbsent(output, "SecretComment", "SecretXmp", "SecretIcc", "SecretText", "SecretTrailer")
        GifStrip.inspectBytes(output)
    }

    @Test
    fun `strip keeps one loop block from a loop extension with extra sub-blocks and inspect rejects the extra`() {
        val extra = bin { u8(3); u8(1); u8(0x53); u8(0x65) }
        val crafted = concat(
            ascii("GIF89a"), screen, palette, bin { u8(0x21); u8(0xFF); u8(11) }, ascii("NETSCAPE2.0"),
            bin { u8(3); u8(1); u16le(0) }, extra, byteArrayOf(0), image, trailer,
        )
        val output = GifStrip.stripBytes(crafted)
        assertBytes(concat(ascii("GIF89a"), screen, palette, netscape, image, trailer), output)
        GifStrip.inspectBytes(output)
        GifStrip.assertInspectRejected(crafted)
    }

    @Test
    fun `a GIF87a image without a global table passes through`() {
        val input = concat(ascii("GIF87a"), bin { u16le(1); u16le(1); u8(0); u8(0); u8(0) }, image, trailer)
        assertBytes(input, GifStrip.stripBytes(input))
        GifStrip.inspectBytes(input)
    }

    @Test
    fun `inspect rejects dropped extensions and trailing data`() {
        val base = concat(ascii("GIF89a"), screen, palette)
        for (bad in listOf(comment, xmp, iccApp, plainText)) GifStrip.assertInspectRejected(concat(base, bad, image, trailer))
        GifStrip.assertInspectRejected(concat(base, image, trailer, byteArrayOf(0)))
    }

    @Test
    fun `truncated and malformed files are rejected`() {
        val whole = concat(ascii("GIF89a"), screen, palette, control, image, trailer)
        for (cut in listOf(5, 12, 15, 20, whole.size - 1)) GifStrip.assertStripRejected(whole.copyOf(cut))
        GifStrip.assertStripRejected(concat(ascii("GIF90a"), screen, palette, image, trailer))
        GifStrip.assertStripRejected(concat(ascii("GIF89a"), screen, palette, byteArrayOf(0x55), image, trailer))
        GifStrip.assertStripRejected(concat(ascii("GIF89a"), screen, palette, trailer))
        GifStrip.assertStripRejected(concat(ascii("GIF89a"), screen, palette, bin { u8(0x21); u8(0xF9); u8(5) }, ByteArray(6), image, trailer))
        val hiddenLoop = concat(bin { u8(0x21); u8(0xFF); u8(11) }, ascii("NETSCAPE2.0"), bin { u8(6) }, ascii("Secret"), byteArrayOf(0))
        GifStrip.assertStripRejected(concat(ascii("GIF89a"), screen, palette, hiddenLoop, image, trailer))
    }
}
