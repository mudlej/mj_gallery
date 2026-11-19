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
import com.mudlej.mjgallery.library.db.VISIBLE_INSTANTS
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

class HiddenBulkScaleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "hidden-bulk-scale.db"
    private val volume = "external_primary"
    private val nextId = AtomicLong(100_000)

    @After fun delete() {
        context.deleteDatabase(name)
    }

    @Test fun hidingAndUnhidingLargeSelectionsAreShortWritesThatKeepNewPhotosMoving(): Unit = runBlocking {
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            val epoch = seed(database)
            val hidden = RoomHiddenMedia(database) {}
            val baseline = (1..20).map { timed { commitNewPhoto(database, epoch) } }.sorted()[10]
            val twenty = (1L..50_000L).filter { it % 5 < 2 }.map { key(volume, MediaKind.IMAGE, it) }
            val plan = database.query("EXPLAIN QUERY PLAN $VISIBLE_INSTANTS", arrayOf<Any?>(volume, "IMAGE", 1L)).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("detail"))) }
            }
            Log.i(TAG, "visibleInstants plan=$plan")
            assertTrue(plan.toString(), plan.first().startsWith("SEARCH m ") && "mediaStoreId=?" in plan.first())

            val (hide, hideWaits) = whileProbing(database, epoch) { assertEquals(20_000, hidden.hide(twenty)) }
            assertEquals(20_000, count("hidden_item", database))
            assertProjection(database)
            val (unhide, unhideWaits) = whileProbing(database, epoch) { assertEquals(20_000, hidden.unhide(twenty)) }
            assertEquals(0, count("hidden_item", database))
            assertProjection(database)
            val thousand = (1L..50_000L).filter { it % 50 == 7L }.map { key(volume, MediaKind.IMAGE, it) }
            val (few, fewWaits) = whileProbing(database, epoch) { assertEquals(1_000, hidden.hide(thousand)) }
            assertProjection(database)
            val single = timed { assertEquals(1, hidden.hide(listOf(key(volume, MediaKind.IMAGE, 12)))) }
            assertProjection(database)

            val hideWait = hideWaits.maxOrNull() ?: 0
            val unhideWait = unhideWaits.maxOrNull() ?: 0
            val fewWait = fewWaits.maxOrNull() ?: 0
            Log.i(TAG, "hide20k=${hide}ms wait=${hideWait}ms commits=${hideWaits.size} unhide20k=${unhide}ms " +
                "wait=${unhideWait}ms commits=${unhideWaits.size} hide1k=${few}ms wait=${fewWait}ms hide1=${single}ms " +
                "commitMedian=${baseline}ms threshold=${hideBulkThreshold(50_000)}")
            assertTrue("hiding 20k took $hide ms", hide < LARGE_LIMIT_MILLIS)
            assertTrue("unhiding 20k took $unhide ms", unhide < LARGE_LIMIT_MILLIS)
            assertTrue("a new photo waited $hideWait ms behind a 20k hide", hideWait < LARGE_LIMIT_MILLIS)
            assertTrue("a new photo waited $unhideWait ms behind a 20k unhide", unhideWait < LARGE_LIMIT_MILLIS)
            assertTrue("hiding 1k took $few ms", few < THOUSAND_LIMIT_MILLIS)
            assertTrue("a new photo waited $fewWait ms behind a 1k hide", fewWait < THOUSAND_LIMIT_MILLIS)
            assertTrue("hiding one item took $single ms", single < SINGLE_LIMIT_MILLIS)
        } finally { database.close() }
    }

    @Test fun perRowAndBulkCostsAreLoggedAcrossBatchSizes(): Unit = runBlocking {
        calibrate(50_000, listOf(100, 250, 500, 1_000, 2_000, 4_000))
        calibrate(10_000, listOf(100, 250, 500, 1_000))
    }

    private suspend fun calibrate(items: Int, sizes: List<Int>) {
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            seed(database, items)
            val perRow = RoomHiddenMedia(database, Int.MAX_VALUE) {}
            val bulk = RoomHiddenMedia(database, 0) {}
            var first = 1L
            for (size in sizes) {
                val rowKeys = (first until first + size).map { key(volume, MediaKind.IMAGE, it * 7 % items + 1) }
                first += size
                val bulkKeys = (first until first + size).map { key(volume, MediaKind.IMAGE, it * 7 % items + 1) }
                first += size
                val rowHide = timed { assertEquals(size, perRow.hide(rowKeys)) }
                val bulkHide = timed { assertEquals(size, bulk.hide(bulkKeys)) }
                val rowUnhide = timed { assertEquals(size, perRow.unhide(rowKeys)) }
                val bulkUnhide = timed { assertEquals(size, bulk.unhide(bulkKeys)) }
                Log.i(TAG, "items=$items size=$size perRowHide=${rowHide}ms bulkHide=${bulkHide}ms perRowUnhide=${rowUnhide}ms bulkUnhide=${bulkUnhide}ms")
            }
            assertEquals(0, count("hidden_item", database))
            assertProjection(database)
        } finally { database.close() }
    }

    private suspend fun seed(database: LibraryDatabase, items: Int = 50_000): Long {
        val publication = database.libraryDao()
        val epoch = publication.beginScopeReplacement(FULL_ACCESS)
        database.openHelper.writableDatabase.execSQL(
            """
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < $items)
            INSERT INTO reconcile_staging (
                runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                candidateAccessEpoch, seenInFinalFence
            )
            SELECT 'seed', '$volume', 'IMAGE', value, 'Pictures/Trips/A' || (value % 60) || '/', CAST(value AS TEXT),
                   'image/jpeg', 1, 1, 0, value * 1000, value, 1, 1, 0, 0, $epoch, 0
            FROM n
            """.trimIndent(),
        )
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

    private suspend fun assertProjection(database: LibraryDatabase) {
        assertEquals(1, count("collection_projection_control WHERE triggersEnabled = 1", database))
        val snapshot = database.timelineDao().presentationSnapshot()!!
        val day = database.timelineDao().dayState()!!
        assertEquals(TimelineSeekStatus.READY, day.status)
        assertEquals(snapshot.presentationRevision, day.presentationRevision)
        assertEquals(count("media_item AS m WHERE 1 $VISIBLE", database), snapshot.itemCount)
        val expectedDays = rows("SELECT timelineInstant / 86400000, COUNT(*) FROM media_item AS m WHERE 1 $VISIBLE GROUP BY 1 ORDER BY 1", database)
        assertEquals(expectedDays, database.timelineDao().dayRows().sortedBy { it.epochDay }.map { "${it.epochDay}, ${it.itemCount}" })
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
        val visible = count("media_item AS m WHERE 1 $VISIBLE", database)
        assertEquals(visible, count("folder_membership WHERE direct = 1", database))
        assertEquals(listOf("$visible"), rows("SELECT itemCount FROM folder_node WHERE relativePath = ''", database))
    }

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
        const val TAG = "MJHiddenBulk"
        const val VISIBLE = """
            AND NOT EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = m.volumeName AND h.kind = m.kind
                AND h.mediaStoreId = m.mediaStoreId AND h.dateAdded = m.dateAdded)
        """
        const val LARGE_LIMIT_MILLIS = 6_000L
        const val THOUSAND_LIMIT_MILLIS = 4_500L
        const val SINGLE_LIMIT_MILLIS = 100L
    }
}
