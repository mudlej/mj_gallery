package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.TimelineSql
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineReaderScaleAndQueryPlanTest {
    private lateinit var fixture: TimelineReaderRoomFixture
    private val database get() = fixture.database
    private val publication get() = fixture.publication
    private val dao get() = fixture.timeline

    @Before fun createDatabase() { fixture = TimelineReaderRoomFixture() }
    @After fun closeDatabase() = fixture.close()

    @Test
    fun hundredThousandRowFractionSeekScansOneRebuildAndAtMostOneStrideLocally() = runTest {
        val epoch = publication.beginScopeReplacement(FULL_ACCESS)
        database.openHelper.writableDatabase.execSQL(
            """
            WITH digit(n) AS (
                VALUES (0), (1), (2), (3), (4), (5), (6), (7), (8), (9)
            )
            INSERT INTO reconcile_staging (
                runId, volumeName, kind, mediaStoreId, displayName, mimeType,
                width, height, durationMillis, timelineInstant, dateAdded,
                generationModified, size, isPending, isTrashed,
                candidateAccessEpoch, seenInFinalFence
            )
            SELECT 'large', 'external_primary', 'IMAGE', value, CAST(value AS TEXT),
                   'image/jpeg', 1, 1, 0, value, value, 1, 1, 0, 0, $epoch, 0
            FROM (
                SELECT ((((a.n * 10 + b.n) * 10 + c.n) * 10 + d.n) * 10 + e.n) + 1 AS value
                FROM digit AS a
                CROSS JOIN digit AS b
                CROSS JOIN digit AS c
                CROSS JOIN digit AS d
                CROSS JOIN digit AS e
            )
            """.trimIndent(),
        )
        assertTrue(
            publication.publishSnapshot(
                "large",
                epoch,
                listOf(fixture.volume("external_primary", epoch)),
            ),
        )
        val reader = RoomTimelineReader(database, dao)
        val generation = requireNotNull(
            reader.open(
                TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
                TimelineTarget.Fraction(0.75),
            ).getOrNull(),
        )
        assertEquals(100_000, generation.itemCount)
        assertEquals(74_999, generation.resolvedTarget?.globalOrdinal)
        assertEquals(25_001L, generation.resolvedTarget?.position?.key?.mediaStoreId)
        assertEquals(196, fixture.anchorCount())
        val counters = reader.counters()
        assertEquals(1L, counters.dirtySeekRebuilds)
        assertEquals(100_000L, counters.seekRebuildRowsScanned)
        assertEquals(248L, counters.localSeekRowsScanned)
    }

    @Test
    fun hundredThousandDistinctDaysUseBoundedScalarBatchesAndOneRevisionZoneCache() = runTest {
        val epoch = publish((1L..100_000L).map { id ->
            staged(id, id * 86_400_000, id)
        })
        val reader = RoomTimelineReader(
            database,
            dao,
            TimelineSeekRebuildObserver {},
            TimelineGenerationReadObserver {
                assertTrue(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
            },
        )
        val utc = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val index = requireNotNull(reader.prepareNavigation(utc).getOrNull())
        assertEquals(100_000, index.size)
        assertEquals(100_000, index.itemCount)
        assertEquals(1L, index.epochDay(0))
        assertEquals(100_000L, index.epochDay(99_999))
        assertEquals(196L, reader.counters().navigationQueries)
        assertEquals(100_000L, reader.counters().navigationScalarRows)
        assertTrue(index === reader.prepareNavigation(utc.copy(direction = TimelineDirection.OLDEST_FIRST)).getOrNull())
        val ny = requireNotNull(
            reader.prepareNavigation(utc.copy(timeZoneId = "America/New_York")).getOrNull(),
        )
        assertEquals(0L, ny.epochDay(0))
        assertTrue(index !== reader.prepareNavigation(utc).getOrNull())
        assertEquals(3L, reader.counters().navigationBuilds)
        assertTrue(
            publication.commitExact(
                epoch,
                FULL_ACCESS,
                fixture.volume("external_primary", epoch),
                fixture.media(epoch, 100_001, 1, 1),
                MediaKind.IMAGE,
                100_001,
            ),
        )
        val fresh = requireNotNull(reader.prepareNavigation(utc).getOrNull())
        assertEquals(100_001, fresh.size)
    }

    @Test
    fun oneHundredThousandRowsSharingATimestampStillUseBoundedScalarKeysetBatches() = runTest {
        publish((1L..100_000L).map { id -> staged(id, 1_000, 1) })
        val reader = RoomTimelineReader(database, dao)
        val index = requireNotNull(
            reader.prepareNavigation(
                TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            ).getOrNull(),
        )
        assertEquals(1, index.size)
        assertEquals(100_000, index.count(0))
        assertEquals(100_000L, reader.counters().navigationScalarRows)
        assertEquals(196L, reader.counters().navigationQueries)
    }

    @Test
    fun historicalMidnightRollbackIsAnExplicitNavigationFailureNotAnInvalidIndexOrPageFailure() = runTest {
        val zone = ZoneId.of("Antarctica/Casey")
        val first = Instant.parse("2010-03-04T14:30:00Z").toEpochMilli()
        val second = Instant.parse("2010-03-04T15:30:00Z").toEpochMilli()
        assertTrue(
            Instant.ofEpochMilli(first).atZone(zone).toLocalDate() >
                Instant.ofEpochMilli(second).atZone(zone).toLocalDate(),
        )
        publish(listOf(staged(1, first, 1), staged(2, second, 2)))
        val reader = RoomTimelineReader(database, dao)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, zone.id)
        assertEquals(
            TimelineReaderFailure.UNSUPPORTED_DATE_ORDER,
            reader.prepareNavigation(query).leftOrNull(),
        )
        assertEquals(
            TimelineReaderFailure.UNSUPPORTED_DATE_ORDER,
            reader.open(
                query,
                TimelineTarget.Date(
                    Instant.ofEpochMilli(second).atZone(zone).toLocalDate().toEpochDay(),
                ),
            ).leftOrNull(),
        )
        assertNotNull(reader.open(query, TimelineTarget.Start).getOrNull())
    }

    @Test
    fun productionKeysetAndMediaOrdinalPlansUseRangeIndexWithoutScansOrUnboundedSorts() {
        val boundary = Long.MAX_VALUE - 50L
        val startArguments = arrayOf<Any?>(1L, 60)
        val keysetArguments = arrayOf<Any?>(
            1L,
            boundary,
            boundary,
            "external_primary",
            "IMAGE",
            boundary,
            60,
        )
        listOf(
            TimelineSql.NEWEST_START to startArguments,
            TimelineSql.OLDEST_START to startArguments,
            TimelineSql.NEWEST_AFTER to keysetArguments,
            TimelineSql.NEWEST_AT_OR_AFTER to keysetArguments,
            TimelineSql.NEWEST_BEFORE to keysetArguments,
            TimelineSql.OLDEST_AT_OR_AFTER to keysetArguments,
            TimelineSql.SEEK_START to startArguments,
            TimelineSql.SEEK_AFTER to keysetArguments,
            TimelineSql.NAVIGATION_START to startArguments,
            TimelineSql.NAVIGATION_AFTER to keysetArguments,
        ).forEach { (sql, arguments) ->
            fixture.assertBoundedPlan(sql, arguments, "index_media_item_active_timeline_seek")
        }
        fixture.assertBoundedPlan(
            TimelineSql.NEWEST_COUNT_BEFORE,
            keysetArguments.copyOf(6),
            "index_media_item_active_timeline_seek",
        )
        fixture.assertBoundedPlan(
            TimelineSql.ANCHOR_BY_POSITION,
            arrayOf<Any?>(1L, 1L, boundary, boundary, "external_primary", "IMAGE", boundary),
            "index_timeline_seek_anchor_position",
        )
        fixture.assertBoundedPlan(
            TimelineSql.ANCHOR_BY_DATE,
            arrayOf<Any?>(1L, 1L, boundary),
            "index_timeline_seek_anchor_position",
        )
        fixture.assertBoundedPlan(
            TimelineSql.ANCHOR_BY_ORDINAL,
            arrayOf<Any?>(1L, 1L, 512),
            "index_timeline_seek_anchor_ordinal",
        )
    }

    @Test
    fun onlyUnderstoodSQLiteReadFailuresAreClassified() {
        assertEquals(
            TimelineReaderFailure.DATABASE_BUSY,
            SQLiteDatabaseLockedException("busy").toTimelineReaderFailure(),
        )
        assertEquals(
            null,
            SQLiteDatabaseCorruptException("corrupt").toTimelineReaderFailure(),
        )
    }

    private suspend fun publish(rows: List<com.mudlej.mjgallery.library.db.ReconcileStagingEntity>) =
        fixture.publish(rows)
    private fun staged(id: Long, instant: Long, added: Long) =
        fixture.staged("external_primary", MediaKind.IMAGE, id, instant, added)
}
