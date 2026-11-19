package com.mudlej.mjgallery.domain.media

import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MediaDetailsTest {
    private val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 7).getOrNull())
    private val tile = MediaTile(key, "a.jpg", "image/jpeg", 4000, 3000, 0, 1_700_000_000_000, 1_700_000_000, 1, 2048)

    @Test fun `tile facts never promote date added to taken`() {
        val details = tile.tileDetails()
        assertNull(details.dates.taken)
        assertEquals(1_700_000_000_000, details.dates.addedMillis)
        assertNull(tile.details(MediaStoreDetails(dateModifiedSeconds = 5), ProbedMetadata()).dates.taken)
    }

    @Test fun `taken comes from exif first then media store date taken`() {
        val recorded = TakenTime.Recorded(LocalDateTime.of(2024, 1, 2, 3, 4, 5), null)
        assertEquals(recorded, tile.details(MediaStoreDetails(dateTakenMillis = 9), ProbedMetadata(recorded = recorded)).dates.taken)
        assertEquals(TakenTime.Recorded(LocalDateTime.ofEpochSecond(tile.timelineInstant / 1_000L, 0, java.time.ZoneOffset.UTC), null),
            tile.details(MediaStoreDetails(dateTakenMillis = 9), null).dates.taken)
        assertNull(tile.details(MediaStoreDetails(dateTakenMillis = 0), null).dates.taken)
    }

    @Test fun `a date taken the sort rule rejects as future is not shown as taken`() {
        val now = 1_750_000_000_000L
        assertNull(tile.details(MediaStoreDetails(dateTakenMillis = now + 2 * 86_400_000L), null, now).dates.taken)
        assertEquals(TakenTime.Recorded(LocalDateTime.ofEpochSecond(tile.timelineInstant / 1_000L, 0, java.time.ZoneOffset.UTC), null),
            tile.details(MediaStoreDetails(dateTakenMillis = now - 1_000L), null, now).dates.taken)
    }

    @Test fun `store facts fill file section and absent probe keeps tile facts`() {
        val details = tile.details(MediaStoreDetails("DCIM/Camera/", "Internal storage", null, 1_700, 90), null)
        assertEquals("DCIM/Camera/", details.file.relativePath)
        assertEquals("Internal storage", details.file.volume)
        assertEquals(1_700_000L, details.dates.modifiedMillis)
        assertEquals(ImageOrientation(90, false), details.image?.orientation)
        assertEquals(4000, details.image?.width)
        assertNull(details.camera)
        assertNull(details.location)
    }

    @Test fun `empty camera section is dropped and video probe keeps tile fallbacks`() {
        assertNull(tile.details(null, ProbedMetadata(camera = CameraDetails())).camera)
        val videoKey = requireNotNull(MediaKey.create("external_primary", MediaKind.VIDEO, 8).getOrNull())
        val video = tile.copy(key = videoKey, durationMillis = 5_000)
        val details = video.details(null, ProbedMetadata(video = VideoDetails(videoCodec = "HEVC")))
        assertEquals(5_000L, details.video?.durationMillis)
        assertEquals("HEVC", details.video?.videoCodec)
        assertEquals(4000, details.video?.width)
        assertNull(details.image)
    }
}
