package com.mudlej.mjgallery.library

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DateWorkScaleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "date-work-scale.db"
    private val volume = "external_primary"
    private val tenDays = 864_000_000L
    private val nextId = AtomicLong(100_000)

    @After fun delete() {
        context.deleteDatabase(name)
    }

    @Test fun applyingTwentyThousandDatesAndLargeSyncBatchesAreShortWrites(): Unit = runBlocking {
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            val db = database.openHelper.writableDatabase
            val publication = database.libraryDao()
            val epoch = seed(database)
            val store = RoomCaptureDateStore(database)
            val idleCount = timed { assertEquals(0, store.visiblePendingCount(epoch)) }
            val idleBulkCount = timed { assertEquals(0, database.captureDateDao().pendingCount(epoch)) }
            val baseline = (1..20).map { timed { commitNewPhoto(database, epoch) } }

            RoomHiddenMedia(database) {}.hide((1L..50_000L).filter { it % 500 == 1L }.map { key(volume, MediaKind.IMAGE, it) })
            db.execSQL(
                """
                INSERT INTO pending_date
                SELECT volumeName, kind, mediaStoreId, generationModified, timelineInstant + $tenDays
                FROM media_item WHERE mediaStoreId <= 50000 AND mediaStoreId % 5 < 2
                """.trimIndent(),
            )
            assertEquals(20_000, database.captureDateDao().pendingCount(epoch))
            assertEquals(19_900, store.visiblePendingCount(epoch))
            val (apply, waits) = whileProbing(database, epoch) { assertTrue(store.applyPending(epoch)) }
            assertEquals(20_000, count("media_item WHERE timelineInstant = mediaStoreId * 1000 + $tenDays", database))
            assertEquals(50_000, count("media_item WHERE mediaStoreId <= 50000", database))
            assertBulkProjection(database)

            db.execSQL(
                """
                INSERT INTO pending_date
                SELECT volumeName, kind, mediaStoreId, generationModified, timelineInstant + 1001
                FROM media_item WHERE mediaStoreId <= 50000 AND mediaStoreId % 50 = 7
                """.trimIndent(),
            )
            assertEquals(1_000, store.visiblePendingCount(epoch))
            val few = timed { assertTrue(store.applyPending(epoch)) }
            assertEquals(1_000, count("media_item WHERE mediaStoreId <= 50000 AND timelineInstant % 1000 = 1", database))
            assertEquals(0, count(MEMBERSHIP_MISMATCH, database))

            db.execSQL("INSERT INTO pending_date SELECT volumeName, kind, mediaStoreId, generationModified, timelineInstant + 1002 FROM media_item WHERE mediaStoreId = 12")
            val single = timed { assertTrue(store.applyPending(epoch)) }

            db.execSQL(
                """
                INSERT INTO reconcile_staging (
                    runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                    candidateAccessEpoch, seenInFinalFence
                )
                SELECT 'same', volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                       durationMillis, timelineInstant + (mediaStoreId <= 10), dateAdded, generationModified, size, 0, 0,
                       $epoch, 0
                FROM media_item
                """.trimIndent(),
            )
            db.execSQL("INSERT INTO pending_date SELECT volumeName, kind, mediaStoreId, generationModified, timelineInstant + 1003 FROM media_item WHERE mediaStoreId = 13")
            val singleWhileStaged = timed { assertTrue(store.applyPending(epoch)) }
            assertEquals(1, count("reconcile_staging AS s JOIN media_item AS m ON m.mediaStoreId = s.mediaStoreId " +
                "WHERE s.runId = 'same' AND s.mediaStoreId = 13 AND s.timelineInstant = m.timelineInstant AND m.timelineInstant % 1000 = 3", database))
            db.execSQL("CREATE TABLE touched (id INTEGER)")
            db.execSQL("CREATE TRIGGER count_touched AFTER UPDATE ON media_item BEGIN INSERT INTO touched VALUES (NEW.mediaStoreId); END")
            val all = allIds(database)
            val unchanged = timed {
                assertTrue(publication.commitCanonicalDelta(
                    runId = "same", expectedEpoch = epoch, expectedScope = FULL_ACCESS,
                    volumeFence = checkpoint(epoch), activeIds = mapOf(MediaKind.IMAGE to all),
                ))
            }
            assertEquals(10, count("touched", database))
            db.execSQL("DROP TRIGGER count_touched")

            db.execSQL(staging("new", epoch, first = 50_001, count = 5_000, shift = 0))
            val added = timed {
                assertTrue(publication.commitCanonicalDelta(
                    runId = "new", expectedEpoch = epoch, expectedScope = FULL_ACCESS,
                    volumeFence = checkpoint(epoch), activeIds = mapOf(MediaKind.IMAGE to all + (50_001L..55_000L)),
                ))
            }
            assertEquals(55_000, count("media_item WHERE mediaStoreId <= 55000", database))
            assertEquals(55_000 - 100, count("folder_membership WHERE direct = 1 AND mediaStoreId <= 55000", database))

            db.execSQL(staging("moved", epoch, first = 20_001, count = 2_000, shift = 77))
            val changed = timed {
                assertTrue(publication.commitCanonicalDelta(
                    runId = "moved", expectedEpoch = epoch, expectedScope = FULL_ACCESS,
                    volumeFence = checkpoint(epoch), activeIds = mapOf(MediaKind.IMAGE to all + (50_001L..55_000L)),
                ))
            }
            assertEquals(2_000, count("media_item WHERE timelineInstant = mediaStoreId * 1000 + 77", database))

            val exact = baseline.sorted()[baseline.size / 2]
            val longest = waits.maxOrNull() ?: 0
            Log.i("MJScale", "apply20k=${apply}ms longestCommitWaitDuringApply=${longest}ms commitsDuringApply=${waits.size} " +
                "commitMedian=${exact}ms apply1k=${few}ms apply1=${single}ms apply1WithStaged50k=${singleWhileStaged}ms idleCount=${idleCount}ms idleBulkCount=${idleBulkCount}ms " +
                "unchanged50k=${unchanged}ms new5k=${added}ms changed2k=${changed}ms")
            assertTrue("apply took $apply ms", apply < APPLY_LIMIT_MILLIS)
            assertTrue("a new photo waited $longest ms behind a $apply ms apply", longest < apply + WAIT_SLACK_MILLIS)
            assertTrue("small apply took $few ms", few < SMALL_APPLY_LIMIT_MILLIS)
            assertTrue("a one-row apply took $single ms", single < SINGLE_APPLY_LIMIT_MILLIS)
            assertTrue("a one-row apply beside a 50k sync took $singleWhileStaged ms", singleWhileStaged < SINGLE_APPLY_LIMIT_MILLIS)
            assertTrue("counting nothing pending took $idleCount ms", idleCount < IDLE_COUNT_LIMIT_MILLIS)
            assertTrue("changed rows took $changed ms", changed < SYNC_LIMIT_MILLIS)
            assertTrue("unchanged rows took $unchanged ms", unchanged < SYNC_LIMIT_MILLIS)
            assertTrue("new rows took $added ms", added < SYNC_LIMIT_MILLIS)
        } finally { database.close() }
    }

    private suspend fun seed(database: LibraryDatabase): Long {
        val publication = database.libraryDao()
        val epoch = publication.beginScopeReplacement(FULL_ACCESS)
        database.openHelper.writableDatabase.execSQL(staging("seed", epoch, first = 1, count = 50_000, shift = 0))
        assertTrue(publication.publishSnapshot("seed", epoch, listOf(checkpoint(epoch))))
        RoomTimelineReader(database, database.timelineDao())
            .prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")).getOrNull()!!
        assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()!!.status)
        return epoch
    }

    private suspend fun whileProbing(database: LibraryDatabase, epoch: Long, block: suspend () -> Unit): Pair<Long, List<Long>> =
        kotlinx.coroutines.coroutineScope {
            val running = AtomicBoolean(true)
            val waits = Collections.synchronizedList(ArrayList<Long>())
            val probe = launch(Dispatchers.IO) {
                while (running.get()) {
                    waits += timed { commitNewPhoto(database, epoch) }
                    delay(5)
                }
            }
            val total = async(Dispatchers.IO) {
                delay(20)
                try { timed { block() } } finally { running.set(false) }
            }.await()
            probe.join()
            total to waits.toList()
        }

    private suspend fun commitNewPhoto(database: LibraryDatabase, epoch: Long) {
        val id = nextId.incrementAndGet()
        assertTrue(database.libraryDao().commitExact(epoch, FULL_ACCESS, checkpoint(epoch),
            MediaItemEntity(volume, MediaKind.IMAGE, id, "DCIM/Camera/", "IMG_$id.jpg", "image/jpeg", 1, 1, 0, id * 1_000, id, 1, 1, epoch),
            MediaKind.IMAGE, id))
    }

    private suspend fun assertBulkProjection(database: LibraryDatabase) {
        assertEquals(1, count("collection_projection_control WHERE triggersEnabled = 1", database))
        val revision = database.timelineDao().presentationSnapshot()!!.presentationRevision
        val day = database.timelineDao().dayState()!!
        assertEquals(TimelineSeekStatus.READY, day.status)
        assertEquals(revision, day.presentationRevision)
        val expectedDays = rows("SELECT timelineInstant / 86400000, COUNT(*) FROM media_item AS m WHERE 1 $VISIBLE GROUP BY 1 ORDER BY 1", database)
        assertEquals(expectedDays, database.timelineDao().dayRows().filter { it.itemCount > 0 }.sortedBy { it.epochDay }.map { "${it.epochDay}, ${it.itemCount}" })
        val expectedAlbums = rows(
            """
            SELECT m.relativePath, COUNT(*), (
                SELECT c.mediaStoreId FROM media_item AS c WHERE c.relativePath = m.relativePath
                  AND NOT EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = c.volumeName AND h.kind = c.kind
                    AND h.mediaStoreId = c.mediaStoreId AND h.dateAdded = c.dateAdded)
                ORDER BY c.timelineSortInstant LIMIT 1
            ) FROM media_item AS m WHERE 1 $VISIBLE GROUP BY m.relativePath ORDER BY m.relativePath
            """.trimIndent(),
            database,
        )
        assertEquals(expectedAlbums, rows("SELECT relativePath, itemCount, coverMediaStoreId FROM album_aggregate ORDER BY relativePath", database))
        assertEquals(0, count(MEMBERSHIP_MISMATCH, database))
        assertEquals(100, count("media_item AS m WHERE timelineInstant = mediaStoreId * 1000 + $tenDays AND NOT (1 $VISIBLE)", database))
    }

    private fun allIds(database: LibraryDatabase): Set<Long> = database.openHelper.readableDatabase
        .query("SELECT mediaStoreId FROM media_item").use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getLong(0)) } }

    private fun staging(run: String, epoch: Long, first: Int, count: Int, shift: Long) = """
        WITH RECURSIVE n(value) AS (SELECT $first UNION ALL SELECT value + 1 FROM n WHERE value < ${first + count - 1})
        INSERT INTO reconcile_staging (
            runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
            candidateAccessEpoch, seenInFinalFence
        )
        SELECT '$run', '$volume', 'IMAGE', value, 'Pictures/Trips/A' || (value % 60) || '/', CAST(value AS TEXT),
               'image/jpeg', 1, 1, 0, value * 1000 + $shift, value, 1, 1, 0, 0, $epoch, 0
        FROM n
    """.trimIndent()

    private fun checkpoint(epoch: Long) = VolumeCheckpointEntity(volume, "v1", 1, true, ReconcileState.READY, epoch)

    private suspend fun timed(block: suspend () -> Unit): Long {
        val start = SystemClock.elapsedRealtime()
        block()
        return SystemClock.elapsedRealtime() - start
    }

    private fun count(from: String, database: LibraryDatabase): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $from").use { it.moveToFirst(); it.getInt(0) }

    private fun rows(sql: String, database: LibraryDatabase): List<String> = database.openHelper.readableDatabase.query(sql).use { cursor ->
        buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).joinToString { cursor.getString(it) ?: "null" }) }
    }

    private companion object {
        const val VISIBLE = """
            AND NOT EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = m.volumeName AND h.kind = m.kind
                AND h.mediaStoreId = m.mediaStoreId AND h.dateAdded = m.dateAdded)
        """
        const val MEMBERSHIP_MISMATCH = "folder_membership AS f JOIN media_item AS m ON m.kind = f.kind AND " +
            "m.mediaStoreId = f.mediaStoreId WHERE f.timelineSortInstant != m.timelineSortInstant"
        const val APPLY_LIMIT_MILLIS = 12_000L
        const val SMALL_APPLY_LIMIT_MILLIS = 1_500L
        const val SINGLE_APPLY_LIMIT_MILLIS = 250L
        const val IDLE_COUNT_LIMIT_MILLIS = 50L
        const val SYNC_LIMIT_MILLIS = 2_500L
        const val WAIT_SLACK_MILLIS = 500L
    }
}
