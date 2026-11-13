package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class JpegStripTest {
    private val soi = marker(0xD8)
    private val eoi = marker(0xD9)
    private val jfif = segment(0xE0, concat(ascii("JFIF\u0000"), bin { u8(1); u8(2); u8(1); u16(72); u16(72); u8(1); u8(1) }, ascii("abc")))
    private val cleanJfif = segment(0xE0, concat(ascii("JFIF\u0000"), bin { u8(1); u8(2); u8(1); u16(72); u16(72); u8(0); u8(0) }))
    private val jfxx = segment(0xE0, concat(ascii("JFXX\u0000"), bin { u8(0x10) }, ascii("SecretJfxx")))
    private val exif = segment(0xE1, concat(EXIF_PREFIX, privateExif(6)))
    private val xmp = segment(0xE1, ascii("http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta>SecretXmp</x:xmpmeta>"))
    private val extendedXmp = segment(0xE1, ascii("http://ns.adobe.com/xmp/extension/\u0000SecretExtendedXmp"))
    private val icc = segment(0xE2, concat(ascii("ICC_PROFILE\u0000"), bin { u8(1); u8(1) }, ascii("profile-bytes")))
    private val mpf = segment(0xE2, ascii("MPF\u0000SecretMpf"))
    private val photoshop = segment(0xED, ascii("Photoshop 3.0\u00008BIM SecretIptc"))
    private val comment = segment(0xFE, ascii("SecretComment"))
    private val vendor = segment(0xE9, ascii("SecretVendor"))
    private val adobe = segment(0xEE, concat(ascii("Adobe"), bin { u16(100); u16(0); u16(0); u8(1) }))
    private val dqt = segment(0xDB, ByteArray(65) { it.toByte() })
    private val sof2 = segment(0xC2, bin { u8(8); u16(1); u16(1); u8(1); u8(1); u8(0x11); u8(0) })
    private val sof0 = segment(0xC0, bin { u8(8); u16(1); u16(1); u8(1); u8(1); u8(0x11); u8(0) })
    private val dht = segment(0xC4, ByteArray(20) { 1 })
    private val dri = segment(0xDD, bin { u16(1) })
    private val scanOne = concat(
        segment(0xDA, bin { u8(1); u8(1); u8(0); u8(0); u8(63); u8(0) }),
        bin { u8(0x12); u8(0xFF); u8(0x00); u8(0x34); u8(0xFF); u8(0xD0); u8(0x56); u8(0xFF); u8(0x00) },
    )
    private val scanTwo = concat(segment(0xDA, bin { u8(1); u8(1); u8(0); u8(1); u8(63); u8(0) }), bin { u8(0x78); u8(0x9A) })
    private val gainMap = concat(marker(0xD8), segment(0xE1, ascii("SecretGainMap")), sof0, marker(0xD9))

    private fun original() = concat(
        soi, jfif, exif, xmp, extendedXmp, icc, mpf, photoshop, comment, vendor, jfxx, adobe, dqt, sof2, dht, dri,
        scanOne, dht, scanTwo, eoi, gainMap,
    )

    @Test
    fun `strip keeps image structures and drops every metadata segment and trailer`() {
        val output = JpegStrip.stripBytes(original())
        val expected = concat(soi, cleanJfif, minimalApp1(6), icc, adobe, dqt, sof2, dht, dri, scanOne, dht, scanTwo, eoi)
        assertBytes(expected, output)
        assertNoPrivateExif(output)
        assertAbsent(output, "SecretXmp", "SecretExtendedXmp", "SecretMpf", "SecretIptc", "SecretComment", "SecretVendor",
            "SecretJfxx", "SecretGainMap", "abc")
        JpegStrip.inspectBytes(output)
    }

    @Test
    fun `orientation goes right after SOI when there is no leading JFIF`() {
        val output = JpegStrip.stripBytes(concat(soi, exif, dqt, sof0, dht, scanOne, eoi))
        assertBytes(concat(soi, minimalApp1(6), dqt, sof0, dht, scanOne, eoi), output)
        JpegStrip.inspectBytes(output)
    }

    @Test
    fun `upright or absent orientation writes no APP1`() {
        val upright = segment(0xE1, concat(EXIF_PREFIX, privateExif(1)))
        for (input in listOf(concat(soi, upright, sof0, scanOne, eoi), concat(soi, sof0, scanOne, eoi))) {
            assertBytes(concat(soi, sof0, scanOne, eoi), JpegStrip.stripBytes(input))
        }
    }

    @Test
    fun `stale output bytes are truncated`() {
        val output = JpegStrip.stripBytes(concat(soi, sof0, scanOne, eoi), staleOutput = ByteArray(4096) { 7 })
        assertEquals(concat(soi, sof0, scanOne, eoi).size, output.size)
    }

    @Test
    fun `inspect rejects metadata and anything after EOI`() {
        JpegStrip.assertInspectRejected(original())
        val clean = JpegStrip.stripBytes(original())
        JpegStrip.assertInspectRejected(concat(clean, byteArrayOf(0)))
        for (bad in listOf(comment, xmp, mpf, photoshop, jfif, jfxx, vendor, segment(0xE1, concat(EXIF_PREFIX, privateExif(6))))) {
            JpegStrip.assertInspectRejected(concat(soi, bad, sof0, scanOne, eoi))
        }
        JpegStrip.assertInspectRejected(concat(soi, minimalApp1(6), minimalApp1(6), sof0, scanOne, eoi))
    }

    @Test
    fun `truncated and malformed files are rejected`() {
        val whole = concat(soi, sof0, dht, scanOne, eoi)
        for (cut in listOf(1, 3, 5, whole.size - 1, whole.size - 4)) JpegStrip.assertStripRejected(whole.copyOf(cut))
        JpegStrip.assertStripRejected(concat(soi, bin { u8(0xFF); u8(0xFE); u16(200) }, ascii("short")))
        JpegStrip.assertStripRejected(concat(soi, bin { u8(0xFF); u8(0xFE); u16(1) }, sof0, scanOne, eoi))
        JpegStrip.assertStripRejected(concat(soi, sof0, eoi))
        JpegStrip.assertStripRejected(concat(soi, scanOne, sof0, eoi))
        JpegStrip.assertStripRejected(concat(soi, sof0, sof0, scanOne, eoi))
        JpegStrip.assertStripRejected(concat(soi, ascii("garbage"), sof0, scanOne, eoi))
        JpegStrip.assertStripRejected(concat(soi, marker(0x01), sof0, scanOne, eoi))
        JpegStrip.assertStripRejected(concat(soi, segment(0xEE, ascii("Adobe-long-segment")), sof0, scanOne, eoi))
        JpegStrip.assertStripRejected(ascii("not a jpeg at all"))
    }

    private fun marker(code: Int) = bin { u8(0xFF); u8(code) }

    private fun segment(code: Int, payload: ByteArray) = bin { u8(0xFF); u8(code); u16(payload.size + 2); bytes(payload) }

    private fun minimalApp1(orientation: Int) = segment(0xE1, concat(EXIF_PREFIX, ExifTiff.minimal(orientation)))
}
