package com.mudlej.mjgallery.media.edit

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoLocationBoxesTest {
    private fun box(type: String, vararg payload: ByteArray): ByteArray {
        val body = payload.fold(ByteArray(0)) { all, part -> all + part }
        return ByteBuffer.allocate(8).putInt(8 + body.size).put(type.toByteArray(Charsets.ISO_8859_1)).array() + body
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun int(value: Int) = ByteBuffer.allocate(4).putInt(value).array()

    private val mvhd = box("mvhd", ByteArray(100))

    private fun loci(latitude: Double, longitude: Double, name: ByteArray = "Paris\u0000".toByteArray()) = box("loci",
        bytes(0, 0, 0, 0, 0x15, 0xC7), name, bytes(0), int((longitude * 65536).roundToInt()), int((latitude * 65536).roundToInt()), int(0),
        "earth\u0000\u0000".toByteArray())

    private fun xyz(text: String) = box("©xyz", ByteBuffer.allocate(4).putShort(text.length.toShort()).putShort(0x15C7).array(),
        text.toByteArray())

    private fun data(text: String) = box("data", int(1), int(0), text.toByteArray())

    private fun hdlr(type: String) = box("hdlr", ByteArray(8), type.toByteArray(), ByteArray(12))

    private fun found(location: ContainerLocation, latitude: Double, longitude: Double) {
        assertTrue(location is ContainerLocation.Found, "$location")
        val coordinates = (location as ContainerLocation.Found).coordinates
        assertTrue(abs(coordinates.latitude - latitude) < 1e-4 && abs(coordinates.longitude - longitude) < 1e-4, "$coordinates")
    }

    @Test fun `3GPP loci as ffmpeg writes it`() {
        found(VideoLocationBoxes.fromMoov(box("moov", mvhd, box("udta", box("meta", ByteArray(4), hdlr("mdir")), loci(48.8566, 2.3522)))),
            48.8566, 2.3522)
        found(VideoLocationBoxes.fromMoov(box("moov", mvhd, box("udta", loci(-33.8568, -70.6483)))), -33.8568, -70.6483)
        val utf16 = bytes(0xFE, 0xFF, 0, 'P'.code, 0, 'a'.code, 0, 0)
        found(VideoLocationBoxes.fromMoov(box("moov", box("udta", loci(10.5, 20.25, utf16)))), 10.5, 20.25)
    }

    @Test fun `xyz in udta, in iTunes ilst, and the QuickTime ISO 6709 key`() {
        found(VideoLocationBoxes.fromMoov(box("moov", mvhd, box("udta", xyz("+37.4220-122.0841/"), ByteArray(4)))), 37.4220, -122.0841)
        val ilst = box("meta", ByteArray(4), hdlr("mdir"), box("ilst", box("©xyz", data("+35.6762+139.6503+040.000/"))))
        found(VideoLocationBoxes.fromMoov(box("moov", box("udta", ilst))), 35.6762, 139.6503)
        val key = "com.apple.quicktime.location.ISO6709".toByteArray()
        val keys = box("keys", ByteArray(4), int(2), int(8 + 4), "mdta".toByteArray(), "abcd".toByteArray(), int(8 + key.size), "mdta".toByteArray(), key)
        val apple = box("meta", hdlr("mdta"), keys, box("ilst", box(String(int(1), Charsets.ISO_8859_1), data("x")),
            box(String(int(2), Charsets.ISO_8859_1), data("+51.5072-000.1276+011.000/"))))
        found(VideoLocationBoxes.fromMoov(box("moov", mvhd, apple)), 51.5072, -0.1276)
    }

    @Test fun `absent, unreadable and malformed entries`() {
        assertEquals(ContainerLocation.Absent, VideoLocationBoxes.fromMoov(box("moov", mvhd)))
        assertEquals(ContainerLocation.Absent, VideoLocationBoxes.fromMoov(box("moov", mvhd, box("udta", box("©too", data("Lavf"))))))
        assertEquals(ContainerLocation.Unparsed, VideoLocationBoxes.fromMoov(box("moov", box("udta", xyz("somewhere")))))
        assertEquals(ContainerLocation.Unparsed, VideoLocationBoxes.fromMoov(box("moov", box("udta", loci(95.0, 2.0)))))
        val truncated = box("moov", box("udta", loci(48.8566, 2.3522))).let { it.copyOf(it.size - 20) }
        ByteBuffer.wrap(truncated).putInt(0, truncated.size)
        assertEquals(ContainerLocation.Unparsed, VideoLocationBoxes.fromMoov(truncated))
        found(VideoLocationBoxes.fromMoov(box("moov", box("udta", xyz("bad"), loci(1.0, 2.0)))), 1.0, 2.0)
    }

    @Test fun `the moov is found among top-level boxes in a file`() {
        val file = kotlin.io.path.createTempFile("loc", ".mp4").toFile()
        try {
            val content = ByteArrayOutputStream().apply {
                write(box("ftyp", "isom".toByteArray(), int(0)))
                write(box("mdat", ByteArray(5000)))
                write(box("moov", mvhd, box("udta", loci(48.8566, 2.3522))))
            }.toByteArray()
            file.writeBytes(content)
            found(java.io.FileInputStream(file).channel.use(VideoLocationBoxes::read), 48.8566, 2.3522)
            file.writeBytes(box("ftyp", "isom".toByteArray(), int(0)) + box("mdat", ByteArray(10)))
            assertEquals(ContainerLocation.Absent, java.io.FileInputStream(file).channel.use(VideoLocationBoxes::read))
        } finally {
            file.delete()
        }
    }
}
