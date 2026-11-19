package com.mudlej.mjgallery.domain.media

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimelineInstantTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = millis(2025, 6, 1, 12, 0, 0)
    private val day = 86_400_000L
    private val taken = millis(2021, 1, 2, 3, 4, 5)
    private val strong = EmbeddedCaptureDate(wall(2022, 2, 3, 4, 5, 6), weak = false)
    private val weak = EmbeddedCaptureDate(wall(2023, 3, 4, 5, 6, 7), weak = true)
    private val named = "IMG_20240315_143022.jpg"
    private val namedWall = wall(2024, 3, 15, 14, 30, 22)
    private val modified = millis(2024, 8, 1, 0, 0, 0) / 1_000L
    private val added = millis(2024, 9, 1, 0, 0, 0) / 1_000L

    private fun millis(year: Int, month: Int, dayOfMonth: Int, hour: Int, minute: Int, second: Int, zone: ZoneId = this.zone): Long =
        LocalDateTime.of(year, month, dayOfMonth, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun wall(year: Int, month: Int, dayOfMonth: Int, hour: Int, minute: Int, second: Int): Long =
        millis(year, month, dayOfMonth, hour, minute, second, ZoneOffset.UTC)

    private fun local(absolute: Long): Long = localCaptureMillis(absolute, zone)

    private fun resolve(
        dateTaken: Long = 0L,
        dateModified: Long = 0L,
        dateAdded: Long = 0L,
        name: String = "photo.jpg",
        embedded: EmbeddedCaptureDate? = null,
        nowMillis: Long = now,
        zone: ZoneId = this.zone,
    ): Long = timelineInstant(TimelineDateSources(dateTaken, dateModified, dateAdded, name, embedded), nowMillis, zone)

    @Test
    fun `sources win in rule order`() {
        assertEquals(strong.localMillis, resolve(taken, modified, added, named, strong))
        assertEquals(wall(2021, 1, 2, 3, 4, 5), resolve(taken, modified, added, "photo.jpg", weak))
        assertEquals(strong.localMillis, resolve(0L, modified, added, named, strong))
        assertEquals(namedWall, resolve(0L, modified, added, named, weak))
        assertEquals(weak.localMillis, resolve(0L, modified, added, "photo.jpg", weak))
        assertEquals(local(modified * 1_000L), resolve(0L, modified, added))
        assertEquals(local(modified * 1_000L), resolve(0L, added, modified))
        assertEquals(local(added * 1_000L), resolve(0L, 0L, added))
        assertEquals(local(modified * 1_000L), resolve(0L, modified, 0L))
        assertEquals(0L, resolve())
    }

    @Test
    fun `a photo taken at 1 am in New York is on 4 July in any device zone`() {
        val newYork = millis(2026, 7, 4, 1, 0, 0, ZoneId.of("America/New_York"))
        val exif = EmbeddedCaptureDate(wall(2026, 7, 4, 1, 0, 0), weak = false, offsetSeconds = -4 * 3_600)
        val later = millis(2026, 8, 1, 0, 0, 0)
        for (device in listOf("America/Los_Angeles", "America/New_York", "Asia/Tokyo", "UTC")) {
            val resolved = resolve(newYork, embedded = exif, nowMillis = later, zone = ZoneId.of(device))
            assertEquals(wall(2026, 7, 4, 1, 0, 0), resolved, device)
            assertEquals(java.time.LocalDate.of(2026, 7, 4).toEpochDay(), localCaptureEpochDay(resolved), device)
        }
        val losAngeles = ZoneId.of("America/Los_Angeles")
        assertEquals(wall(2026, 7, 3, 22, 0, 0), resolve(newYork, nowMillis = later, zone = losAngeles))
        assertEquals(
            wall(2026, 7, 4, 1, 0, 0),
            resolve(newYork, name = "IMG_20260704_010000.jpg", nowMillis = later, zone = losAngeles),
        )
    }

    @Test
    fun `a wall clock name beats date taken only when it is a local rendering of it`() {
        val utc = ZoneOffset.UTC
        val noon = millis(2024, 3, 15, 12, 0, 0, utc)
        assertEquals(wall(2024, 3, 16, 2, 0, 0), resolve(noon, name = "IMG_20240316_020000.jpg", zone = utc))
        assertEquals(wall(2024, 3, 15, 0, 0, 0), resolve(noon, name = "IMG_20240315_000000.jpg", zone = utc))
        assertEquals(wall(2024, 3, 15, 12, 0, 0), resolve(noon, name = "IMG_20240316_030000.jpg", zone = utc))
        assertEquals(wall(2024, 3, 15, 12, 0, 0), resolve(noon, name = "IMG_20240314_234500.jpg", zone = utc))
        assertEquals(wall(2024, 3, 15, 12, 0, 0), resolve(noon, name = "PXL_20240315_150000000.jpg", zone = utc))
        assertEquals(wall(2024, 3, 15, 12, 0, 0), resolve(noon, name = "IMG-20240315-WA0001.jpg", zone = utc))
    }

    @Test
    fun `absolute times take the device offset at that instant`() {
        val winter = millis(2024, 1, 10, 23, 30, 0)
        val summer = millis(2024, 7, 10, 23, 30, 0)
        assertEquals(wall(2024, 1, 10, 23, 30, 0), resolve(winter))
        assertEquals(wall(2024, 7, 10, 23, 30, 0), resolve(summer))
        assertEquals(wall(2024, 7, 10, 23, 30, 0), resolve(dateAdded = summer / 1_000L))
    }

    @Test
    fun `implausible date taken falls through`() {
        assertEquals(strong.localMillis, resolve(dateTaken = 0L, embedded = weak.copy(localMillis = strong.localMillis, weak = false)))
        assertEquals(namedWall, resolve(dateTaken = -1L, name = named))
        assertEquals(namedWall, resolve(dateTaken = -86_400_000L, name = named))
        assertEquals(namedWall, resolve(dateTaken = now + day + 1L, name = named))
        assertEquals(namedWall, resolve(dateTaken = Long.MAX_VALUE, name = named))
        assertEquals(local(now + day), resolve(dateTaken = now + day))
        assertEquals(3_600_001L, resolve(dateTaken = 1L))
        assertEquals(1L, resolve(dateTaken = 1L, zone = ZoneOffset.UTC))
    }

    @Test
    fun `implausible embedded dates fall through`() {
        val futureStrong = EmbeddedCaptureDate(now + 2 * day, weak = false)
        val futureWeak = EmbeddedCaptureDate(now + 2 * day, weak = true)
        assertEquals(namedWall, resolve(name = named, embedded = futureStrong))
        assertEquals(namedWall, resolve(name = named, embedded = EmbeddedCaptureDate(0L, weak = false)))
        assertEquals(namedWall, resolve(name = named, embedded = EmbeddedCaptureDate(-5L, weak = false)))
        assertEquals(local(added * 1_000L), resolve(dateAdded = added, embedded = futureWeak))
        assertEquals(local(added * 1_000L), resolve(dateAdded = added, embedded = EmbeddedCaptureDate(0L, weak = true)))
        assertEquals(1_000L, resolve(embedded = EmbeddedCaptureDate(1_000L, weak = true)))
    }

    @Test
    fun `implausible file name dates fall through`() {
        assertEquals(local(added * 1_000L), resolve(dateAdded = added, name = "IMG_19891231_235959.jpg"))
        assertEquals(local(added * 1_000L), resolve(dateAdded = added, name = "IMG_20250603_120001.jpg"))
        assertEquals(wall(2025, 6, 2, 12, 0, 0), resolve(dateAdded = added, name = "IMG_20250602_120000.jpg"))
        assertEquals(wall(1990, 1, 1, 1, 0, 0), resolve(dateAdded = added, name = "PXL_19900101_000000000.jpg"))
    }

    @Test
    fun `file times need a plausible value each`() {
        val before1990 = millis(1980, 1, 1, 0, 0, 0) / 1_000L
        val future = (now + 2 * day) / 1_000L
        assertEquals(local(added * 1_000L), resolve(dateModified = before1990, dateAdded = added))
        assertEquals(local(added * 1_000L), resolve(dateModified = future, dateAdded = added))
        assertEquals(local(added * 1_000L), resolve(dateModified = -1L, dateAdded = added))
        assertEquals(local(modified * 1_000L), resolve(dateModified = modified, dateAdded = before1990))
        assertEquals(local(modified * 1_000L), resolve(dateModified = modified, dateAdded = future))
        assertEquals(local(modified * 1_000L), resolve(dateModified = modified, dateAdded = Long.MAX_VALUE))
    }

    @Test
    fun `date added is the last resort and never negative or overflowing`() {
        val before1990 = millis(1980, 1, 1, 0, 0, 0) / 1_000L
        val future = (now + 2 * day) / 1_000L
        assertEquals(local(before1990 * 1_000L), resolve(dateAdded = before1990))
        assertEquals(local(future * 1_000L), resolve(dateModified = future + 5L, dateAdded = future))
        assertEquals(5_000L + 3_600_000L, resolve(dateAdded = 5L))
        assertEquals(0L, resolve(dateAdded = 5L, zone = ZoneId.of("America/Los_Angeles")))
        assertEquals(Long.MAX_VALUE, resolve(dateAdded = Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, resolve(dateModified = Long.MAX_VALUE, dateAdded = Long.MAX_VALUE))
        assertEquals(0L, resolve(dateAdded = -1L))
        assertEquals(0L, resolve(dateModified = modified.unaryMinus(), dateAdded = 0L))
    }

    @Test
    fun `now near the long limit does not overflow`() {
        assertEquals(local(taken), resolve(dateTaken = taken, nowMillis = Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, resolve(dateTaken = Long.MAX_VALUE, nowMillis = Long.MAX_VALUE - 1L))
        assertTrue(resolve(dateTaken = Long.MAX_VALUE - 1L, nowMillis = Long.MAX_VALUE, zone = ZoneId.of("Asia/Tokyo")) > 0L)
    }

    @Test
    fun `whatsapp names take the time of day from the file time`() {
        val sameDay = millis(2024, 3, 15, 18, 45, 10) / 1_000L
        val later = millis(2024, 3, 20, 9, 0, 0) / 1_000L
        assertEquals(wall(2024, 3, 15, 18, 45, 10), resolve(dateModified = sameDay, dateAdded = later, name = "IMG-20240315-WA0007.jpg"))
        assertEquals(
            wall(2024, 3, 15, 0, 0, 7),
            resolve(dateModified = later, dateAdded = later, name = "IMG-20240315-WA0007.jpg"),
        )
    }
}
