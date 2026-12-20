package com.mudlej.mjgallery.media.edit

import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoFrameNamingTest {
    @Test fun `times are ASCII minutes, seconds and milliseconds, with hours from an hour on`() {
        assertEquals("0m00s000", VideoFrameNaming.time(0))
        assertEquals("0m04s567", VideoFrameNaming.time(4_567))
        assertEquals("12m05s009", VideoFrameNaming.time(725_009))
        assertEquals("1h02m03s004", VideoFrameNaming.time(3_723_004))
        assertEquals("0m00s000", VideoFrameNaming.time(-5))
    }

    @Test fun `the name is the video's name without extension and the time`() {
        assertEquals("VID_123_0m04s567.jpg", VideoFrameNaming.name("VID_123.mp4", 4_567))
        assertEquals("holiday.2024_0m01s000.jpg", VideoFrameNaming.name("holiday.2024.webm", 1_000))
        assertEquals("clip_0m01s000.jpg", VideoFrameNaming.name("clip", 1_000))
        assertEquals("mp4_0m01s000.jpg", VideoFrameNaming.name(".mp4", 1_000))
        assertEquals("MJ_frame_0m01s000.jpg", VideoFrameNaming.name(" ...mp4", 1_000))
        assertEquals("رحلة_0m02s000.jpg", VideoFrameNaming.name("رحلة.mp4", 2_000))
    }

    @Test fun `bidi and control characters are stripped from the video's name`() {
        assertEquals("clip_0m01s000.jpg", VideoFrameNaming.name("\u202Eclip\u0007.mp4", 1_000))
        assertEquals("ab_0m01s000.jpg", VideoFrameNaming.name("a\u0000b\u200F.mp4", 1_000))
        assertEquals("صورة_0m02s000.jpg", VideoFrameNaming.name("\u2066صورة\u2069.mp4", 2_000))
    }

    @Test fun `a long name is shortened to fit 255 bytes without splitting a character`() {
        val name = VideoFrameNaming.name("ج".repeat(200) + ".mp4", 1_000)
        assertTrue(name.toByteArray().size <= 255, "${name.toByteArray().size}")
        assertTrue(name.endsWith("_0m01s000.jpg"))
        assertTrue(name.removeSuffix("_0m01s000.jpg").all { it == 'ج' })
        val emoji = VideoFrameNaming.name("😀".repeat(100) + ".mp4", 0)
        assertTrue(emoji.toByteArray().size <= 255)
        assertTrue(emoji.removeSuffix("_0m00s000.jpg").codePoints().allMatch { it == 0x1F600 })
    }

    @Test fun `a library video keeps its wall clock and instant, each moved on by the position`() {
        val taken = 1_593_813_600_000L
        val local = taken + 3 * 3_600_000
        val date = checkNotNull(VideoFrameNaming.date(taken, local, 4_567, ZoneOffset.UTC))
        assertEquals(FrameDate(taken + 4_567, local + 4_567, 3 * 3_600_000L), date)
        assertEquals("2020:07:04 01:00:04", VideoFrameNaming.exifDateTime(date.localMillis))
        assertEquals("567", VideoFrameNaming.exifSubSeconds(date.localMillis))
        assertEquals("+03:00", VideoFrameNaming.exifOffset(date.offsetMillis!!))
    }

    @Test fun `a wall clock from a file name that is no whole zone away keeps no offset`() {
        val date = checkNotNull(VideoFrameNaming.date(1_000_000_000_000L, 1_000_000_000_000L + 3_600_000 + 1_500, 0, ZoneOffset.UTC))
        assertNull(date.offsetMillis)
    }

    @Test fun `an instant alone takes the zone's offset and a wall clock alone takes the zone's instant`() {
        val zone = ZoneId.of("Asia/Beirut")
        val summer = 1_593_813_600_000L
        assertEquals(FrameDate(summer + 1_000, summer + 1_000 + 3 * 3_600_000, 3 * 3_600_000L), VideoFrameNaming.date(summer, null, 1_000, zone))
        val wall = summer + 3 * 3_600_000
        assertEquals(FrameDate(summer + 2_000, wall + 2_000, 3 * 3_600_000L), VideoFrameNaming.date(null, wall, 2_000, zone))
        assertEquals("-05:30", VideoFrameNaming.exifOffset(-(5 * 3_600_000L + 30 * 60_000)))
    }

    @Test fun `without either date the frame has none`() {
        assertNull(VideoFrameNaming.date(null, null, 1_000, ZoneOffset.UTC))
        assertNull(VideoFrameNaming.date(0, 0, 1_000, ZoneOffset.UTC))
    }
}
