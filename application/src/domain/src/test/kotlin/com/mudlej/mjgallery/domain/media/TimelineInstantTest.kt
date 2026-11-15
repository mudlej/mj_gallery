package com.mudlej.mjgallery.domain.media

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TimelineInstantTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = millis(2025, 6, 1, 12, 0, 0)
    private val day = 86_400_000L
    private val taken = millis(2021, 1, 2, 3, 4, 5)
    private val strong = EmbeddedCaptureDate(millis(2022, 2, 3, 4, 5, 6), weak = false)
    private val weak = EmbeddedCaptureDate(millis(2023, 3, 4, 5, 6, 7), weak = true)
    private val named = "IMG_20240315_143022.jpg"
    private val namedInstant = millis(2024, 3, 15, 14, 30, 22)
    private val modified = millis(2024, 8, 1, 0, 0, 0) / 1_000L
    private val added = millis(2024, 9, 1, 0, 0, 0) / 1_000L

    private fun millis(year: Int, month: Int, dayOfMonth: Int, hour: Int, minute: Int, second: Int): Long =
        LocalDateTime.of(year, month, dayOfMonth, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun resolve(
        dateTaken: Long = 0L,
        dateModified: Long = 0L,
        dateAdded: Long = 0L,
        name: String = "photo.jpg",
        embedded: EmbeddedCaptureDate? = null,
        nowMillis: Long = now,
    ): Long = timelineInstant(TimelineDateSources(dateTaken, dateModified, dateAdded, name, embedded), nowMillis, zone)

    @Test
    fun `sources win in rule order`() {
        assertEquals(taken, resolve(taken, modified, added, named, strong))
        assertEquals(strong.instantMillis, resolve(0L, modified, added, named, strong))
        assertEquals(namedInstant, resolve(0L, modified, added, named, weak))
        assertEquals(weak.instantMillis, resolve(0L, modified, added, "photo.jpg", weak))
        assertEquals(modified * 1_000L, resolve(0L, modified, added))
        assertEquals(modified * 1_000L, resolve(0L, added, modified))
        assertEquals(added * 1_000L, resolve(0L, 0L, added))
        assertEquals(modified * 1_000L, resolve(0L, modified, 0L))
        assertEquals(0L, resolve())
    }

    @Test
    fun `implausible date taken falls through`() {
        assertEquals(strong.instantMillis, resolve(dateTaken = 0L, embedded = strong))
        assertEquals(strong.instantMillis, resolve(dateTaken = -1L, embedded = strong))
        assertEquals(strong.instantMillis, resolve(dateTaken = -86_400_000L, embedded = strong))
        assertEquals(strong.instantMillis, resolve(dateTaken = now + day + 1L, embedded = strong))
        assertEquals(strong.instantMillis, resolve(dateTaken = Long.MAX_VALUE, embedded = strong))
        assertEquals(now + day, resolve(dateTaken = now + day, embedded = strong))
        assertEquals(1L, resolve(dateTaken = 1L, embedded = strong))
    }

    @Test
    fun `implausible embedded dates fall through`() {
        val futureStrong = EmbeddedCaptureDate(now + day + 1L, weak = false)
        val futureWeak = EmbeddedCaptureDate(now + day + 1L, weak = true)
        assertEquals(namedInstant, resolve(name = named, embedded = futureStrong))
        assertEquals(namedInstant, resolve(name = named, embedded = EmbeddedCaptureDate(0L, weak = false)))
        assertEquals(namedInstant, resolve(name = named, embedded = EmbeddedCaptureDate(-5L, weak = false)))
        assertEquals(added * 1_000L, resolve(dateAdded = added, embedded = futureWeak))
        assertEquals(added * 1_000L, resolve(dateAdded = added, embedded = EmbeddedCaptureDate(0L, weak = true)))
        assertEquals(1_000L, resolve(embedded = EmbeddedCaptureDate(1_000L, weak = true)))
    }

    @Test
    fun `implausible file name dates fall through`() {
        assertEquals(added * 1_000L, resolve(dateAdded = added, name = "IMG_19891231_235959.jpg"))
        assertEquals(added * 1_000L, resolve(dateAdded = added, name = "IMG_20250603_120001.jpg"))
        assertEquals(millis(2025, 6, 2, 12, 0, 0), resolve(dateAdded = added, name = "IMG_20250602_120000.jpg"))
        assertEquals(
            LocalDateTime.of(1990, 1, 1, 0, 0, 0).toInstant(ZoneOffset.UTC).toEpochMilli(),
            resolve(dateAdded = added, name = "PXL_19900101_000000000.jpg"),
        )
    }

    @Test
    fun `file times need a plausible value each`() {
        val before1990 = millis(1980, 1, 1, 0, 0, 0) / 1_000L
        val future = (now + 2 * day) / 1_000L
        assertEquals(added * 1_000L, resolve(dateModified = before1990, dateAdded = added))
        assertEquals(added * 1_000L, resolve(dateModified = future, dateAdded = added))
        assertEquals(added * 1_000L, resolve(dateModified = -1L, dateAdded = added))
        assertEquals(modified * 1_000L, resolve(dateModified = modified, dateAdded = before1990))
        assertEquals(modified * 1_000L, resolve(dateModified = modified, dateAdded = future))
        assertEquals(modified * 1_000L, resolve(dateModified = modified, dateAdded = Long.MAX_VALUE))
    }

    @Test
    fun `date added is the last resort and never negative or overflowing`() {
        val before1990 = millis(1980, 1, 1, 0, 0, 0) / 1_000L
        val future = (now + 2 * day) / 1_000L
        assertEquals(before1990 * 1_000L, resolve(dateAdded = before1990))
        assertEquals(future * 1_000L, resolve(dateModified = future + 5L, dateAdded = future))
        assertEquals(5_000L, resolve(dateAdded = 5L))
        assertEquals(Long.MAX_VALUE, resolve(dateAdded = Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, resolve(dateModified = Long.MAX_VALUE, dateAdded = Long.MAX_VALUE))
        assertEquals(0L, resolve(dateAdded = -1L))
        assertEquals(0L, resolve(dateModified = modified.unaryMinus(), dateAdded = 0L))
    }

    @Test
    fun `now near the long limit does not overflow`() {
        assertEquals(taken, resolve(dateTaken = taken, nowMillis = Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, resolve(dateTaken = Long.MAX_VALUE, nowMillis = Long.MAX_VALUE - 1L))
    }

    @Test
    fun `whatsapp names take the time of day from the file time`() {
        val sameDay = millis(2024, 3, 15, 18, 45, 10) / 1_000L
        val later = millis(2024, 3, 20, 9, 0, 0) / 1_000L
        assertEquals(sameDay * 1_000L, resolve(dateModified = sameDay, dateAdded = later, name = "IMG-20240315-WA0007.jpg"))
        assertEquals(
            millis(2024, 3, 15, 0, 0, 7),
            resolve(dateModified = later, dateAdded = later, name = "IMG-20240315-WA0007.jpg"),
        )
    }
}
