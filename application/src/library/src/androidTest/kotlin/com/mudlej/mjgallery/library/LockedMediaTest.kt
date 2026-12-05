package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.ShareLock
import com.mudlej.mjgallery.domain.media.TimelinePosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LockedMediaTest {
    private val volume = "external_primary"
    private val trip = "Pictures/Trip/"
    private val day = "Pictures/Trip/Day 1/"
    private val tripod = "Pictures/Tripod/"

    @Test fun aLockShowsOnlyItsOwnVisibleItemsNewestFirst() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val paths = mapOf(1L to trip, 2L to trip, 3L to day, 4L to tripod, 5L to tripod, 6L to trip)
            fixture.publish(paths.map { (id, path) -> fixture.staged(volume, MediaKind.IMAGE, id, id * 1000, id).copy(relativePath = path) })
            RoomHiddenMedia(fixture.database) {}.hide(listOf(key(6)))

            assertEquals(listOf(5L, 3L, 1L), read(fixture, ShareLock.Items(listOf(key(1), key(5), key(3), key(6), key(99), key(1)))))
            assertEquals(listOf(2L, 1L), read(fixture, ShareLock.Album(AlbumId(volume, trip))))
            assertEquals(listOf(3L, 2L, 1L), read(fixture, ShareLock.Folder(FolderId(volume, trip))))
            assertEquals(listOf(5L, 4L), read(fixture, ShareLock.Folder(FolderId(volume, tripod))))
            assertEquals(emptyList<Long>(), read(fixture, null))
        } finally { fixture.close() }
    }

    @Test fun theViewerPagesThroughTheLockedItemsAndNothingElse() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            fixture.publish((1L..6L).map { id -> fixture.staged(volume, MediaKind.IMAGE, id, id * 1000, id).copy(relativePath = trip) })
            val viewer = RoomViewerReader(fixture.database) { ShareLock.Items(listOf(key(2), key(4), key(5))) }
            val collection = MediaCollection(MediaCollectionMembership.Locked)
            val window = withContext(Dispatchers.Main) { requireNotNull(viewer.observe(collection, position(4)).first().getOrNull()) }
            assertEquals(listOf(key(5)), window.before.map { it.key })
            assertEquals(key(4), window.current?.key)
            assertEquals(listOf(key(2)), window.after.map { it.key })
            assertEquals(1, window.ordinal)
            assertEquals(3, window.count)
            val outside = withContext(Dispatchers.Main) { requireNotNull(viewer.observe(collection, position(3)).first().getOrNull()) }
            assertNull(outside.current)
            assertEquals(outside.before.size, outside.ordinal)
            assertEquals(3, outside.count)
        } finally { fixture.close() }
    }

    private suspend fun read(fixture: TimelineReaderRoomFixture, lock: ShareLock?) =
        requireNotNull(readLocked(fixture.database, lock).getOrNull()).map { it.key.mediaStoreId }

    private fun position(id: Long) = TimelinePosition(id * 1000, id, key(id))
    private fun key(id: Long) = requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, id).getOrNull())
}
