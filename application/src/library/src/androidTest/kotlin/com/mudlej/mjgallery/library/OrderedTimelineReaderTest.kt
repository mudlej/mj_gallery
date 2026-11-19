package com.mudlej.mjgallery.library

import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.mediaPositionComparator
import com.mudlej.mjgallery.domain.media.sectionDay
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.OrderedMediaSql
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrderedTimelineReaderTest {
    private lateinit var database: LibraryDatabase
    private val rows = (1L..170L).map { id -> row(if (id % 9 == 0L) "card" else VOLUME, id) }

    @Before fun create(): Unit = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
        dao.insertStaging(rows.map { it.copy(candidateAccessEpoch = epoch) })
        assertTrue(dao.publishSnapshot("timeline", epoch, listOf(VOLUME, "card").map {
            VolumeCheckpointEntity(it, "v1", 1, true, ReconcileState.READY, epoch)
        }))
        assertEquals(HIDDEN.size, RoomHiddenMedia(database) {}.hide(rows.filter { it.mediaStoreId in HIDDEN }.map { position(it).key }))
    }

    @After fun close() = database.close()

    @Test fun everyPageDayAndTargetFollowsDateAddedWithoutAlbumMetadata(): Unit = runBlocking {
        database.openHelper.writableDatabase.execSQL("UPDATE access_state SET albumMetadataReady = 0")
        val reader = SortRoutingTimelineReader(RoomTimelineReader(database, database.timelineDao()),
            OrderedTimelineReader(database, Dispatchers.IO))
        val zone = ZoneId.of("UTC")
        for (direction in TimelineDirection.entries) {
            val query = TimelineQuery(direction, "UTC", MediaSortField.DATE_ADDED)
            val expected = rows.filter { it.mediaStoreId !in HIDDEN }.map(::position).sortedWith(mediaPositionComparator(MediaSortField.DATE_ADDED, direction))
            val generation = reader.open(query, TimelineTarget.Start).getOrNull()!!
            val total = expected.size
            assertEquals(total, generation.itemCount)
            val snapshot = database.timelineDao().presentationSnapshot()!!
            val content = OrderedMediaRows(database.orderedMediaDao(), MediaScope.TIMELINE, MediaSortField.DATE_ADDED, direction,
                snapshot.presentationRevision)
            val source = AlbumContentPagingSource(database.albumDao(), content, MediaSortField.DATE_ADDED, "UTC", snapshot, total,
                albumMetadata = false)
            val items = generation.initialItems.toMutableList<TimelinePageItem>()
            while (items.size < total) {
                val last = items.last()
                items += (source.load(PagingSource.LoadParams.Append(AlbumPageKey(last.position, last.globalOrdinal,
                    last.presentationRevision), 60, false)) as PagingSource.LoadResult.Page).data
            }
            assertEquals("$direction", expected.map { it.key }, items.map { it.media.key })
            items.forEachIndexed { index, item ->
                assertEquals(MediaSortField.DATE_ADDED.sectionDay(item.position, zone), item.epochDay)
                assertEquals(index == 0 || items[index - 1].epochDay != item.epochDay, item.startsEpochDay)
            }
            val days = reader.prepareNavigation(query).getOrNull()!!
            val grouping = items.groupingBy { it.epochDay }.eachCount().toSortedMap()
            assertEquals(grouping.keys.toList(), (0 until days.size).map(days::epochDay))
            assertEquals(grouping.values.toList(), (0 until days.size).map(days::count))

            suspend fun ordinal(target: TimelineTarget) = reader.open(query, target).getOrNull()!!.resolvedTarget!!.globalOrdinal
            assertEquals(97, ordinal(TimelineTarget.Media(items[97].media.key, items[97].position)))
            assertEquals(total - 1, ordinal(TimelineTarget.End))
            assertEquals(total - 1, ordinal(TimelineTarget.Fraction(1.0)))
            assertEquals(121, ordinal(TimelineTarget.Ordinal(121, generation.snapshot)))
            val day = items[130].epochDay
            assertEquals(items.indexOfFirst { it.epochDay == day }, ordinal(TimelineTarget.Date(day)))
            val missing = items[60].position.copy(key = MediaKey.create(VOLUME, MediaKind.IMAGE, 9_999).getOrNull()!!)
            assertEquals(expected.count { mediaPositionComparator(MediaSortField.DATE_ADDED, direction).compare(it, missing) < 0 },
                ordinal(TimelineTarget.Media(missing.key, missing)))
            assertEquals(items.subList(98, 103).map { it.media }, reader.neighbors(query, snapshot.presentationRevision,
                items[97].position, PreviewNeighborSide.NEXT, 5).getOrNull())

            val viewer = RoomViewerReader(database)
            val collection = MediaCollection(MediaCollectionMembership.Timeline, direction, MediaSortField.DATE_ADDED)
            for (index in listOf(0, 13, 97, total - 1)) {
                val window = viewer.observe(collection, items[index].position).first().getOrNull()!!
                assertEquals(index, window.ordinal)
                assertEquals(total, window.count)
                assertEquals(items.subList(maxOf(0, index - 12), index).map { it.media.key }, window.before.map { it.key })
                assertEquals(items.subList(index + 1, minOf(total, index + 13)).map { it.media.key }, window.after.map { it.key })
            }
            val gone = viewer.observe(collection, missing).first().getOrNull()!!
            assertNull(gone.current)
            val start = RoomStartupPreviewWarmupReader(database, Dispatchers.IO).timelineStart(query, snapshot.presentationRevision, 7)
            assertEquals(items.take(7).map { it.media }, start.getOrNull())
        }
    }

    @Test fun dateTakenStillRoutesToTheTimelineReaderAndDateAddedReadsItsIndexWithoutSorting(): Unit = runBlocking {
        val taken = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val routed = SortRoutingTimelineReader(RoomTimelineReader(database, database.timelineDao()),
            OrderedTimelineReader(database, Dispatchers.IO)).open(taken).getOrNull()!!
        val direct = RoomTimelineReader(database, database.timelineDao()).open(taken).getOrNull()!!
        assertEquals(direct.initialItems, routed.initialItems)
        val revision = database.timelineDao().presentationSnapshot()!!.presentationRevision
        val anchor = position(rows[40])
        for (direction in TimelineDirection.entries) {
            val sql = OrderedMediaSql(MediaScope.TIMELINE, MediaSortField.DATE_ADDED, direction, revision)
            for (query in listOf(sql.start(60), sql.end(60), sql.after(anchor, 60), sql.before(anchor, 60), sql.atOrAfter(anchor, 60),
                    sql.atOffset(100), sql.countBefore(anchor))) {
                val plan = database.plan(query)
                assertTrue("$direction $plan", plan.any { "index_media_item_timeline_added" in it })
                assertTrue("$direction $plan", plan.none { "TEMP B-TREE" in it || it.startsWith("SCAN m") })
            }
        }
    }

    @Test fun anOrderOtherThanDateAddedIsAFailureNotACrash(): Unit = runBlocking {
        val reader = OrderedTimelineReader(database, Dispatchers.IO)
        for (field in listOf(MediaSortField.NAME, MediaSortField.SIZE, MediaSortField.DATE_TAKEN)) {
            val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC", field)
            assertEquals(TimelineReaderFailure.UNSUPPORTED_DATE_ORDER, reader.open(query, TimelineTarget.Start).leftOrNull())
            assertEquals(TimelineReaderFailure.UNSUPPORTED_DATE_ORDER, reader.prepareNavigation(query).leftOrNull())
            val revision = database.timelineDao().presentationSnapshot()!!.presentationRevision
            assertEquals(TimelineReaderFailure.UNSUPPORTED_DATE_ORDER, reader.neighbors(query, revision, position(rows[3]),
                PreviewNeighborSide.NEXT, 5).leftOrNull())
        }
        assertTrue(reader.open(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC", MediaSortField.DATE_ADDED)).isRight())
        assertEquals(TimelineReaderFailure.UNSUPPORTED_DATE_ORDER, reader.prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST,
            "UTC", MediaSortField.NAME)).leftOrNull())
    }

    private fun position(row: ReconcileStagingEntity) = TimelinePosition(row.timelineInstant, row.dateAdded,
        MediaKey.create(row.volumeName, row.kind, row.mediaStoreId).getOrNull()!!)

    private fun row(volume: String, id: Long) = ReconcileStagingEntity(
        runId = "timeline", volumeName = volume, kind = if (id % 2 == 0L) MediaKind.IMAGE else MediaKind.VIDEO, mediaStoreId = id,
        relativePath = "Pictures/A${id % 4}/", displayName = "IMG_$id.jpg", mimeType = "image/jpeg", width = 1, height = 1,
        durationMillis = 0, timelineInstant = (id % 7) * 3_600_000L * 20, dateAdded = (id % 6) * 86_400L + id % 3,
        generationModified = 1, size = id, candidateAccessEpoch = 0,
    )

    private companion object {
        const val VOLUME = "external_primary"
        val HIDDEN = setOf(40L, 41L, 45L)
    }
}
