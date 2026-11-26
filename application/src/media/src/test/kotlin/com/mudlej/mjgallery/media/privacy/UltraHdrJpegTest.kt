package com.mudlej.mjgallery.media.privacy

import java.nio.file.Files
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UltraHdrJpegTest {
    private val soi = bin { u8(0xFF); u8(0xD8) }
    private val eoi = bin { u8(0xFF); u8(0xD9) }
    private val jfif = segment(0xE0, concat(ascii("JFIF\u0000"), bin { u8(1); u8(1); u8(0); u16(1); u16(1); u8(0); u8(0) }))
    private val versionExif = segment(0xE1, UltraHdrJpeg.versionOnlyExif)
    private val icc = segment(0xE2, concat(ascii("ICC_PROFILE\u0000"), bin { u8(1); u8(1) }, ascii("profile")))
    private val isoVersion = segment(0xE2, concat(ascii("urn:iso:std:iso:ts:21496:-1\u0000"), bin { u32(0) }))
    private val isoValues = segment(0xE2, concat(ascii("urn:iso:std:iso:ts:21496:-1\u0000"), bin { u32(0); u8(0xC0) }, ByteArray(136) { 1 }))
    private val mapMpf = segment(0xE2, bin { ascii("MPF\u0000"); u16(0x4D4D); u16(42); u32(8); u16(1); u16(0xB000); u16(7); u32(4); ascii("0100"); u32(0) })
    private val dqt = segment(0xDB, ByteArray(65) { it.toByte() })
    private val dht = segment(0xC4, ByteArray(20) { 1 })
    private val scan = concat(segment(0xDA, bin { u8(1); u8(1); u8(0); u8(0); u8(63); u8(0) }), bin { u8(0x12); u8(0x34) })

    private fun segment(code: Int, payload: ByteArray) = bin { u8(0xFF); u8(code); u16(payload.size + 2); bytes(payload) }

    private fun sof(width: Int, height: Int, channels: Int) = segment(0xC0, bin {
        u8(8); u16(height); u16(width); u8(channels)
        repeat(channels) { u8(it + 1); u8(0x11); u8(0) }
    })

    private fun xmp(text: String) = segment(0xE1, concat(ascii("http://ns.adobe.com/xap/1.0/\u0000"), ascii(text)))

    private fun gainMap(extra: List<ByteArray> = listOf(jfif, versionExif, mapMpf, xmp(GAIN_MAP_XMP), isoValues), channels: Int = 1) =
        concat(soi, *extra.toTypedArray(), dqt, sof(100, 75, channels), dht, scan, eoi)

    private fun mpf(tiffAt: Int, primaryLength: Int, mapLength: Int) = segment(0xE2, bin {
        ascii("MPF\u0000"); u16(0x4D4D); u16(42); u32(8); u16(3)
        u16(0xB000); u16(7); u32(4); ascii("0100")
        u16(0xB001); u16(4); u32(1); u32(2)
        u16(0xB002); u16(7); u32(32); u32(50)
        u32(0)
        u32(0x030000); u32(primaryLength.toLong()); u32(0); u32(0)
        u32(0); u32(mapLength.toLong()); u32((primaryLength - tiffAt).toLong()); u32(0)
    })

    private fun file(before: List<ByteArray>, after: List<ByteArray>, map: ByteArray = gainMap(),
        container: String = CONTAINER_XMP.replace("LENGTH", map.size.toString())): ByteArray {
        val head = concat(soi, *before.map { if (it.isEmpty()) xmp(container) else it }.toTypedArray())
        val tail = concat(*after.map { if (it.isEmpty()) xmp(container) else it }.toTypedArray(), dqt, sof(400, 300, 3), dht, scan, eoi)
        val placeholder = mpf(0, 0, 0)
        val primaryLength = head.size + placeholder.size + tail.size
        return concat(head, mpf(head.size + 8, primaryLength, map.size), tail, map)
    }

    private val container = ByteArray(0)
    private fun android15() = file(listOf(jfif, versionExif), listOf(container, icc, isoVersion))
    private fun android14() = file(listOf(jfif, container, icc), listOf())

    private fun inspect(bytes: ByteArray) = withFile(bytes) { UltraHdrJpeg.inspectClean(it) }

    @Test fun `the layouts Android writes pass the editor check and return the container XMP`() {
        for (bytes in listOf(android15(), android14(), file(listOf(jfif, versionExif, container, icc, isoVersion), listOf()))) {
            assertTrue(inspect(bytes).contains("Item:Semantic=\"GainMap\""))
        }
    }

    @Test fun `locate finds the map image and its size without decoding`() {
        val bytes = android15()
        val map = withFile(bytes) { UltraHdrJpeg.locate(it) }
        assertNotNull(map)
        assertEquals(bytes.size - gainMap().size.toLong(), map!!.start)
        assertEquals(bytes.size.toLong(), map.end)
        assertEquals(listOf(100, 75, 1), listOf(map.width, map.height, map.channels))
        val rgb = file(listOf(jfif, container), listOf(), gainMap(channels = 3))
        assertEquals(3, withFile(rgb) { UltraHdrJpeg.locate(it) }!!.channels)
    }

    @Test fun `an RGB map with a colour profile, as Android 14 writes it, is located and passes`() {
        val bytes = file(listOf(jfif, container, icc), listOf(), gainMap(listOf(jfif, xmp(GAIN_MAP_XMP), icc), channels = 3))
        assertEquals(3, withFile(bytes) { UltraHdrJpeg.locate(it) }!!.channels)
        inspect(bytes)
    }

    @Test fun `an unmarked image is not a gain map and a stale index falls back to the image after the primary`() {
        assertNull(withFile(file(listOf(jfif, container), listOf(), gainMap(listOf(jfif)))) { UltraHdrJpeg.locate(it) })
        val trailer = concat(soi, jfif, dqt, sof(4, 4, 3), dht, scan, eoi, gainMap())
        assertEquals(trailer.size - gainMap().size.toLong(), withFile(trailer) { UltraHdrJpeg.locate(it) }!!.start)
        val good = android15()
        val index = good.indexOf(ascii("MPF\u0000")) - 4
        val after = index + 4 + (((good[index + 2].toInt() and 0xff) shl 8) or (good[index + 3].toInt() and 0xff)) - 2
        val stale = concat(good.copyOf(after), segment(0xFE, ByteArray(40)), good.copyOfRange(after, good.size))
        val located = withFile(stale) { UltraHdrJpeg.locate(it) }
        assertEquals(stale.size - gainMap().size.toLong(), located!!.start)
        assertRejected { inspect(stale) }
    }

    @Test fun `share's JPEG check still rejects every Ultra HDR layout`() {
        for (bytes in listOf(android15(), android14())) JpegStrip.assertInspectRejected(bytes)
    }

    @Test fun `anything beyond the layout fails the editor check`() {
        val privateExif = segment(0xE1, concat(EXIF_PREFIX, privateExif(1)))
        val cases = listOf(
            file(listOf(jfif, privateExif), listOf(container, icc, isoVersion)),
            file(listOf(jfif, versionExif, versionExif), listOf(container)),
            file(listOf(jfif, versionExif), listOf(container, xmp(GAIN_MAP_XMP))),
            file(listOf(jfif, versionExif), listOf(container, segment(0xFE, ascii("comment")))),
            file(listOf(jfif, versionExif), listOf(container, segment(0xED, ascii("Photoshop 3.0\u0000")))),
            file(listOf(jfif, versionExif), listOf(container, segment(0xE1, ascii("http://ns.adobe.com/xmp/extension/\u0000x")))),
            file(listOf(jfif, versionExif), listOf(container, isoValues)),
            file(listOf(jfif), listOf(), container = CONTAINER_XMP.replace("LENGTH", "12")),
            file(listOf(jfif, versionExif), listOf(container), gainMap(listOf(jfif, privateExif, xmp(GAIN_MAP_XMP)))),
            file(listOf(jfif, versionExif), listOf(container), gainMap(listOf(jfif, xmp(GAIN_MAP_XMP), xmp(GAIN_MAP_XMP)))),
            file(listOf(jfif, versionExif), listOf(container), gainMap(listOf(jfif, xmp(GAIN_MAP_XMP.replace("hdrgm:HDRCapacityMax=\"2\"",
                "hdrgm:HDRCapacityMax=\"2\" xmlns:exif=\"http://ns.adobe.com/exif/1.0/\" exif:GPSLatitude=\"1\""))))),
            file(listOf(jfif, versionExif), listOf(container), gainMap(listOf(jfif, xmp(GAIN_MAP_XMP), segment(0xE2,
                concat(ascii("urn:iso:std:iso:ts:21496:-1\u0000"), bin { u32(0); u8(0xC0) }, ByteArray(137)))))),
            file(listOf(jfif, versionExif), listOf(container), gainMap(listOf(jfif, xmp(GAIN_MAP_XMP), segment(0xE9, ascii("vendor"))))),
            file(listOf(jfif), listOf()),
        )
        cases.forEach { bytes -> assertRejected { inspect(bytes) } }
        val trailing = concat(android15(), byteArrayOf(0))
        assertRejected { inspect(trailing) }
        val moved = android15().let { bytes -> bytes.copyOf().also { it[bytes.size - gainMap().size - 1] = 0 } }
        assertRejected { inspect(moved) }
    }

    @Test fun `splicing an EXIF block keeps the map and repairs the index`() {
        for (original in listOf(android15(), android14())) {
            val path = Files.createTempFile("uhdr", ".jpg")
            try {
                Files.write(path, original)
                val exif = concat(EXIF_PREFIX, ExifTiff.minimal(6))
                UltraHdrJpeg.replaceExif(path.toFile(), exif)
                val written = Files.readAllBytes(path)
                val mapBytes = gainMap()
                assertEquals(mapBytes.toList(), written.copyOfRange(written.size - mapBytes.size, written.size).toList())
                assertTrue(written.indexOf(segment(0xE1, exif)) in 2..20)
                assertEquals(1, Regex("Exif").findAll(String(written.copyOf(written.size - mapBytes.size), Charsets.ISO_8859_1)).count())
                inspect(written)
                assertEquals(written.size - mapBytes.size.toLong(), withFile(written) { UltraHdrJpeg.locate(it) }!!.start)
            } finally {
                Files.deleteIfExists(path)
            }
        }
    }

    @Test fun `the source warning names any XMP beyond the gain map's own`() {
        fun only(bytes: ByteArray) = withFile(bytes) { UltraHdrJpeg.onlyGainMapXmp(it, String(bytes, Charsets.ISO_8859_1)) }
        assertTrue(only(android15()))
        assertTrue(only(android14()))
        val camera = CONTAINER_XMP.replace("LENGTH", gainMap().size.toString())
            .replace("hdrgm:Version=\"1.0\">", "hdrgm:Version=\"1.0\" xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\" GCamera:MotionPhoto=\"1\">")
        assertFalse(only(file(listOf(jfif, container), listOf(), container = camera)))
        assertFalse(only(file(listOf(jfif, container, segment(0xE1, ascii("http://ns.adobe.com/xmp/extension/\u0000x"))), listOf())))
        assertFalse(only(file(listOf(jfif, container, segment(0xFE, ascii("<x:xmpmeta>hidden</x:xmpmeta>"))), listOf())))
        assertFalse(only(concat(soi, jfif, xmp(GAIN_MAP_XMP), dqt, sof(4, 4, 3), dht, scan, eoi)))
    }
}
