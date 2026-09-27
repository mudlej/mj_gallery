package com.mudlej.mjgallery.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumTimelineReaderTest {
    private lateinit var database: LibraryDatabase

    @Before fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
    }

    @After fun closeDatabase() = database.close()

    @Test fun albumDaysCountOnlyTheAlbumAndEveryHandleTargetResolvesInsideIt() = runBlocking {
        val day = 86_400_000L
        publish(
            *Array(5) { row(TRIPS, it + 1L, 12 * day + 1_000 - it) },
            *Array(3) { row(TRIPS, it + 10L, 11 * day + 1_000 - it) },
            *Array(2) { row(TRIPS, it + 20L, 10 * day + 1_000 - it) },
            row("Pictures/Other/", 99, 20 * day),
        )
        val albums = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)
        val reader = AlbumTimelineReader(AlbumId("external_primary", TRIPS), albums, albums)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")

        val days = reader.prepareNavigation(query).getOrNull()!!
        assertEquals(10, days.itemCount)
        assertEquals(listOf(10L, 11L, 12L), (0 until days.size).map(days::epochDay))
        assertEquals(listOf(2, 3, 5), (0 until days.size).map(days::count))
        assertEquals(10, reader.open(query, TimelineTarget.Start).getOrNull()!!.itemCount)

        suspend fun ordinal(target: TimelineTarget) = reader.open(query, target).getOrNull()!!.resolvedTarget!!.globalOrdinal
        assertEquals(0, ordinal(TimelineTarget.Start))
        assertEquals(9, ordinal(TimelineTarget.End))
        assertEquals(4, ordinal(TimelineTarget.Fraction(0.5)))
        assertEquals(5, ordinal(TimelineTarget.Date(11)))
        assertEquals(8, ordinal(TimelineTarget.Date(10)))
        val opened = reader.open(query, TimelineTarget.Start).getOrNull()!!
        assertEquals(7, reader.open(query, TimelineTarget.Ordinal(7, opened.snapshot)).getOrNull()!!.resolvedTarget!!.globalOrdinal)
        assertTrue(opened.initialItems.all { it.media.key.mediaStoreId != 99L })
    }

    @Test fun dateTargetCannotApplyAnOrdinalFromAnOlderAlbumSnapshot() = runBlocking {
        publish(row(TRIPS, 1, 10 * 86_400_000L), row(TRIPS, 2, 11 * 86_400_000L))
        val actual = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)
        val changing = object : AlbumReader by actual {
            override suspend fun albumDays(album: AlbumId, timeZoneId: String) = actual.albumDays(album, timeZoneId).also {
                publish(row(TRIPS, 1, 10 * 86_400_000L), row(TRIPS, 2, 11 * 86_400_000L), row(TRIPS, 3, 12 * 86_400_000L))
            }
        }
        val reader = AlbumTimelineReader(AlbumId("external_primary", TRIPS), changing, actual)
        assertEquals(TimelineReaderFailure.STALE_GENERATION,
            reader.open(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"), TimelineTarget.Date(10)).leftOrNull())
    }

    @Test fun emptyAlbumStillHasAnExactScopedSnapshotAndOldOrdinalsAreRejected() = runBlocking {
        publish(row("Pictures/Other/", 99, 20 * 86_400_000L))
        val actual = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)
        val reader = AlbumTimelineReader(AlbumId("external_primary", TRIPS), actual, actual)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val empty = reader.open(query, TimelineTarget.Start).getOrNull()!!
        assertEquals(0, empty.itemCount)
        assertEquals(null, empty.resolvedTarget)
        assertEquals(empty.presentationRevision, reader.prepareNavigation(query).getOrNull()!!.presentationRevision)
        publish(row(TRIPS, 1, 10 * 86_400_000L))
        val opened = reader.open(query, TimelineTarget.Start).getOrNull()!!
        publish(row(TRIPS, 1, 10 * 86_400_000L), row(TRIPS, 2, 11 * 86_400_000L))
        assertEquals(TimelineReaderFailure.STALE_GENERATION,
            reader.open(query, TimelineTarget.Ordinal(0, opened.snapshot)).leftOrNull())
    }

    private suspend fun publish(vararg rows: ReconcileStagingEntity) {
        val projection = database.libraryDao()
        val epoch = projection.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
        projection.insertStaging(rows.map { it.copy(runId = "album-timeline", candidateAccessEpoch = epoch) })
        assertTrue(projection.publishSnapshot("album-timeline", epoch,
            listOf(VolumeCheckpointEntity("external_primary", "v1", 1, true, ReconcileState.READY, epoch))))
    }

    private fun row(path: String, id: Long, instant: Long) = ReconcileStagingEntity(
        runId = "", volumeName = "external_primary", kind = MediaKind.IMAGE, mediaStoreId = id, relativePath = path,
        displayName = "$id", mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0,
        timelineInstant = instant, dateAdded = id, generationModified = 1, size = 1, candidateAccessEpoch = 0,
    )

    private companion object {
        const val TRIPS = "Pictures/Trips/"
    }
}
