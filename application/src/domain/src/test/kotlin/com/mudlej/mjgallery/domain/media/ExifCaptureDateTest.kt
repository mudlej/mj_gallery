package com.mudlej.mjgallery.domain.media

import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ExifCaptureDateTest {
    private val now = millis("2025:01:01 00:00:00", ZoneOffset.UTC)

    @Test
    fun `original wins over digitized and modified and is strong`() {
        val date = embeddedCaptureDate(
            ExifDateTags(
                original = "2024:06:01 18:30:05", digitized = "2024:06:02 18:30:05", modified = "2024:06:03 18:30:05",
            ),
            now,
        )
        assertEquals(EmbeddedCaptureDate(millis("2024:06:01 18:30:05", ZoneOffset.UTC), weak = false), date)
    }

    @Test
    fun `digitized is strong and modified is weak when earlier tags are unusable`() {
        assertEquals(
            EmbeddedCaptureDate(millis("2024:06:02 18:30:05", ZoneOffset.UTC), weak = false),
            embeddedCaptureDate(
                ExifDateTags(original = "0000:00:00 00:00:00", digitized = "2024:06:02 18:30:05", modified = "2024:06:03 18:30:05"),
                now,
            ),
        )
        assertEquals(
            EmbeddedCaptureDate(millis("2024:06:03 18:30:05", ZoneOffset.UTC), weak = true),
            embeddedCaptureDate(
                ExifDateTags(original = "    :  :     :  :  ", digitized = "", modified = "2024:06:03 18:30:05"),
                now,
            ),
        )
    }

    @Test
    fun `the wall clock is the local capture time and the offset tag is only kept`() {
        val text = "2026:07:04 01:00:00"
        val wall = millis(text, ZoneOffset.UTC)
        assertEquals(
            EmbeddedCaptureDate(wall, weak = false, offsetSeconds = -4 * 3_600),
            embeddedCaptureDate(ExifDateTags(original = text, originalOffset = "-04:00"), now + 600L * 86_400_000L),
        )
        assertEquals(EmbeddedCaptureDate(wall, weak = false), embeddedCaptureDate(ExifDateTags(original = text), now + 600L * 86_400_000L))
        assertEquals(
            EmbeddedCaptureDate(wall, weak = false),
            embeddedCaptureDate(ExifDateTags(original = text, originalOffset = "bogus"), now + 600L * 86_400_000L),
        )
        assertEquals(
            EmbeddedCaptureDate(wall, weak = false, offsetSeconds = 9 * 3_600),
            embeddedCaptureDate(ExifDateTags(digitized = text, digitizedOffset = "+09:00", originalOffset = "-05:00"), now + 600L * 86_400_000L),
        )
    }

    @Test
    fun `defaults blanks impossible and implausible values are rejected`() {
        assertNull(embeddedCaptureDate(ExifDateTags(), now))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "2002:12:08 12:00:00"), now))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "2002:12:08 12:00:00", originalOffset = "+02:00"), now))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "0000:00:00 00:00:00", modified = "   "), now))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "2024:02:30 10:00:00"), now))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "1969:12:31 23:59:59"), now))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "2025:01:02 00:00:01"), now))
        assertEquals(
            EmbeddedCaptureDate(millis("2025:01:02 00:00:00", ZoneOffset.UTC), weak = false),
            embeddedCaptureDate(ExifDateTags(original = "2025:01:02 00:00:00"), now),
        )
        assertEquals(
            EmbeddedCaptureDate(millis("2002:12:08 12:00:01", ZoneOffset.UTC), weak = false),
            embeddedCaptureDate(ExifDateTags(original = "2002:12:08 12:00:01"), now),
        )
    }

    @Test
    fun `an unusable strong date falls through to the next tag`() {
        assertEquals(
            EmbeddedCaptureDate(millis("2024:06:03 18:30:05", ZoneOffset.UTC), weak = true),
            embeddedCaptureDate(
                ExifDateTags(original = "2002:12:08 12:00:00", digitized = "2099:01:01 00:00:00", modified = "2024:06:03 18:30:05"),
                now,
            ),
        )
    }

    @Test
    fun `details parsing keeps the recorded wall clock and optional offset`() {
        val recorded = requireNotNull(parseExifDateTime("2002:12:08 12:00:00", "+03:00"))
        assertEquals(LocalDateTime.of(2002, 12, 8, 12, 0, 0), recorded.dateTime)
        assertEquals(ZoneOffset.ofHours(3), recorded.offset)
        assertNull(parseExifDateTime(null, "+03:00"))
        assertNull(parseExifDateTime("0000:00:00 00:00:00", null))
        assertNull(parseExifDateTime("0000:01:01 00:00:00", "+03:00"))
    }

    @Test
    fun `epoch zero and leap days keep their literal values`() {
        assertEquals(
            TakenTime.Recorded(LocalDateTime.of(1970, 1, 1, 0, 0, 0), null),
            parseExifDateTime("1970:01:01 00:00:00", null),
        )
        assertNull(embeddedCaptureDate(ExifDateTags(original = "1970:01:01 00:00:00"), now))
        assertEquals(
            TakenTime.Recorded(LocalDateTime.of(2024, 2, 29, 0, 0, 0), null),
            parseExifDateTime("2024:02:29 00:00:00", null),
        )
        assertEquals(
            EmbeddedCaptureDate(1_709_164_800_000L, weak = false),
            embeddedCaptureDate(ExifDateTags(original = "2024:02:29 00:00:00"), now),
        )
        assertNull(parseExifDateTime("2023:02:29 00:00:00", null))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "2023:02:29 00:00:00"), now))
    }

    private fun millis(text: String, offset: ZoneOffset): Long =
        requireNotNull(parseExifDateTime(text, null)).dateTime.toInstant(offset).toEpochMilli()
}
