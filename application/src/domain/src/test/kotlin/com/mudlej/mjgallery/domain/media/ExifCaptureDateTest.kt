package com.mudlej.mjgallery.domain.media

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ExifCaptureDateTest {
    private val riyadh = ZoneId.of("Asia/Riyadh")
    private val now = millis("2025:01:01 00:00:00", ZoneOffset.UTC)

    @Test
    fun `original wins over digitized and modified and is strong`() {
        val date = embeddedCaptureDate(
            ExifDateTags(
                original = "2024:06:01 18:30:05", digitized = "2024:06:02 18:30:05", modified = "2024:06:03 18:30:05",
            ),
            now, ZoneOffset.UTC,
        )
        assertEquals(EmbeddedCaptureDate(millis("2024:06:01 18:30:05", ZoneOffset.UTC), weak = false), date)
    }

    @Test
    fun `digitized is strong and modified is weak when earlier tags are unusable`() {
        assertEquals(
            EmbeddedCaptureDate(millis("2024:06:02 18:30:05", ZoneOffset.UTC), weak = false),
            embeddedCaptureDate(
                ExifDateTags(original = "0000:00:00 00:00:00", digitized = "2024:06:02 18:30:05", modified = "2024:06:03 18:30:05"),
                now, ZoneOffset.UTC,
            ),
        )
        assertEquals(
            EmbeddedCaptureDate(millis("2024:06:03 18:30:05", ZoneOffset.UTC), weak = true),
            embeddedCaptureDate(
                ExifDateTags(original = "    :  :     :  :  ", digitized = "", modified = "2024:06:03 18:30:05"),
                now, ZoneOffset.UTC,
            ),
        )
    }

    @Test
    fun `a valid offset tag is used and otherwise the device zone applies`() {
        val text = "2024:06:01 18:30:05"
        assertEquals(
            millis(text, ZoneOffset.ofHours(-5)),
            embeddedCaptureDate(ExifDateTags(original = text, originalOffset = "-05:00"), now, riyadh)?.instantMillis,
        )
        assertEquals(
            millis(text, ZoneOffset.ofHours(3)),
            embeddedCaptureDate(ExifDateTags(original = text), now, riyadh)?.instantMillis,
        )
        assertEquals(
            millis(text, ZoneOffset.ofHours(3)),
            embeddedCaptureDate(ExifDateTags(original = text, originalOffset = "  :  "), now, riyadh)?.instantMillis,
        )
        assertEquals(
            millis(text, ZoneOffset.ofHours(3)),
            embeddedCaptureDate(ExifDateTags(original = text, originalOffset = "bogus"), now, riyadh)?.instantMillis,
        )
        assertEquals(
            millis(text, ZoneOffset.ofHours(9)),
            embeddedCaptureDate(ExifDateTags(digitized = text, digitizedOffset = "+09:00", originalOffset = "-05:00"), now, riyadh)
                ?.instantMillis,
        )
    }

    @Test
    fun `defaults blanks impossible and implausible values are rejected`() {
        assertNull(embeddedCaptureDate(ExifDateTags(), now, riyadh))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "2002:12:08 12:00:00"), now, riyadh))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "2002:12:08 12:00:00", originalOffset = "+02:00"), now, riyadh))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "0000:00:00 00:00:00", modified = "   "), now, riyadh))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "2024:02:30 10:00:00"), now, riyadh))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "1969:12:31 23:59:59"), now, ZoneOffset.UTC))
        assertNull(embeddedCaptureDate(ExifDateTags(original = "2025:01:02 00:00:01"), now, ZoneOffset.UTC))
        assertEquals(
            EmbeddedCaptureDate(millis("2025:01:02 00:00:00", ZoneOffset.UTC), weak = false),
            embeddedCaptureDate(ExifDateTags(original = "2025:01:02 00:00:00"), now, ZoneOffset.UTC),
        )
        assertEquals(
            EmbeddedCaptureDate(millis("2002:12:08 12:00:01", ZoneOffset.UTC), weak = false),
            embeddedCaptureDate(ExifDateTags(original = "2002:12:08 12:00:01"), now, ZoneOffset.UTC),
        )
    }

    @Test
    fun `an unusable strong date falls through to the next tag`() {
        assertEquals(
            EmbeddedCaptureDate(millis("2024:06:03 18:30:05", ZoneOffset.UTC), weak = true),
            embeddedCaptureDate(
                ExifDateTags(original = "2002:12:08 12:00:00", digitized = "2099:01:01 00:00:00", modified = "2024:06:03 18:30:05"),
                now, ZoneOffset.UTC,
            ),
        )
    }

    @Test
    fun `details parsing keeps the recorded wall clock and optional offset`() {
        val recorded = requireNotNull(parseExifDateTime("2002:12:08 12:00:00", "+03:00"))
        assertEquals(LocalDateTime.of(2002, 12, 8, 12, 0, 0), recorded.dateTime)
        assertEquals(ZoneOffset.ofHours(3), recorded.offset)
        assertNull(parseExifDateTime(null, "+03:00"))
    }

    private fun millis(text: String, offset: ZoneOffset): Long =
        requireNotNull(parseExifDateTime(text, null)).dateTime.toInstant(offset).toEpochMilli()
}
