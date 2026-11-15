package com.mudlej.mjgallery.library

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.OrderedMediaSql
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
            override suspend fun albumDays(album: AlbumId, timeZoneId: String, field: MediaSortField) = actual.albumDays(album, timeZoneId, field).also {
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

    @Test fun oldestFirstMirrorsEveryTargetOrdinalAndDayOfTheSameAlbum() = runBlocking {
        val day = 86_400_000L
        publish(
            *Array(5) { row(TRIPS, it + 1L, 12 * day + 1_000 - it) },
            *Array(3) { row(TRIPS, it + 10L, 11 * day + 1_000 - it) },
            *Array(2) { row(TRIPS, it + 20L, 10 * day + 1_000 - it) },
            row("Pictures/Other/", 99, 5 * day),
        )
        val albums = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)
        val reader = AlbumTimelineReader(AlbumId("external_primary", TRIPS), albums, albums)
        val newest = reader.open(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"), TimelineTarget.Start).getOrNull()!!
        val query = TimelineQuery(TimelineDirection.OLDEST_FIRST, "UTC")
        val opened = reader.open(query, TimelineTarget.Start).getOrNull()!!

        assertEquals(query, opened.snapshot.query)
        assertEquals(newest.initialItems.map { it.media.key }.reversed(), opened.initialItems.map { it.media.key })
        assertEquals((0..9).toList(), opened.initialItems.map { it.globalOrdinal })
        assertEquals(listOf(0, 2, 5), opened.initialItems.filter { it.startsEpochDay }.map { it.globalOrdinal })
        assertEquals(listOf(10L, 11L, 12L), opened.initialItems.map { it.epochDay }.distinct())
        val days = reader.prepareNavigation(query).getOrNull()!!
        assertEquals(listOf(10L, 11L, 12L), (0 until days.size).map(days::epochDay))

        suspend fun resolved(target: TimelineTarget) = reader.open(query, target).getOrNull()!!.resolvedTarget!!
        assertEquals(0, resolved(TimelineTarget.Start).globalOrdinal)
        assertEquals(21L, resolved(TimelineTarget.Start).position.key.mediaStoreId)
        assertEquals(9, resolved(TimelineTarget.End).globalOrdinal)
        assertEquals(1L, resolved(TimelineTarget.End).position.key.mediaStoreId)
        assertEquals(4, resolved(TimelineTarget.Fraction(0.5)).globalOrdinal)
        assertEquals(0, resolved(TimelineTarget.Date(10)).globalOrdinal)
        assertEquals(2, resolved(TimelineTarget.Date(11)).globalOrdinal)
        assertEquals(5, resolved(TimelineTarget.Date(12)).globalOrdinal)
        val seventh = resolved(TimelineTarget.Ordinal(7, opened.snapshot))
        assertEquals(7, seventh.globalOrdinal)
        assertEquals(opened.initialItems[7].position, seventh.position)

        val exact = opened.initialItems[6].position
        assertEquals(6, resolved(TimelineTarget.Media(exact.key, exact)).globalOrdinal)
        val gone = exact.copy(key = com.mudlej.mjgallery.domain.media.MediaKey.create("external_primary", MediaKind.IMAGE, 500).getOrNull()!!)
        val nextShown = resolved(TimelineTarget.Media(gone.key, gone))
        assertEquals(7, nextShown.globalOrdinal)
        assertEquals(opened.initialItems[7].position, nextShown.position)
        val afterEverything = gone.copy(timelineInstant = 20 * day)
        assertEquals(9, resolved(TimelineTarget.Media(afterEverything.key, afterEverything)).globalOrdinal)
        assertEquals(TimelineReaderFailure.STALE_GENERATION,
            reader.open(query, TimelineTarget.Ordinal(7, newest.snapshot)).leftOrNull())
        val beforeEverything = gone.copy(timelineInstant = day)
        assertEquals(0, resolved(TimelineTarget.Media(beforeEverything.key, beforeEverything)).globalOrdinal)

        val fourth = opened.initialItems[6].position
        val first = opened.initialItems[9].position
        assertEquals(listOf(4L, 1L), listOf(fourth, first).map { it.key.mediaStoreId })
        publish(
            *listOf(1, 2, 4).map { row(TRIPS, it + 1L, 12 * day + 1_000 - it) }.toTypedArray(),
            *Array(3) { row(TRIPS, it + 10L, 11 * day + 1_000 - it) },
            *Array(2) { row(TRIPS, it + 20L, 10 * day + 1_000 - it) },
        )
        suspend fun survivor(direction: TimelineDirection, removed: com.mudlej.mjgallery.domain.media.TimelinePosition) =
            reader.open(TimelineQuery(direction, "UTC"), TimelineTarget.Media(removed.key, removed)).getOrNull()!!.resolvedTarget!!
        assertEquals(8, reader.open(query, TimelineTarget.Start).getOrNull()!!.itemCount)
        assertEquals(3L to 6, survivor(TimelineDirection.OLDEST_FIRST, fourth).let { it.position.key.mediaStoreId to it.globalOrdinal })
        assertEquals(2L to 7, survivor(TimelineDirection.OLDEST_FIRST, first).let { it.position.key.mediaStoreId to it.globalOrdinal })
        assertEquals(5L to 2, survivor(TimelineDirection.NEWEST_FIRST, fourth).let { it.position.key.mediaStoreId to it.globalOrdinal })
        assertEquals(2L to 0, survivor(TimelineDirection.NEWEST_FIRST, first).let { it.position.key.mediaStoreId to it.globalOrdinal })
    }

    @Test fun oldestFirstPagesBothWaysAsTheExactReverseWithOrdinalsDayStartsAndNeighbors() = runBlocking {
        val day = 86_400_000L
        publish(
            *Array(200) { index ->
                val id = index + 1L
                row(TRIPS, id, (10 + index / 7) * day + (index % 7 / 3) * 1_000L).copy(dateAdded = id / 2)
            },
            *Array(40) { row("Pictures/Other/", 1_000L + it, (12 + it) * day) },
        )
        val album = AlbumId("external_primary", TRIPS)
        val dao = database.albumDao()
        val snapshot = dao.presentationSnapshot()!!
        suspend fun all(direction: TimelineDirection): List<com.mudlej.mjgallery.domain.media.TimelinePageItem> {
            val content = AlbumContentRows(dao, database.orderedMediaDao(), album, snapshot.presentationRevision, direction)
            val start = content.atOrdinal(100)!!
            val source = AlbumContentPagingSource(dao, content, MediaSortField.DATE_TAKEN, "UTC", snapshot, 200)
            val middle = source.load(PagingSource.LoadParams.Refresh(
                AlbumPageKey(start.position, 100, snapshot.presentationRevision), 60, false)) as PagingSource.LoadResult.Page
            assertEquals(60, middle.data.size)
            assertEquals(middle.data.first().globalOrdinal, middle.itemsBefore)
            assertEquals(199 - middle.data.last().globalOrdinal, middle.itemsAfter)
            val items = middle.data.toMutableList()
            var next = middle.nextKey
            while (next != null) {
                val page = source.load(PagingSource.LoadParams.Append(next, 60, false)) as PagingSource.LoadResult.Page
                items += page.data
                next = page.nextKey
            }
            var previous = middle.prevKey
            while (previous != null) {
                val page = source.load(PagingSource.LoadParams.Prepend(previous, 60, false)) as PagingSource.LoadResult.Page
                items.addAll(0, page.data)
                previous = page.prevKey
            }
            return items
        }
        val newest = all(TimelineDirection.NEWEST_FIRST)
        val oldest = all(TimelineDirection.OLDEST_FIRST)

        assertEquals(200, oldest.size)
        assertEquals(newest.map { it.position }.reversed(), oldest.map { it.position })
        assertEquals((0 until 200).toList(), oldest.map { it.globalOrdinal })
        assertEquals(oldest.map { it.position }.sortedWith(com.mudlej.mjgallery.domain.media.OldestTimelinePositionComparator),
            oldest.map { it.position })
        assertEquals(oldest.indices.map { it == 0 || oldest[it].epochDay != oldest[it - 1].epochDay }, oldest.map { it.startsEpochDay })

        val albums = RoomAlbumReader(database, dao, Dispatchers.IO)
        val revision = snapshot.presentationRevision
        assertEquals(oldest.take(60).map { it.media }, albums.firstPage(album, revision, TimelineDirection.OLDEST_FIRST).getOrNull())
        assertEquals(newest.take(60).map { it.media }, albums.firstPage(album, revision).getOrNull())
        assertEquals(oldest.subList(101, 106).map { it.media }, albums.neighbors(album, revision, oldest[100].position,
            PreviewNeighborSide.NEXT, 5, TimelineDirection.OLDEST_FIRST).getOrNull())
        assertEquals(oldest.subList(95, 100).reversed().map { it.media }, albums.neighbors(album, revision, oldest[100].position,
            PreviewNeighborSide.PREVIOUS, 5, TimelineDirection.OLDEST_FIRST).getOrNull())
        val reader = AlbumTimelineReader(album, albums, albums)
        val generation = reader.open(TimelineQuery(TimelineDirection.OLDEST_FIRST, "UTC"), TimelineTarget.Fraction(1.0)).getOrNull()!!
        assertEquals(199, generation.resolvedTarget!!.globalOrdinal)
        assertEquals(oldest.takeLast(60), generation.initialItems)
    }

    @Test fun oldestFirstContentQueriesWalkTheAlbumIndexWithoutSorting() = runBlocking {
        publish(*Array(50) { row(TRIPS, it + 1L, it * 1_000L) })
        val revision = database.albumDao().presentationSnapshot()!!.presentationRevision
        val sql = OrderedMediaSql(MediaScope("external_primary", TRIPS), MediaSortField.DATE_TAKEN, TimelineDirection.OLDEST_FIRST, revision)
        val anchor = TimelinePosition(5_000, 6, MediaKey.create("external_primary", MediaKind.IMAGE, 6).getOrNull()!!)
        for (query in listOf(sql.start(60), sql.atOrAfter(anchor, 60), sql.before(anchor, 60), sql.atOffset(10), sql.countBefore(anchor))) {
            val plan = database.plan(query)
            assertTrue(plan.toString(), plan.any { "index_media_item_active_album" in it })
            assertTrue(plan.toString(), plan.none { "TEMP B-TREE" in it })
        }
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
