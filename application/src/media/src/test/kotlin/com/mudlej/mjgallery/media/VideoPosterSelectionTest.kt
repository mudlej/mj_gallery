package com.mudlej.mjgallery.media

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoPosterSelectionTest {
    @Test fun `candidates sit inside the first thirty seconds and very short clips keep frame zero`() {
        assertEquals(listOf(1_200_000L, 3_000_000L, 6_000_000L), posterCandidateMicros(12_000_000L))
        assertEquals(listOf(3_000_000L, 7_500_000L, 15_000_000L), posterCandidateMicros(3_600_000_000L))
        assertEquals(emptyList<Long>(), posterCandidateMicros(900_000L))
        assertEquals(null, choosePoster<String>(emptyList(), { null }, {}))
    }

    @Test fun `a missing frame is temporary only when the file has a video track`() {
        assertFalse(posterFrameMissing("yes") is PreviewUnreadable)
        assertTrue(posterFrameMissing(null) is PreviewUnreadable)
        assertTrue(posterFrameMissing("no") is PreviewUnreadable)
    }

    @Test fun `dark flat and blurred frames are rejected while a detailed frame is accepted`() {
        assertFalse(score { _, _ -> 10 }.acceptable)
        assertFalse(score { _, _ -> 128 }.acceptable)
        assertFalse(score { x, _ -> 100 + x / 16 }.acceptable)
        assertTrue(score { x, y -> if ((x / 4 + y / 4) % 2 == 0) 40 else 220 }.acceptable)
    }

    @Test fun `a good first candidate is the only decode and every other frame is released`() {
        val dark = score { _, _ -> 10 }
        val detailed = score { x, y -> if ((x / 4 + y / 4) % 2 == 0) 40 else 220 }
        val soft = score { x, _ -> 60 + x }
        val decoded = mutableListOf<Long>()
        val released = mutableListOf<String>()
        fun pick(scores: Map<Long, PosterFrameScore?>) = choosePoster(scores.keys.toList(),
            { micros -> decoded += micros; scores[micros]?.let { "frame$micros" to it } }, { released += it })

        assertEquals(1L to "frame1", pick(linkedMapOf(1L to detailed, 2L to detailed)))
        assertEquals(listOf(1L), decoded)
        assertEquals(3L to "frame3", pick(linkedMapOf(1L to dark, 2L to null, 3L to detailed, 4L to detailed)))
        assertEquals(listOf("frame1"), released)
        released.clear()
        assertEquals(2L to "frame2", pick(linkedMapOf(1L to dark, 2L to soft, 3L to dark)))
        assertEquals(listOf("frame1", "frame3"), released)
        assertEquals(null, pick(linkedMapOf(1L to null)))
    }

    @Test fun `the score does not depend on the decode size`() {
        fun frame(width: Int, height: Int) = IntArray(width * height) { index ->
            val y = if (((index % width) * 8 / width + (index / width) * 8 / height) % 2 == 0) 40 else 220
            (0xff shl 24) or (y shl 16) or (y shl 8) or y
        }
        val tile = posterFrameScore(posterLumaGrid(128, 72, frame(128, 72)))
        val viewer = posterFrameScore(posterLumaGrid(1024, 576, frame(1024, 576)))
        assertEquals(tile.meanLuma, viewer.meanLuma, 1.0)
        assertEquals(tile.contrast, viewer.contrast, 1.0)
        assertEquals(tile.sharpness, viewer.sharpness, 1.0)
        assertEquals(tile.acceptable, viewer.acceptable)
    }

    @Test fun `video thumbnails use their own cache class so first-frame entries are never reused`() {
        val video = PreviewSource(MediaKey.create("external_primary", MediaKind.VIDEO, 7).getOrNull()!!, 1, 10, 96)
        val image = PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, 7).getOrNull()!!, 1, 10, 96)
        assertEquals(PREVIEW_TRANSFORM_VIDEO_POSTER, video.identity.transformClass)
        assertEquals(PREVIEW_TRANSFORM_CENTER_CROP, image.identity.transformClass)
        assertNotEquals(fitKey(tile(video.key), 10, 10, "volume"), fitKey(tile(video.key), 10, 10, "volume", 3_000_000L))
        assertNotEquals(fitKey(tile(video.key), 10, 10, "volume"), fitKey(tile(video.key), 10, 10, "replacement"))
    }

    private fun tile(key: MediaKey) = com.mudlej.mjgallery.domain.media.MediaTile(key, "v.mp4", "video/mp4", 1, 1, 1, 0, 0, 1, 10)

    private fun score(luma: (Int, Int) -> Int): PosterFrameScore {
        val pixels = IntArray(64 * 64) { index ->
            val y = luma(index % 64, index / 64).coerceIn(0, 255)
            (0xff shl 24) or (y shl 16) or (y shl 8) or y
        }
        return posterFrameScore(posterLumaGrid(64, 64, pixels))
    }
}
