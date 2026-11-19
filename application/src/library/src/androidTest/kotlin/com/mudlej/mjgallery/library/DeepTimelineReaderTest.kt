package com.mudlej.mjgallery.library

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.LOCAL_CAPTURE_ZONE
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.TIMELINE_SEEK_STRIDE
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeepTimelineReaderTest {
    private lateinit var fixture: TimelineReaderRoomFixture
    private val database get() = fixture.database
    private val dao get() = fixture.timeline

    @Before fun createDatabase() { fixture = TimelineReaderRoomFixture() }
    @After fun closeDatabase() = fixture.close()

    @Test
    fun completeTuplePagesReverseEveryTermWithoutDuplicatesOrMissingKeys() = runTest {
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
        val newest = fixture.loadEveryPage(TimelineDirection.NEWEST_FIRST, loadSize = 2)
        val oldest = fixture.loadEveryPage(TimelineDirection.OLDEST_FIRST, loadSize = 2)

        assertEquals(
            listOf(1L, 2L, Long.MAX_VALUE, 4L, 3L, Long.MAX_VALUE),
            newest.map { it.position.key.mediaStoreId },
        )
        assertEquals(newest.asReversed().map { it.position }, oldest.map { it.position })
        assertEquals((0..5).toList(), newest.map { it.globalOrdinal })
        assertEquals((0..5).toList(), oldest.map { it.globalOrdinal })
        assertEquals(6, newest.map { it.position.key }.toSet().size)
        assertTrue(newest.all { it.presentationRevision == 1L })
    }

    @Test
    fun refreshCentersOnGlobalOrdinalAndPrependAppendMeetWithoutOverlap() = runTest {
        publish((1L..121L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) })
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val source = fixture.source(query, snapshot)
        val cappedInitial = source.load(
            PagingSource.LoadParams.Refresh(null, 200, false),
        ) as PagingSource.LoadResult.Page
        assertEquals(60, cappedInitial.data.size)
        val anchor = TimelinePageKey(
            position = position("external_primary", MediaKind.IMAGE, 61, 61, 61),
            globalOrdinal = 60,
            presentationRevision = snapshot.presentationRevision,
        )

        val centered = source.load(
            PagingSource.LoadParams.Refresh(anchor, 60, false),
        ) as PagingSource.LoadResult.Page
        assertEquals(60, centered.data.size)
        assertEquals(30, centered.data.first().globalOrdinal)
        assertEquals(89, centered.data.last().globalOrdinal)
        assertEquals(91L, centered.data.first().position.key.mediaStoreId)
        assertEquals(32L, centered.data.last().position.key.mediaStoreId)
        val refreshKey = source.getRefreshKey(
            PagingState(
                pages = listOf(centered),
                anchorPosition = 20,
                config = PagingConfig(pageSize = 60, enablePlaceholders = false),
                leadingPlaceholderCount = 0,
            ),
        )
        assertEquals(centered.data[20].position, refreshKey?.position)
        assertEquals(50, refreshKey?.globalOrdinal)

        val prepended = source.load(
            PagingSource.LoadParams.Prepend(requireNotNull(centered.prevKey), 60, false),
        ) as PagingSource.LoadResult.Page
        val appended = source.load(
            PagingSource.LoadParams.Append(requireNotNull(centered.nextKey), 60, false),
        ) as PagingSource.LoadResult.Page
        val ordinals = prepended.data + centered.data + appended.data
        assertEquals((0..120).toList(), ordinals.map { it.globalOrdinal })
        assertEquals(121, ordinals.map { it.position.key }.toSet().size)
    }

    @Test
    fun pageLocalEpochDaysRetainTheHeaderAtACenteredPageBoundary() = runTest {
        val dayTwo = LocalDate.of(2026, 8, 30).atStartOfDay(ZoneOffset.UTC)
            .toInstant().toEpochMilli()
        val dayOne = dayTwo - 86_400_000L
        publish(
            listOf(
                staged("external_primary", MediaKind.IMAGE, 3, dayTwo + 2_000, 3),
                staged("external_primary", MediaKind.IMAGE, 2, dayTwo + 1_000, 2),
                staged("external_primary", MediaKind.IMAGE, 1, dayOne + 1_000, 1),
            ),
        )
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val source = fixture.source(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"), snapshot)
        val page = source.load(
            PagingSource.LoadParams.Refresh(
                TimelinePageKey(
                    position("external_primary", MediaKind.IMAGE, 1, dayOne + 1_000, 1),
                    globalOrdinal = 2,
                    presentationRevision = snapshot.presentationRevision,
                ),
                2,
                false,
            ),
        ) as PagingSource.LoadResult.Page

        assertEquals(listOf(false, true), page.data.map { it.startsEpochDay })
        assertEquals(
            listOf(LocalDate.of(2026, 8, 30).toEpochDay(), LocalDate.of(2026, 8, 29).toEpochDay()),
            page.data.map { it.epochDay },
        )
    }

    @Test
    fun semanticTargetsSettleStartEndFractionDateExactAndRemovedMedia() = runTest {
        val januaryOne = LocalDate.of(2026, 1, 1)
            .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        publish(
            listOf(
                staged("external_primary", MediaKind.IMAGE, 3, januaryOne + 2 * DAY_MILLIS, 3),
                staged("external_primary", MediaKind.IMAGE, 2, januaryOne + DAY_MILLIS, 2),
                staged("external_primary", MediaKind.IMAGE, 1, januaryOne, 1),
            ),
        )
        val reader = RoomTimelineReader(database, dao)
        val newest = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val oldest = TimelineQuery(TimelineDirection.OLDEST_FIRST, "UTC")

        assertSettled(reader, newest, TimelineTarget.Start, id = 3, ordinal = 0)
        assertEquals(TimelineSeekStatus.DIRTY, dao.seekState()?.status)
        assertSettled(reader, newest, TimelineTarget.End, id = 1, ordinal = 2)
        assertSettled(reader, newest, TimelineTarget.Fraction(0.5), id = 2, ordinal = 1)
        assertEquals(TimelineSeekStatus.READY, dao.seekState()?.status)
        assertSettled(
            reader,
            newest,
            TimelineTarget.Date(LocalDate.of(2026, 1, 2).toEpochDay()),
            id = 2,
            ordinal = 1,
        )
        assertSettled(
            reader,
            newest,
            TimelineTarget.Media(
                key = key("external_primary", MediaKind.IMAGE, 2),
                fallbackPosition = position("external_primary", MediaKind.IMAGE, 2, 0, 0),
            ),
            id = 2,
            ordinal = 1,
        )
        assertSettled(reader, oldest, TimelineTarget.Start, id = 1, ordinal = 0)
        assertSettled(reader, oldest, TimelineTarget.End, id = 3, ordinal = 2)

        val removedAtInsertionPoint = TimelineTarget.Media(
            key = key("external_primary", MediaKind.IMAGE, 99),
            fallbackPosition = position(
                "external_primary",
                MediaKind.IMAGE,
                99,
                januaryOne + DAY_MILLIS - 1,
                99,
            ),
        )
        assertSettled(reader, newest, removedAtInsertionPoint, id = 1, ordinal = 2)
        val removedAfterEnd = TimelineTarget.Media(
            key = key("external_primary", MediaKind.IMAGE, 100),
            fallbackPosition = position("external_primary", MediaKind.IMAGE, 100, 0, 0),
        )
        assertSettled(reader, newest, removedAfterEnd, id = 1, ordinal = 2)
        assertEquals(1L, reader.counters().dirtySeekRebuilds)
        assertEquals(3L, reader.counters().seekRebuildRowsScanned)
    }

    @Test
    fun dateSeekFindsTheSuccessorExactlyAtTheNextSparseAnchor() = runTest {
        val januaryTwo = LocalDate.of(2026, 1, 2)
            .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        publish(
            buildList {
                repeat(TIMELINE_SEEK_STRIDE) { index ->
                    add(
                        staged(
                            "external_primary",
                            MediaKind.IMAGE,
                            id = 10_000L - index,
                            instant = januaryTwo + DAY_MILLIS,
                            added = 10_000L - index,
                        ),
                    )
                }
                add(staged("external_primary", MediaKind.IMAGE, 1, januaryTwo, 1))
            },
        )
        val reader = RoomTimelineReader(database, dao)
        assertSettled(
            reader,
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            TimelineTarget.Date(LocalDate.of(2026, 1, 2).toEpochDay()),
            id = 1,
            ordinal = TIMELINE_SEEK_STRIDE,
        )
        assertEquals((TIMELINE_SEEK_STRIDE + 1).toLong(), reader.counters().localSeekRowsScanned)
    }

    @Test
    fun completeScalarMetadataSkipsEmptyDaysMonthsAndYearsInUtc() = runTest {
        val zone = ZoneId.of("UTC")
        val selected = LocalDate.of(2026, 8, 12)
        val actualDates = listOf(
            LocalDate.of(2023, 5, 1),
            LocalDate.of(2024, 5, 1),
            LocalDate.of(2025, 5, 1),
            LocalDate.of(2026, 1, 2),
            LocalDate.of(2026, 4, 3),
            LocalDate.of(2026, 7, 4),
            LocalDate.of(2026, 8, 1),
            selected,
            LocalDate.of(2026, 8, 30),
            LocalDate.of(2026, 10, 5),
            LocalDate.of(2026, 12, 6),
            LocalDate.of(2027, 5, 1),
            LocalDate.of(2028, 5, 1),
            LocalDate.of(2029, 5, 1),
        )
        publish(actualDates.mapIndexed { index, date ->
            staged(
                "external_primary",
                MediaKind.IMAGE,
                index + 1L,
                date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
                index + 1L,
            )
        })
        val reader = RoomTimelineReader(database, dao)
        val target = TimelineTarget.Date(selected.toEpochDay())
        TimelineDirection.entries.forEach { direction ->
            val generation = requireNotNull(reader.open(TimelineQuery(direction, zone.id), target).getOrNull())
            val index = requireNotNull(reader.prepareNavigation(generation.query).getOrNull())
            assertEquals(actualDates, (0 until index.size).map { LocalDate.ofEpochDay(index.epochDay(it)) })
            assertEquals(actualDates.size, index.itemCount)
            assertTrue((0 until index.size).all { index.count(it) == 1 })
        }
        assertEquals(1L, reader.counters().navigationBuilds)
    }

    @Test
    fun dayStopsAreLocalCaptureDaysAcrossADeviceZoneDstChange() = runTest {
        val zone = ZoneId.of("America/New_York")
        val selected = LocalDate.of(2026, 3, 8)
        val dateTimes = listOf(
            selected.minusDays(1).atTime(23, 30),
            selected.atTime(1, 30),
            selected.atTime(3, 30),
            selected.plusDays(1).atTime(0, 30),
        )
        publish(dateTimes.mapIndexed { index, dateTime ->
            staged(
                "external_primary",
                MediaKind.IMAGE,
                index + 1L,
                dateTime.atZone(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli(),
                index + 1L,
            )
        })
        val reader = RoomTimelineReader(database, dao)
        val generation = requireNotNull(
            reader.open(
                TimelineQuery(TimelineDirection.NEWEST_FIRST, zone.id),
                TimelineTarget.Date(selected.toEpochDay()),
            ).getOrNull(),
        )
        val index = requireNotNull(reader.prepareNavigation(generation.query).getOrNull())
        assertEquals(
            listOf(selected.minusDays(1), selected, selected.plusDays(1)),
            (0 until index.size).map { LocalDate.ofEpochDay(index.epochDay(it)) },
        )
        assertEquals(listOf(1, 2, 1), (0 until index.size).map(index::count))
    }

    @Test
    fun skippedCivilDateResolvesToAnActualRowAndStopInApia() = runTest {
        val zone = ZoneId.of("Pacific/Apia")
        val skippedDate = LocalDate.of(2011, 12, 30)
        val actualDate = skippedDate.plusDays(1)
        val actualInstant = actualDate.atStartOfDay(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli()
        publish(listOf(staged("external_primary", MediaKind.IMAGE, 1, actualInstant, 1)))
        val reader = RoomTimelineReader(database, dao)
        val generation = requireNotNull(
            reader.open(
                TimelineQuery(TimelineDirection.NEWEST_FIRST, zone.id),
                TimelineTarget.Date(skippedDate.toEpochDay()),
            ).getOrNull(),
        )
        assertEquals(1L, generation.resolvedTarget?.position?.key?.mediaStoreId)
        val index = requireNotNull(reader.prepareNavigation(generation.query).getOrNull())
        assertEquals(actualDate.toEpochDay(), index.epochDay(0))
        assertEquals(1, index.size)
    }

    @Test
    fun terminalTimestampRemainsInsideDateResolutionAndStopRangesInUtcAndNonUtc() = runTest {
        listOf(ZoneId.of("UTC"), ZoneId.of("Pacific/Kiritimati")).forEach { zone ->
            val terminalDate = Instant.ofEpochMilli(Long.MAX_VALUE).atZone(LOCAL_CAPTURE_ZONE).toLocalDate()
            val priorDate = terminalDate.minusDays(1)
            val priorInstant = priorDate.atTime(12, 0).atZone(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli()
            publish(
                listOf(
                    staged("external_primary", MediaKind.IMAGE, 1, priorInstant, 1),
                    staged("external_primary", MediaKind.IMAGE, 2, Long.MAX_VALUE, 2),
                ),
            )
            val reader = RoomTimelineReader(database, dao)
            val target = TimelineTarget.Date(terminalDate.toEpochDay())
            TimelineDirection.entries.forEach { direction ->
                val generation = requireNotNull(reader.open(TimelineQuery(direction, zone.id), target).getOrNull())
                assertEquals(2L, generation.resolvedTarget?.position?.key?.mediaStoreId)
                assertEquals(
                    terminalDate.toEpochDay(),
                    Instant.ofEpochMilli(requireNotNull(generation.resolvedTarget).position.timelineInstant)
                        .atZone(LOCAL_CAPTURE_ZONE).toLocalDate().toEpochDay(),
                )
            }
            val stops = requireNotNull(
                reader.prepareNavigation(
                    TimelineQuery(TimelineDirection.NEWEST_FIRST, zone.id),
                ).getOrNull(),
            )
            assertEquals(
                listOf(priorDate, terminalDate),
                (0 until stops.size).map { LocalDate.ofEpochDay(stops.epochDay(it)) },
            )
        }
    }

    @Test
    fun metadataBeyondThePagingWindowIsCompleteAndCachedAcrossPointerTargets() = runTest {
        val zone = ZoneId.of("UTC")
        val initialDate = LocalDate.of(2030, 1, 1)
        val selected = LocalDate.of(2025, 8, 12)
        val sparseDates = listOf(
            LocalDate.of(2023, 5, 1), LocalDate.of(2024, 5, 1),
            LocalDate.of(2025, 1, 2), LocalDate.of(2025, 4, 3),
            LocalDate.of(2025, 8, 1), selected, LocalDate.of(2025, 8, 30),
            LocalDate.of(2025, 10, 5), LocalDate.of(2025, 12, 6),
            LocalDate.of(2026, 5, 1), LocalDate.of(2027, 5, 1),
        )
        val denseRows = (1L..421L).map { id ->
            staged(
                "external_primary",
                MediaKind.IMAGE,
                id,
                initialDate.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
                id,
            )
        }
        val sparseRows = sparseDates.mapIndexed { index, date ->
            staged(
                "external_primary",
                MediaKind.IMAGE,
                1_000L + index,
                date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
                1_000L + index,
            )
        }
        publish(denseRows + sparseRows)
        val reader = RoomTimelineReader(database, dao)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, zone.id)
        val initial = requireNotNull(reader.open(query, TimelineTarget.Start).getOrNull())
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val selectedId = 1_000L + sparseDates.indexOf(selected)
        val selectedRow = requireNotNull(
            dao.activeRow(snapshot.presentationRevision, "external_primary", MediaKind.IMAGE, selectedId),
        )
        val selectedOrdinal = dao.newestRows(snapshot.presentationRevision, snapshot.itemCount)
            .indexOfFirst { row -> row.mediaStoreId == selectedId }
        assertTrue(selectedOrdinal > BOUNDED_LOCAL_WINDOW_MAX)
        assertEquals(
            initialDate.toEpochDay(),
            Instant.ofEpochMilli(requireNotNull(initial.resolvedTarget).position.timelineInstant)
                .atZone(zone).toLocalDate().toEpochDay(),
        )
        val stops = requireNotNull(reader.prepareNavigation(query).getOrNull())
        assertEquals(sparseDates + initialDate, (0 until stops.size).map { LocalDate.ofEpochDay(stops.epochDay(it)) })
        assertEquals(421, stops.count(stops.size - 1))
        assertEquals(1L, reader.counters().generationsOpened)
        val before = reader.counters()
        val readerSnapshot = TimelineReaderSnapshot(query, snapshot.presentationRevision, snapshot.itemCount)
        repeat(10) { step ->
            reader.open(query, TimelineTarget.Ordinal(420 + step, readerSnapshot))
            assertTrue(stops === reader.prepareNavigation(query).getOrNull())
        }
        assertEquals(before.navigationQueries, reader.counters().navigationQueries)
        assertEquals(before.dirtySeekRebuilds + 1, reader.counters().dirtySeekRebuilds)
    }

    private suspend fun publish(rows: List<com.mudlej.mjgallery.library.db.ReconcileStagingEntity>) =
        fixture.publish(rows)
    private fun staged(volume: String, kind: MediaKind, id: Long, instant: Long, added: Long) =
        fixture.staged(volume, kind, id, instant, added)
    private fun position(volume: String, kind: MediaKind, id: Long, instant: Long, added: Long) =
        fixture.position(volume, kind, id, instant, added)
    private suspend fun assertSettled(
        reader: RoomTimelineReader,
        query: TimelineQuery,
        target: TimelineTarget,
        id: Long,
        ordinal: Int,
    ) = fixture.assertSettled(reader, query, target, id, ordinal)

    private companion object {
        const val DAY_MILLIS = 86_400_000L
        const val BOUNDED_LOCAL_WINDOW_MAX = 420
    }
}
