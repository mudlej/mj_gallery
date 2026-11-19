package com.mudlej.mjgallery.media.edit

import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CaptureOffsetTest {
    private fun taken(local: String, offset: String, millis: Long = 0) =
        OffsetDateTime.of(java.time.LocalDateTime.parse(local), ZoneOffset.of(offset)).toInstant().toEpochMilli() + millis

    @Test fun `whole hour offsets east and west`() {
        assertEquals("+03:00", CaptureOffset.infer("2026:11:03 10:11:12", taken("2026-11-03T10:11:12", "+03:00")))
        assertEquals("-08:00", CaptureOffset.infer("2026:07:01 23:59:59", taken("2026-07-01T23:59:59", "-08:00")))
        assertEquals("+00:00", CaptureOffset.infer("2026:01:01 00:00:00", taken("2026-01-01T00:00:00", "Z")))
    }

    @Test fun `half and quarter hour zones`() {
        assertEquals("+05:30", CaptureOffset.infer("2026:03:15 08:00:00", taken("2026-03-15T08:00:00", "+05:30")))
        assertEquals("+05:45", CaptureOffset.infer("2026:03:15 08:00:00", taken("2026-03-15T08:00:00", "+05:45")))
        assertEquals("-03:30", CaptureOffset.infer("2026:03:15 08:00:00", taken("2026-03-15T08:00:00", "-03:30")))
        assertEquals("-09:30", CaptureOffset.infer("2026:03:15 08:00:00", taken("2026-03-15T08:00:00", "-09:30")))
    }

    @Test fun `range ends are inclusive`() {
        assertEquals("+14:00", CaptureOffset.infer("2026:03:15 08:00:00", taken("2026-03-15T08:00:00", "+14:00")))
        assertEquals("-12:00", CaptureOffset.infer("2026:03:15 08:00:00", taken("2026-03-15T08:00:00", "-12:00")))
        assertNull(CaptureOffset.infer("2026:03:15 08:00:00", taken("2026-03-15T08:00:00", "+14:15")))
        assertNull(CaptureOffset.infer("2026:03:15 08:00:00", taken("2026-03-15T08:00:00", "-12:15")))
    }

    @Test fun `sub-second milliseconds in date taken are ignored`() {
        assertEquals("+02:00", CaptureOffset.infer("2026:05:05 12:00:00", taken("2026-05-05T12:00:00", "+02:00", 999)))
        assertEquals("-04:00", CaptureOffset.infer("2026:05:05 12:00:00", taken("2026-05-05T12:00:00", "-04:00", 1)))
        assertNull(CaptureOffset.infer("2026:05:05 12:00:00", taken("2026-05-05T12:00:00", "+02:00", 1000)))
    }

    @Test fun `implausible differences give nothing`() {
        assertNull(CaptureOffset.infer("2026:05:05 12:00:00", taken("2026-05-05T12:00:00", "+02:00") + 7 * 60_000))
        assertNull(CaptureOffset.infer("2026:05:05 12:00:00", taken("2026-05-04T12:00:00", "+00:00")))
        assertNull(CaptureOffset.infer("2026:05:05 12:00:00", taken("2026-05-05T12:00:00", "+00:00") + 3 * 86_400_000L))
        assertNull(CaptureOffset.infer("2026:05:05 12:00:00", taken("2026-05-05T12:00:00", "+00:00") + 13 * 3_600_000L))
    }

    @Test fun `missing or malformed inputs give nothing`() {
        assertNull(CaptureOffset.infer(null, 1_700_000_000_000))
        assertNull(CaptureOffset.infer("2026:05:05 12:00:00", null))
        assertNull(CaptureOffset.infer("2026:05:05 12:00:00", 0))
        assertNull(CaptureOffset.infer("    :  :     :  :  ", 1_700_000_000_000))
        assertNull(CaptureOffset.infer("2026:13:05 12:00:00", 1_700_000_000_000))
        assertNull(CaptureOffset.infer("2026-05-05 12:00:00", 1_700_000_000_000))
        assertNull(CaptureOffset.infer("2026:05:05 12:00", 1_700_000_000_000))
    }

    @Test fun `offset text parses back`() {
        assertEquals(19_800_000L, CaptureOffset.millis("+05:30"))
        assertEquals(-34_200_000L, CaptureOffset.millis("-09:30"))
        assertEquals(0L, CaptureOffset.millis("+00:00"))
        assertNull(CaptureOffset.millis("05:30"))
        assertNull(CaptureOffset.millis(null))
        for (minutes in -720..840 step 15) {
            val local = "2026:05:05 12:00:00"
            val millis = minutes * 60_000L
            val text = CaptureOffset.infer(local, checkNotNull(CaptureOffset.localMillis(local)) - millis)
            assertEquals(millis, CaptureOffset.millis(text), "$minutes")
        }
    }
}
