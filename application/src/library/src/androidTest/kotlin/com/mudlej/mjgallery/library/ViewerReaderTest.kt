package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerReaderTest {
    @Test fun boundedMixedWindowsPreserveOrderDirectoryAndMissingAnchor() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java).build()
        try {
            val dao = db.libraryDao()
            val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
            dao.insertStaging((1L..1000L).map { id ->
                ReconcileStagingEntity(runId = "viewer", volumeName = "external_primary",
                    kind = if (id % 2L == 0L) MediaKind.IMAGE else MediaKind.VIDEO,
                    mediaStoreId = id, displayName = "$id.jpg", mimeType = "image/jpeg", width = 32, height = 32,
                    durationMillis = 0, timelineInstant = id * 1000, dateAdded = id, generationModified = 1,
                    size = 128, candidateAccessEpoch = epoch,
                    relativePath = if (id % 3L == 0L) "Pictures/Other/" else "Pictures/Test/")
            })
            assertTrue(dao.publishSnapshot("viewer", epoch,
                listOf(VolumeCheckpointEntity("external_primary", "v1", 1, true, ReconcileState.READY, epoch))))
            val reader = RoomViewerReader(db)
            val anchor = TimelinePosition(500_000, 500, MediaKey.create("external_primary", MediaKind.IMAGE, 500).getOrNull()!!)
            val all = MediaCollection(MediaCollectionMembership.Timeline)
            val window = reader.observe(all, anchor).first().getOrNull()!!
            assertEquals(1000, window.count)
            assertEquals(500, window.ordinal)
            assertEquals(12, window.before.size)
            assertEquals((512L downTo 501L).toList(), window.before.map { it.key.mediaStoreId })
            assertEquals((499L downTo 488L).toList(), window.after.map { it.key.mediaStoreId })
            val reverse = reader.observe(all.copy(direction = TimelineDirection.OLDEST_FIRST), anchor).first().getOrNull()!!
            assertEquals(499, reverse.ordinal)
            assertEquals(window.after.reversed(), reverse.before)
            assertEquals(window.before.reversed(), reverse.after)
            val directory = MediaCollection(MediaCollectionMembership.Folder(
                FolderId("external_primary", "Pictures/Test/")))
            val folder = reader.observe(directory, anchor).first().getOrNull()!!
            assertTrue((folder.before + folder.after).none { it.key.mediaStoreId % 3L == 0L })
            assertEquals(window.current, folder.current)
            val album = reader.observe(MediaCollection(MediaCollectionMembership.Album(
                AlbumId("external_primary", "Pictures/Test/"))), anchor).first().getOrNull()!!
            assertEquals(folder, album)
            val oldestFolder = reader.observe(directory.copy(direction = TimelineDirection.OLDEST_FIRST), anchor).first().getOrNull()!!
            assertEquals(folder.count - 1 - folder.ordinal, oldestFolder.ordinal)
            assertEquals(folder.current, oldestFolder.current)
            assertEquals(folder.after.reversed(), oldestFolder.before)
            assertEquals(folder.before.reversed(), oldestFolder.after)
            assertEquals((488L..499L).filter { it % 3L != 0L }, oldestFolder.before.map { it.key.mediaStoreId }.takeLast(8))
            assertEquals(oldestFolder, reader.observe(MediaCollection(MediaCollectionMembership.Album(
                AlbumId("external_primary", "Pictures/Test/")), TimelineDirection.OLDEST_FIRST), anchor).first().getOrNull())
            val oldestMissing = reader.observe(directory.copy(direction = TimelineDirection.OLDEST_FIRST),
                anchor.copy(key = MediaKey.create("external_primary", MediaKind.IMAGE, 1001).getOrNull()!!)).first().getOrNull()!!
            assertNull(oldestMissing.current)
            assertEquals(oldestFolder.ordinal + 1, oldestMissing.ordinal)
            val absent = anchor.copy(key = MediaKey.create("external_primary", MediaKind.IMAGE, 1001).getOrNull()!!)
            val missing = reader.observe(all, absent).first().getOrNull()!!
            assertNull(missing.current)
            assertTrue(missing.before.isNotEmpty() && missing.after.isNotEmpty())
            val search = reader.observe(MediaCollection(MediaCollectionMembership.Search("50")), anchor).first().getOrNull()!!
            val matches = (1000L downTo 1L).filter { it.toString().contains("50") }
            assertEquals(matches.size, search.count)
            assertEquals(matches.indexOf(500L), search.ordinal)
            assertEquals(500L, search.current?.key?.mediaStoreId)
            assertEquals(matches.take(matches.indexOf(500L)).takeLast(12), search.before.map { it.key.mediaStoreId })
            assertEquals(matches.drop(matches.indexOf(500L) + 1).take(12), search.after.map { it.key.mediaStoreId })
            val elsewhere = reader.observe(MediaCollection(MediaCollectionMembership.Search("7")), anchor).first().getOrNull()!!
            assertNull(elsewhere.current)
            assertEquals((1000L downTo 501L).count { it.toString().contains("7") }, elsewhere.ordinal)
            dao.beginScopeReplacement(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED))
            assertTrue(reader.observe(all, anchor).first().isLeft())
            assertTrue(reader.observe(MediaCollection(MediaCollectionMembership.Search("50")), anchor).first().isLeft())
        } finally { db.close() }
    }

    @Test fun folderRootIncludesOnlyNullAndEmptyPathsWhileAlbumsRemainExact() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java).build()
        try {
            val dao = db.libraryDao()
            val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
            fun row(id: Long, path: String?, volume: String = "external_primary") = ReconcileStagingEntity(
                runId = "root-viewer", volumeName = volume, kind = MediaKind.IMAGE, mediaStoreId = id,
                relativePath = path, displayName = "$id.jpg", mimeType = "image/jpeg", width = 32, height = 32,
                durationMillis = 0, timelineInstant = id * 1000, dateAdded = id, generationModified = 1,
                size = 128, candidateAccessEpoch = epoch,
            )
            dao.insertStaging(listOf(row(1, null), row(2, ""), row(3, "Pictures/"), row(4, null, "card")))
            assertTrue(dao.publishSnapshot("root-viewer", epoch, listOf("external_primary", "card").map {
                VolumeCheckpointEntity(it, "v1", 1, true, ReconcileState.READY, epoch)
            }))
            val reader = RoomViewerReader(db)
            val anchor = TimelinePosition(2_000, 2,
                MediaKey.create("external_primary", MediaKind.IMAGE, 2).getOrNull()!!)

            val root = reader.observe(MediaCollection(MediaCollectionMembership.Folder(
                FolderId("external_primary", ""))), anchor).first().getOrNull()!!
            assertEquals(2, root.count)
            assertEquals(setOf(1L, 2L), (root.before + listOfNotNull(root.current) + root.after)
                .mapTo(mutableSetOf()) { it.key.mediaStoreId })

            val album = reader.observe(MediaCollection(MediaCollectionMembership.Album(
                AlbumId("external_primary", ""))), anchor).first().getOrNull()!!
            assertEquals(1, album.count)
            assertEquals(2L, album.current?.key?.mediaStoreId)

            val nested = reader.observe(MediaCollection(MediaCollectionMembership.Folder(
                FolderId("external_primary", "Pictures/"))), anchor).first().getOrNull()!!
            assertEquals(1, nested.count)
            assertNull(nested.current)
            assertEquals(listOf(3L), (nested.before + nested.after).map { it.key.mediaStoreId })
        } finally {
            db.close()
        }
    }

    @Test fun mappedDatabaseFailureBecomesLeftAndUnknownFailureStillThrows() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java).build()
        try {
            val anchor = TimelinePosition(1, 1, MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!)
            val locked = MediaCollection(MediaCollectionMembership.Locked)
            val busy = RoomViewerReader(db) { throw SQLiteDatabaseLockedException("locked") }
            assertEquals(TimelineReaderFailure.DATABASE_BUSY, busy.observe(locked, anchor).first().leftOrNull())
            val defect = RoomViewerReader(db) { throw SQLiteException("bad sql") }
            assertThrows(SQLiteException::class.java) { runBlocking { defect.observe(locked, anchor).first() } }
            Unit
        } finally {
            db.close()
        }
    }
}
