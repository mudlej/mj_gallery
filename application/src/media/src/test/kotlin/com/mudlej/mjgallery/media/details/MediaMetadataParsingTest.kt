package com.mudlej.mjgallery.media.details

import com.mudlej.mjgallery.domain.media.HdrFormat
import com.mudlej.mjgallery.domain.media.ImageOrientation
import com.mudlej.mjgallery.domain.media.parseExifDateTime
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MediaMetadataParsingTest {
    @Test fun `iso 6709 decimal degrees with and without altitude`() {
        val plain = requireNotNull(parseIso6709("+37.5090-122.2720/"))
        assertEquals(37.509, plain.latitude, 1e-9)
        assertEquals(-122.272, plain.longitude, 1e-9)
        val altitude = requireNotNull(parseIso6709("-33.8688+151.2093+010.000/"))
        assertEquals(-33.8688, altitude.latitude, 1e-9)
        assertEquals(151.2093, altitude.longitude, 1e-9)
        assertEquals(1.0, requireNotNull(parseIso6709("+01.0000+002.0000")).latitude, 1e-9)
    }

    @Test fun `iso 6709 minutes and seconds forms`() {
        val minutes = requireNotNull(parseIso6709("+4042.77-07400.36/"))
        assertEquals(40 + 42.77 / 60, minutes.latitude, 1e-9)
        assertEquals(-(74 + 0.36 / 60), minutes.longitude, 1e-9)
        val seconds = requireNotNull(parseIso6709("+404246.5-0740021.6/"))
        assertEquals(40 + 42 / 60.0 + 46.5 / 3600, seconds.latitude, 1e-9)
        assertEquals(-(74 + 0 / 60.0 + 21.6 / 3600), seconds.longitude, 1e-9)
    }

    @Test fun `malformed or out of range iso 6709 is absent rather than guessed`() {
        listOf(null, "", "garbage", "37.5-122.2/", "+95.0000+010.0000/", "+10.0000+190.0000/", "+4075.00-07400.00/",
            "+123.0000+010.0000/", "+10.0000/").forEach { assertNull(parseIso6709(it), it) }
    }

    @Test fun `exif gps rationals need a hemisphere and stay in range`() {
        val point = requireNotNull(exifCoordinates("33/1,53/1,1906/100", "N", "35/1,29/1,4373/100", "E"))
        assertEquals(33 + 53 / 60.0 + 19.06 / 3600, point.latitude, 1e-12)
        assertEquals(35 + 29 / 60.0 + 43.73 / 3600, point.longitude, 1e-12)
        assertEquals(-point.latitude, requireNotNull(exifCoordinates("33/1,53/1,1906/100", "S", "35/1,29/1,4373/100", "E")).latitude, 1e-12)
        assertNull(exifCoordinates("33/1,53/1,1906/100", null, "35/1,29/1,4373/100", "E"))
        assertNull(exifCoordinates("33/1,53/1,1906/0", "N", "35/1,29/1,4373/100", "E"))
        assertNull(exifCoordinates("91/1,0/1,0/1", "N", "35/1,29/1,4373/100", "E"))
        assertNull(exifCoordinates("33/1,61/1,0/1", "N", "35/1,29/1,4373/100", "E"))
        assertNull(exifCoordinates("33/1,53/1", "N", "35/1,29/1,4373/100", "W"))
    }

    @Test fun `codec names are friendly and unknown mimes stay exact`() {
        assertEquals("H.264", codecName("video/avc"))
        assertEquals("HEVC", codecName("video/hevc"))
        assertEquals("AV1", codecName("video/av01"))
        assertEquals("VP9", codecName("video/x-vnd.on2.vp9"))
        assertEquals("AAC", codecName("audio/mp4a-latm"))
        assertEquals("Opus", codecName("audio/opus"))
        assertEquals("video/x-unknown", codecName("video/x-unknown"))
    }

    @Test fun `exif date keeps the recorded wall time and offset only when valid`() {
        val recorded = requireNotNull(parseExifDateTime("2024:06:01 18:30:05", "+03:00"))
        assertEquals(LocalDateTime.of(2024, 6, 1, 18, 30, 5), recorded.dateTime)
        assertEquals(ZoneOffset.ofHours(3), recorded.offset)
        assertNull(requireNotNull(parseExifDateTime("2024:06:01 18:30:05", "  :  ")).offset)
        assertNull(parseExifDateTime("    :  :     :  :  ", null))
        assertNull(parseExifDateTime("2024:02:30 10:00:00", null))
        assertNull(parseExifDateTime(null, "+03:00"))
    }

    @Test fun `exif orientation and hdr signals`() {
        assertEquals(ImageOrientation(90, false), exifOrientation(6))
        assertEquals(ImageOrientation(270, true), exifOrientation(5))
        assertNull(exifOrientation(0))
        assertEquals(HdrFormat.HLG, hdrFormat(listOf("video/hevc"), 7))
        assertEquals(HdrFormat.HDR10, hdrFormat(listOf("video/hevc"), 6))
        assertEquals(HdrFormat.DOLBY_VISION, hdrFormat(listOf("video/dolby-vision", "video/hevc"), 6))
        assertNull(hdrFormat(listOf("video/avc"), 3))
        assertEquals("BT.2020", colorStandardName(6))
        assertNull(colorStandardName(0))
    }
}
