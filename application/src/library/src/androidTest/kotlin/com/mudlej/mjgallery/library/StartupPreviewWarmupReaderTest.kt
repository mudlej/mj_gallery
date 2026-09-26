package com.mudlej.mjgallery.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupPreviewWarmupReaderTest {
    @Test fun coversOnEveryVolumeAndTheTimelineStartAreBoundedAndRevisionFenced() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
        try {
            val dao = db.libraryDao()
            val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
            val primary = (1L..30L).map { row(epoch, it, "Pictures/Album$it/") } +
                row(epoch, 100, "DCIM/Camera/") + row(epoch, 101, "Download/")
            dao.insertStaging(primary + row(epoch, 1, "Trips/").copy(volumeName = "card"))
            dao.publishSnapshot("covers", epoch, listOf("external_primary", "card").map {
                VolumeCheckpointEntity(it, "v1", 1, true, ReconcileState.READY, epoch)
            })
            val revision = db.albumDao().presentationSnapshot()!!.presentationRevision
            val reader = RoomStartupPreviewWarmupReader(db, Dispatchers.IO)

            val albums = reader.albumCovers(revision, 1_000).getOrNull()!!
            assertEquals(db.albumDao().catalogCount(revision), albums.size)
            assertEquals(33, albums.size)
            assertEquals(10, reader.albumCovers(revision, 10).getOrNull()!!.size)

            val folders = reader.rootFolderCovers(revision, "en", "UTC", 1_000).getOrNull()!!
            assertEquals(setOf("external_primary:100", "external_primary:101", "external_primary:30", "card:1"),
                folders.map { "${it.key.volumeName}:${it.key.mediaStoreId}" }.toSet())
            assertEquals(2, reader.rootFolderCovers(revision, "en", "UTC", 2).getOrNull()!!.size)

            assertEquals(TimelineReaderFailure.STALE_GENERATION, reader.albumCovers(revision - 1, 10).leftOrNull())
            assertEquals(TimelineReaderFailure.STALE_GENERATION,
                reader.rootFolderCovers(revision + 1, "en", "UTC", 10).leftOrNull())

            val newest = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
            assertEquals(listOf(101L, 100L, 30L), reader.timelineStart(newest, revision, 3).getOrNull()!!.map { it.key.mediaStoreId })
            assertEquals(TimelineReaderFailure.STALE_GENERATION, reader.timelineStart(newest, revision + 1, 3).leftOrNull())
        } finally { db.close() }
    }

    private fun row(epoch: Long, id: Long, path: String) = ReconcileStagingEntity(
        runId = "covers", volumeName = "external_primary", kind = MediaKind.IMAGE, mediaStoreId = id,
        relativePath = path, displayName = "$id.jpg", mimeType = "image/jpeg", width = 32, height = 32,
        durationMillis = 0, timelineInstant = id * 1000, dateAdded = id, generationModified = 1,
        size = 128, candidateAccessEpoch = epoch,
    )
}
