package com.mudlej.mjgallery.library

import arrow.core.left
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenMediaTest {
    private val volume = "external_primary"
    private val camera = "DCIM/Camera/"
    private val other = "Pictures/Other/"

    @Test fun hiddenItemsLeaveEveryActiveSurfaceAndReturnOnUnhide() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val rows = (1L..6L).map { id ->
                fixture.staged(volume, MediaKind.IMAGE, id, id * 1000, id).copy(relativePath = if (id <= 4) camera else other)
            }
            fixture.publish(rows)
            val hidden = RoomHiddenMedia(fixture.database) {}
            assertEquals(2, hidden.hide(listOf(key(4), key(3), key(99))))
            assertState(fixture, timeline = 4, cameraCount = 2, cameraCover = 2, otherCount = 2)
            assertEquals(listOf(key(4), key(3)), withContext(Dispatchers.Main) {
                requireNotNull(hidden.observe().first().getOrNull())
            }.items.map { it.media.key })
            val viewer = RoomViewerReader(fixture.database)
            val window = withContext(Dispatchers.Main) {
                requireNotNull(viewer.observe(MediaCollection(MediaCollectionMembership.Timeline), position(5)).first().getOrNull())
            }
            assertTrue(window.after.none { it.key == key(4) || it.key == key(3) })
            val hiddenWindow = withContext(Dispatchers.Main) {
                requireNotNull(viewer.observe(MediaCollection(MediaCollectionMembership.Hidden()), position(3)).first().getOrNull())
            }
            assertEquals(listOf(key(4)), hiddenWindow.before.map { it.key })
            assertEquals(2, hiddenWindow.count)

            fixture.publish(rows)
            assertState(fixture, timeline = 4, cameraCount = 2, cameraCover = 2, otherCount = 2)

            assertEquals(1, hidden.unhide(listOf(key(4))))
            assertState(fixture, timeline = 5, cameraCount = 3, cameraCover = 4, otherCount = 2)
            assertEquals(0, hidden.unhide(listOf(key(4))))
        } finally { fixture.close() }
    }

    @Test fun aReusedIdWithADifferentAddedDateIsNotHiddenAndMissingRowsArePruned() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val rows = (1L..3L).map { id -> fixture.staged(volume, MediaKind.IMAGE, id, id * 1000, id).copy(relativePath = camera) }
            fixture.publish(rows)
            val hidden = RoomHiddenMedia(fixture.database) {}
            hidden.hide(listOf(key(2), key(3)))
            fixture.publish(listOf(rows[0], rows[1].copy(dateAdded = 50)))
            assertEquals(2, fixture.timeline.presentationSnapshot()?.itemCount)
            assertEquals(2, hidden.prune())
            assertTrue(hidden.read().getOrNull()!!.items.isEmpty())
        } finally { fixture.close() }
    }

    private suspend fun assertState(fixture: TimelineReaderRoomFixture, timeline: Int, cameraCount: Int, cameraCover: Long, otherCount: Int) {
        val snapshot = requireNotNull(fixture.timeline.presentationSnapshot())
        assertEquals(timeline, snapshot.itemCount)
        assertEquals(timeline, fixture.publication.timelineCount())
        val revision = snapshot.presentationRevision
        val albums = fixture.database.albumDao().catalogStart(revision, 10).associateBy { it.relativePath }
        assertEquals(cameraCount, albums.getValue(camera).itemCount)
        assertEquals(cameraCover, albums.getValue(camera).coverMediaStoreId)
        assertEquals(otherCount, albums.getValue(other).itemCount)
        assertEquals(cameraCount, fixture.database.albumDao().contentCount(revision, volume, camera))
        assertEquals(cameraCount, fixture.database.folderDao().directCount(revision, volume, camera))
        if (cameraCount < 4) assertNull(fixture.timeline.activeRow(revision, volume, MediaKind.IMAGE, 3))
    }

    private fun position(id: Long) = TimelinePosition(id * 1000, id, key(id))
    private fun key(id: Long) = requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, id).getOrNull())
}
