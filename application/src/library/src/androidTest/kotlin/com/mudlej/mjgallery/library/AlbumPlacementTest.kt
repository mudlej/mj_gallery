package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.mediaNameSortKey
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumPlacementTest {
    private val primary = "external_primary"
    private val camera = "DCIM/Camera/"
    private val private = "Pictures/Private/"
    private val sub = "Pictures/Private/Sub/"
    private val other = "Pictures/Other/"
    private val day = 86_400_000L

    @Test fun anItemInAVisibleAlbumReturnsThatAlbumAndItsStoredPosition(): Unit = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val rows = seedRows()
            fixture.publish(rows)
            val placement = RoomAlbumPlacement(fixture.database)
            val item = rows.single { it.mediaStoreId == 2L }
            val key = key(primary, 2)
            val expected = AlbumPlace(
                AlbumId(primary, camera),
                TimelinePosition(item.timelineInstant, item.dateAdded, key, item.size, mediaNameSortKey(item.displayName)),
            )
            assertEquals(expected, placement.find(key))
        } finally { fixture.close() }
    }

    @Test fun anItemOfAHiddenAlbumReturnsNull(): Unit = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            fixture.publish(seedRows())
            val placement = RoomAlbumPlacement(fixture.database)
            val hidden = RoomHiddenMedia(fixture.database, Int.MAX_VALUE) {}
            val album = AlbumId(primary, private)
            assertEquals(4, hidden.hideAlbum(album))
            assertNull(placement.find(key(primary, 5)))
            assertEquals(AlbumId(primary, camera), placement.find(key(primary, 2))?.album)
        } finally { fixture.close() }
    }

    @Test fun aKeyThatIsNotInTheLibraryReturnsNull(): Unit = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            fixture.publish(seedRows())
            val placement = RoomAlbumPlacement(fixture.database)
            assertNull(placement.find(key(primary, 9_999)))
        } finally { fixture.close() }
    }

    private fun seedRows() = (1L..11L).map { id -> row(id, when { id <= 4 -> camera; id <= 8 -> private; id <= 10 -> other; else -> sub }) }

    private fun row(id: Long, path: String) = ReconcileStagingEntity(
        runId = "fixture", volumeName = primary, kind = MediaKind.IMAGE, mediaStoreId = id, relativePath = path,
        displayName = "$id", mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0,
        timelineInstant = (id % 4) * day + id * 60_000, dateAdded = id + 100, generationModified = 1, size = id, candidateAccessEpoch = 0,
    )

    private fun key(volume: String, id: Long) = requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, id).getOrNull())
}
