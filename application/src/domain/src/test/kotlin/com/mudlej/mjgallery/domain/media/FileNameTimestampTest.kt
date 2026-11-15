package com.mudlej.mjgallery.domain.media

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FileNameTimestampTest {
    private val zone = ZoneId.of("Asia/Amman")
    private val local = at(zone, 2024, 3, 15, 14, 30, 22)

    private fun at(zone: ZoneId, year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun parse(name: String, fileTime: Long? = null): Long? = fileNameInstant(name, zone, fileTime)

    @Test
    fun `date time names resolve in the device zone`() {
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
        ).forEach { name -> assertEquals(local, parse(name), name) }
    }

    @Test
    fun `milliseconds are kept and pixel names are utc`() {
        val utc = at(ZoneOffset.UTC, 2024, 3, 15, 14, 30, 22)
        assertEquals(utc + 123L, parse("PXL_20240315_143022123.jpg"))
        assertEquals(utc + 123L, parse("PXL_20240315_143022123.MP.jpg"))
        assertEquals(utc, parse("PXL_20240315_143022.jpg"))
        assertEquals(local + 123L, parse("IMG_20240315_143022123.jpg"))
        assertEquals(local, parse("pxl_20240315_143022.jpg"))
    }

    @Test
    fun `zone rules apply on the named date`() {
        val berlin = ZoneId.of("Europe/Berlin")
        assertEquals(
            LocalDateTime.of(2024, 7, 1, 10, 0, 0).toInstant(ZoneOffset.ofHours(2)).toEpochMilli(),
            fileNameInstant("IMG_20240701_100000.jpg", berlin, null),
        )
        assertEquals(
            LocalDateTime.of(2024, 1, 1, 10, 0, 0).toInstant(ZoneOffset.ofHours(1)).toEpochMilli(),
            fileNameInstant("IMG_20240101_100000.jpg", berlin, null),
        )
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
        assertEquals(at(zone, 1989, 12, 31, 23, 59, 59), parse("IMG_19891231_235959.jpg"))
        assertEquals(at(zone, 2999, 1, 1, 0, 0, 0), parse("IMG_29990101_000000.jpg"))
    }

    @Test
    fun `facebook names are epoch milliseconds`() {
        assertEquals(1_710_513_022_123L, parse("FB_IMG_1710513022123.jpg"))
        assertEquals(1_710_513_022_123L, fileNameInstant("FB_IMG_1710513022123.jpg", ZoneOffset.UTC, null))
    }

    @Test
    fun `whatsapp names use a same day file time or the counter`() {
        val startOfDay = at(zone, 2024, 3, 15, 0, 0, 0)
        val sameDay = at(zone, 2024, 3, 15, 23, 59, 59)
        val nextDay = at(zone, 2024, 3, 16, 0, 0, 0)
        val previousDay = startOfDay - 1L
        assertEquals(sameDay, parse("IMG-20240315-WA0012.jpg", sameDay))
        assertEquals(startOfDay, parse("VID-20240315-WA0012.mp4", startOfDay))
        assertEquals(startOfDay + 12_000L, parse("IMG-20240315-WA0012.jpg", nextDay))
        assertEquals(startOfDay + 12_000L, parse("IMG-20240315-WA0012.jpg", previousDay))
        assertEquals(startOfDay + 12_000L, parse("VID-20240315-WA0012.mp4", null))
        assertEquals(startOfDay + 9_999_000L, parse("IMG-20240315-WA9999.jpg", null))
        assertEquals(nextDay, fileNameInstant("IMG-20240315-WA0001.jpg", ZoneOffset.UTC, nextDay))
        assertEquals(
            at(ZoneOffset.UTC, 2024, 3, 15, 0, 0, 0) + 1_000L,
            fileNameInstant("IMG-20240315-WA0001.jpg", ZoneOffset.UTC, startOfDay),
        )
    }
}
