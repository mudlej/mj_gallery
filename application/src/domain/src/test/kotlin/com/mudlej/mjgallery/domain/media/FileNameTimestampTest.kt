package com.mudlej.mjgallery.domain.media

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FileNameTimestampTest {
    private val zone = ZoneId.of("Asia/Amman")
    private val local = wall(2024, 3, 15, 14, 30, 22)

    private fun at(zone: ZoneId, year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun wall(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long =
        at(ZoneOffset.UTC, year, month, day, hour, minute, second)

    private fun parse(name: String, fileTime: Long? = null, zone: ZoneId = this.zone): Long? =
        fileNameTime(name, zone, fileTime)?.localMillis

    @Test
    fun `date time names are the wall clock whatever the device zone`() {
        listOf(
            "IMG_20240315_143022.jpg",
            "VID_20240315_143022.mp4",
            "20240315_143022.jpg",
            "20240315_143022(1).jpg",
            "Screenshot_20240315-143022_Chrome.png",
            "Screenshot_2024-03-15-14-30-22.png",
            "Screenshot_2024-03-15-14-30-22-456_com.example.png",
            "signal-2024-03-15-143022.jpeg",
            "signal-2024-03-15-143022_002.jpeg",
            "photo_2024-03-15_14-30-22.jpg",
            "WhatsApp Image 2024-03-15 at 14.30.22.jpeg",
            "WhatsApp Image 2024-03-15 at 14.30.22 (1).jpeg",
            "2024-03-15T143022.jpg",
            "2024-03-15 14.30.22.jpg",
            "IMG_20240315_143022",
            "copy1_20240315_143022_20200101_000000.jpg",
        ).forEach { name ->
            assertEquals(local, parse(name), name)
            assertEquals(local, parse(name, zone = ZoneId.of("America/Los_Angeles")), name)
            assertEquals(true, fileNameTime(name, zone, null)?.wallClock, name)
        }
    }

    @Test
    fun `milliseconds are kept and pixel names are utc in the device zone`() {
        val utc = wall(2024, 3, 15, 17, 30, 22)
        assertEquals(utc + 123L, parse("PXL_20240315_143022123.jpg"))
        assertEquals(utc + 123L, parse("PXL_20240315_143022123.MP.jpg"))
        assertEquals(utc, parse("PXL_20240315_143022.jpg"))
        assertEquals(local + 123L, parse("IMG_20240315_143022123.jpg"))
        assertEquals(local, parse("pxl_20240315_143022.jpg"))
        assertEquals(false, fileNameTime("PXL_20240315_143022.jpg", zone, null)?.wallClock)
    }

    @Test
    fun `pixel names take the device zone rules on the named date`() {
        val berlin = ZoneId.of("Europe/Berlin")
        assertEquals(wall(2024, 7, 1, 12, 0, 0), parse("PXL_20240701_100000.jpg", zone = berlin))
        assertEquals(wall(2024, 1, 1, 11, 0, 0), parse("PXL_20240101_100000.jpg", zone = berlin))
    }

    @Test
    fun `near misses do not parse`() {
        listOf(
            "",
            "photo.jpg",
            "IMG_1234.jpg",
            "DSC01234.JPG",
            "20240315143022.jpg",
            "1710513022.jpg",
            "1710513022123.jpg",
            "IMG_20241315_143022.jpg",
            "IMG_20240230_143022.jpg",
            "IMG_20240315_253022.jpg",
            "IMG_20240315_146022.jpg",
            "IMG_20240315_143060.jpg",
            "IMG_20240315_1430.jpg",
            "IMG_20240315_1430221.jpg",
            "IMG_20240315_14302212.jpg",
            "IMG_20240315_1430221234.jpg",
            "IMG_120240315_143022.jpg",
            "IMG_2024-0315_143022.jpg",
            "IMG_20240315_14-3022.jpg",
            "IMG_20240315_14-30.22.jpg",
            "IMG_20240315.143022.jpg",
            "IMG_20240315__143022.jpg",
            "2024-03-15.jpg",
            "FB_IMG_171051302212.jpg",
            "FB_IMG_17105130221234.jpg",
            "fb_img_1710513022123.jpg",
            "X_FB_IMG_1710513022123.jpg",
            "IMG-20240315-WA001.jpg",
            "IMG-20240315-WA00010.jpg",
            "IMG-20241315-WA0001.jpg",
            "PIC-20240315-WA0001.jpg",
            "My IMG-20240315-WA0001.jpg",
        ).forEach { name -> assertNull(parse(name), name) }
    }

    @Test
    fun `out of range years parse and are left to the plausibility check`() {
        assertEquals(wall(1989, 12, 31, 23, 59, 59), parse("IMG_19891231_235959.jpg"))
        assertEquals(wall(2999, 1, 1, 0, 0, 0), parse("IMG_29990101_000000.jpg"))
    }

    @Test
    fun `facebook names are epoch milliseconds in the device zone`() {
        assertEquals(1_710_513_022_123L + 3 * 3_600_000L, parse("FB_IMG_1710513022123.jpg"))
        assertEquals(1_710_513_022_123L, parse("FB_IMG_1710513022123.jpg", zone = ZoneOffset.UTC))
    }

    @Test
    fun `whatsapp names use a same day file time or the counter`() {
        val startOfDay = at(zone, 2024, 3, 15, 0, 0, 0)
        val sameDay = at(zone, 2024, 3, 15, 23, 59, 59)
        val nextDay = at(zone, 2024, 3, 16, 0, 0, 0)
        val previousDay = startOfDay - 1L
        val wallStart = wall(2024, 3, 15, 0, 0, 0)
        assertEquals(wall(2024, 3, 15, 23, 59, 59), parse("IMG-20240315-WA0012.jpg", sameDay))
        assertEquals(wallStart, parse("VID-20240315-WA0012.mp4", startOfDay))
        assertEquals(wallStart + 12_000L, parse("IMG-20240315-WA0012.jpg", nextDay))
        assertEquals(wallStart + 12_000L, parse("IMG-20240315-WA0012.jpg", previousDay))
        assertEquals(wallStart + 12_000L, parse("VID-20240315-WA0012.mp4", null))
        assertEquals(wallStart + 9_999_000L, parse("IMG-20240315-WA9999.jpg", null))
        assertEquals(nextDay, parse("IMG-20240315-WA0001.jpg", nextDay, ZoneOffset.UTC))
        assertEquals(wallStart + 1_000L, parse("IMG-20240315-WA0001.jpg", startOfDay, ZoneOffset.UTC))
        assertEquals(false, fileNameTime("IMG-20240315-WA0001.jpg", zone, null)?.wallClock)
    }
}
