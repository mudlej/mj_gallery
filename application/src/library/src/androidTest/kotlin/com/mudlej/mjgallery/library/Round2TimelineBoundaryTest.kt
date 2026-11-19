package com.mudlej.mjgallery.library

import android.content.Context
import android.os.Looper
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.LOCAL_CAPTURE_ZONE
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.LibraryProjectionDao
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.TimelineDao
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Round2TimelineBoundaryTest {
    private lateinit var database: LibraryDatabase
    private lateinit var publication: LibraryProjectionDao
    private lateinit var dao: TimelineDao

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LibraryDatabase::class.java,
        ).build()
        publication = database.libraryDao()
        dao = database.timelineDao()
    }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun sparseSeekResolvesZeroStrideEdgesAndLastInBothDirections() = runTest {
        publish((1L..1_025L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) })
        val reader = RoomTimelineReader(database, dao)
        val newest = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val oldest = TimelineQuery(TimelineDirection.OLDEST_FIRST, "UTC")

        assertTarget(reader, newest, displayOrdinal = 0, expectedId = 1_025)
        assertTarget(reader, newest, displayOrdinal = 511, expectedId = 514)
        assertTarget(reader, newest, displayOrdinal = 512, expectedId = 513)
        assertTarget(reader, newest, displayOrdinal = 1_024, expectedId = 1)
        assertTarget(reader, oldest, displayOrdinal = 0, expectedId = 1)
        assertTarget(reader, oldest, displayOrdinal = 511, expectedId = 512)
        assertTarget(reader, oldest, displayOrdinal = 512, expectedId = 513)
        assertTarget(reader, oldest, displayOrdinal = 1_024, expectedId = 1_025)
        assertEquals(3, anchorCount())
    }

    @Test
    fun everyMixedTupleTransitionCanBeAPageBoundaryInBothDirections() = runTest {
        publish(
            listOf(
                staged("b", MediaKind.IMAGE, Long.MAX_VALUE, 10, 8),
                staged("z", MediaKind.VIDEO, 1, 11, 7),
                staged("z", MediaKind.VIDEO, 2, 10, 9),
                staged("a", MediaKind.VIDEO, 3, 10, 8),
                staged("a", MediaKind.IMAGE, 4, 10, 8),
                staged("a", MediaKind.IMAGE, Long.MAX_VALUE, 10, 8),
            ),
        )

        val newest = loadAll(TimelineDirection.NEWEST_FIRST, loadSize = 1)
        val oldest = loadAll(TimelineDirection.OLDEST_FIRST, loadSize = 1)

        assertEquals(
            listOf(
                "z:VIDEO:1",
                "z:VIDEO:2",
                "a:IMAGE:${Long.MAX_VALUE}",
                "a:IMAGE:4",
                "a:VIDEO:3",
                "b:IMAGE:${Long.MAX_VALUE}",
            ),
            newest.map(::identity),
        )
        assertEquals(newest.asReversed().map(::identity), oldest.map(::identity))
        assertEquals((0..5).toList(), newest.map(TimelinePageItem::globalOrdinal))
        assertEquals((0..5).toList(), oldest.map(TimelinePageItem::globalOrdinal))
        assertEquals(6, newest.map { item -> item.media.key }.toSet().size)
        assertEquals(6, oldest.map { item -> item.media.key }.toSet().size)
    }

    @Test
    fun removedMediaChoosesDisplaySuccessorBeforePredecessorInEachDirection() = runTest {
        publish(
            listOf(
                staged("external_primary", MediaKind.IMAGE, 3, 30, 30),
                staged("external_primary", MediaKind.IMAGE, 2, 20, 20),
                staged("external_primary", MediaKind.IMAGE, 1, 10, 10),
            ),
        )
        val reader = RoomTimelineReader(database, dao)
        val missing = key("external_primary", MediaKind.IMAGE, 99)
        val fallback = TimelinePosition(25, 25, missing)

        val newest = requireNotNull(
            reader.open(
                TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
                TimelineTarget.Media(missing, fallback),
            ).getOrNull(),
        )
        val oldest = requireNotNull(
            reader.open(
                TimelineQuery(TimelineDirection.OLDEST_FIRST, "UTC"),
                TimelineTarget.Media(missing, fallback),
            ).getOrNull(),
        )

        assertEquals(2L, newest.resolvedTarget?.position?.key?.mediaStoreId)
        assertEquals(1, newest.resolvedTarget?.globalOrdinal)
        assertEquals(3L, oldest.resolvedTarget?.position?.key?.mediaStoreId)
        assertEquals(2, oldest.resolvedTarget?.globalOrdinal)
        suspend fun oldestSurvivor(instant: Long) = requireNotNull(
            reader.open(
                TimelineQuery(TimelineDirection.OLDEST_FIRST, "UTC"),
                TimelineTarget.Media(missing, TimelinePosition(instant, instant, missing)),
            ).getOrNull()?.resolvedTarget,
        ).let { it.position.key.mediaStoreId to it.globalOrdinal }
        assertEquals(1L to 0, oldestSurvivor(5))
        assertEquals(2L to 1, oldestSurvivor(15))
        assertEquals(3L to 2, oldestSurvivor(99))
    }

    @Test
    fun dateSeekUsesLocalDayAcrossDstAndDirectionWithoutChangingChronology() = runTest {
        val zone = ZoneId.of("America/New_York")
        val dstDate = LocalDate.of(2026, 3, 8)
        val previous = dstDate.minusDays(1).atTime(23, 30).atZone(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli()
        val early = dstDate.atTime(1, 30).atZone(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli()
        val late = dstDate.atTime(3, 30).atZone(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli()
        val next = dstDate.plusDays(1).atTime(0, 30).atZone(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli()
        publish(
            listOf(
                staged("external_primary", MediaKind.IMAGE, 4, next, 4),
                staged("external_primary", MediaKind.IMAGE, 3, late, 3),
                staged("external_primary", MediaKind.IMAGE, 2, early, 2),
                staged("external_primary", MediaKind.IMAGE, 1, previous, 1),
            ),
        )
        val reader = RoomTimelineReader(database, dao)
        val target = TimelineTarget.Date(dstDate.toEpochDay())

        val newest = requireNotNull(
            reader.open(TimelineQuery(TimelineDirection.NEWEST_FIRST, zone.id), target).getOrNull(),
        )
        val oldest = requireNotNull(
            reader.open(TimelineQuery(TimelineDirection.OLDEST_FIRST, zone.id), target).getOrNull(),
        )

        assertEquals(3L, newest.resolvedTarget?.position?.key?.mediaStoreId)
        assertEquals(1, newest.resolvedTarget?.globalOrdinal)
        assertEquals(2L, oldest.resolvedTarget?.position?.key?.mediaStoreId)
        assertEquals(1, oldest.resolvedTarget?.globalOrdinal)
    }

    @Test
    fun committedProjectionChangeInvalidatesAnObservedPagingSource() = runTest {
        val epoch = publish(
            listOf(staged("external_primary", MediaKind.IMAGE, 1, 1, 1)),
        )
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val source = source(TimelineDirection.NEWEST_FIRST, snapshot)
        val invalidatedOffMain = CompletableDeferred<Boolean>()
        source.registerInvalidatedCallback {
            invalidatedOffMain.complete(Looper.myLooper() != Looper.getMainLooper())
        }
        val emitted = Channel<Unit>(Channel.UNLIMITED)
        var first = true
        val collection = launch(Dispatchers.Main) {
            timelinePagingFlow(database, Dispatchers.IO, null) {
                if (first) source.also { first = false }
                else source(TimelineDirection.NEWEST_FIRST, snapshot)
            }.collect { emitted.send(Unit) }
        }
        withContext(Dispatchers.Default.limitedParallelism(1)) {
            try {
                withTimeout(5_000) { emitted.receive() }
                assertTrue(
                    publication.commitExact(
                        expectedEpoch = epoch,
                        expectedScope = FULL,
                        expectedFence = volume("external_primary", epoch),
                        item = media(epoch, id = 2, instant = 2, added = 2),
                        keyKind = MediaKind.IMAGE,
                        keyId = 2,
                    ),
                )
                database.invalidationTracker.refreshAsync()
                assertTrue(withTimeout(5_000) { invalidatedOffMain.await() })
                assertTrue(source.invalid)
            } finally {
                collection.cancelAndJoin()
                emitted.close()
            }
        }
    }

    private suspend fun assertTarget(
        reader: RoomTimelineReader,
        query: TimelineQuery,
        displayOrdinal: Int,
        expectedId: Long,
    ) {
        val target = TimelineTarget.Fraction(displayOrdinal.toDouble() / 1_024.0)
        val resolved = requireNotNull(reader.open(query, target).getOrNull()).resolvedTarget
        assertEquals(displayOrdinal, resolved?.globalOrdinal)
        assertEquals(expectedId, resolved?.position?.key?.mediaStoreId)
    }

    private suspend fun loadAll(
        direction: TimelineDirection,
        loadSize: Int,
    ): List<TimelinePageItem> {
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val source = source(direction, snapshot)
        val loaded = ArrayList<TimelinePageItem>()
        var result = source.load(PagingSource.LoadParams.Refresh(null, loadSize, false))
        while (true) {
            val page = result as PagingSource.LoadResult.Page
            loaded += page.data
            val next = page.nextKey ?: return loaded
            result = source.load(PagingSource.LoadParams.Append(next, loadSize, false))
        }
    }

    private fun source(
        direction: TimelineDirection,
        snapshot: com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot,
    ) = TimelinePagingSource(
        dao = dao,
        query = TimelineQuery(direction, "UTC"),
        generation = snapshot,
        counters = MutableTimelineReaderCounters(),
    )

    private suspend fun publish(rows: List<ReconcileStagingEntity>): Long {
        val epoch = publication.beginScopeReplacement(FULL)
        val run = "round2-$epoch"
        publication.insertStaging(rows.map { row -> row.copy(runId = run, candidateAccessEpoch = epoch) })
        assertTrue(
            publication.publishSnapshot(
                run,
                epoch,
                rows.map(ReconcileStagingEntity::volumeName).distinct().map { name ->
                    volume(name, epoch)
                },
            ),
        )
        return epoch
    }

    private fun staged(
        volume: String,
        kind: MediaKind,
        id: Long,
        instant: Long,
        added: Long,
    ) = ReconcileStagingEntity(
        runId = "fixture",
        volumeName = volume,
        kind = kind,
        mediaStoreId = id,
        displayName = id.toString(),
        mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
        width = 1,
        height = 1,
        durationMillis = 0,
        timelineInstant = instant,
        dateAdded = added,
        generationModified = 1,
        size = 1,
        candidateAccessEpoch = 0,
    )

    private fun media(epoch: Long, id: Long, instant: Long, added: Long) = MediaItemEntity(
        volumeName = "external_primary",
        kind = MediaKind.IMAGE,
        mediaStoreId = id,
        displayName = id.toString(),
        mimeType = "image/jpeg",
        width = 1,
        height = 1,
        durationMillis = 0,
        timelineInstant = instant,
        dateAdded = added,
        generationModified = 1,
        size = 1,
        accessEpoch = epoch,
    )

    private fun volume(name: String, epoch: Long) = VolumeCheckpointEntity(
        volumeName = name,
        opaqueVersion = "v1",
        durableGeneration = 1,
        mounted = true,
        reconcileState = ReconcileState.READY,
        committedAccessEpoch = epoch,
    )

    private fun identity(item: TimelinePageItem): String = with(item.media.key) {
        "$volumeName:${kind.name}:$mediaStoreId"
    }

    private fun key(volume: String, kind: MediaKind, id: Long): MediaKey =
        requireNotNull(MediaKey.create(volume, kind, id).getOrNull())

    private fun anchorCount(): Int = database.query(
        "SELECT COUNT(*) FROM timeline_seek_anchor",
        emptyArray(),
    ).use { cursor ->
        assertTrue(cursor.moveToFirst())
        cursor.getInt(0)
    }

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    }
}
