package com.mudlej.mjgallery.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumDetailsReadTest {
    private val volume = "external_primary"
    private val camera = "DCIM/Camera/"
    private val fixture = TimelineReaderRoomFixture()
    private val reader = RoomAlbumReader(fixture.database, fixture.database.albumDao(), Dispatchers.IO)

    @After fun close() = fixture.close()

    @Test fun aggregateSplitsKindsSumsSizesAndUsesRawInstants() = runBlocking {
        fixture.publish(listOf(
            row(MediaKind.IMAGE, 1, 3_000, 100),
            row(MediaKind.IMAGE, 2, 1_000, 200),
            row(MediaKind.VIDEO, 3, 9_000, 4_000),
            row(MediaKind.IMAGE, 4, 50_000, 7).copy(relativePath = "Pictures/Other/"),
            row(MediaKind.IMAGE, 5, 60_000, 9).copy(volumeName = "card"),
        ))
        assertEquals(
            AlbumDetails(AlbumId(volume, camera), photos = 2, videos = 1, totalBytes = 4_300, oldestInstant = 1_000, newestInstant = 9_000),
            reader.details(AlbumId(volume, camera)).getOrNull(),
        )
    }

    @Test fun hiddenItemsAreExcluded() = runBlocking {
        fixture.publish(listOf(
            row(MediaKind.IMAGE, 1, 3_000, 100),
            row(MediaKind.IMAGE, 2, 1_000, 200),
            row(MediaKind.VIDEO, 3, 9_000, 4_000),
        ))
        RoomHiddenMedia(fixture.database) {}.hide(listOf(key(MediaKind.VIDEO, 3), key(MediaKind.IMAGE, 2)))
        assertEquals(
            AlbumDetails(AlbumId(volume, camera), photos = 1, videos = 0, totalBytes = 100, oldestInstant = 3_000, newestInstant = 3_000),
            reader.details(AlbumId(volume, camera)).getOrNull(),
        )
    }

    @Test fun unknownAlbumReportsNothing() = runBlocking {
        fixture.publish(listOf(row(MediaKind.IMAGE, 1, 3_000, 100)))
        assertEquals(
            AlbumDetails(AlbumId(volume, "Missing/"), 0, 0, 0, null, null),
            reader.details(AlbumId(volume, "Missing/")).getOrNull(),
        )
    }

    @Test fun notReadyLibraryFails() = runBlocking {
        assertEquals(AlbumReaderFailure.NOT_READY, reader.details(AlbumId(volume, camera)).leftOrNull())
    }

    private fun row(kind: MediaKind, id: Long, instant: Long, size: Long) =
        fixture.staged(volume, kind, id, instant, id).copy(relativePath = camera, size = size)

    private fun key(kind: MediaKind, id: Long) = requireNotNull(MediaKey.create(volume, kind, id).getOrNull())
}
