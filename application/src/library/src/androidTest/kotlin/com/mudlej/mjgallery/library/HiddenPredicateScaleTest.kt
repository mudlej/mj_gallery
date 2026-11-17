package com.mudlej.mjgallery.library

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AlbumSql
import com.mudlej.mjgallery.library.db.HIDDEN_ROWS
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.OrderedMediaSql
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.TimelineSql
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenPredicateScaleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "hidden-scale.db"
    private val volume = "external_primary"
    private val camera = "DCIM/Camera/"

    @After fun delete() { context.deleteDatabase(name) }

    @Test fun countsStayIndexOnlyAndNewPhotoCommitsStayShortWithAndWithoutHiddenItems(): Unit = runBlocking {
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            val epoch = publish(database)
            var next = COUNT + 1L
            measure(database, epoch) { next++ }
            val empty = measure(database, epoch) { next++ }
            val keys = (listOf(100L) + (1..HIDDEN - 1).map { it * 997L }).map { MediaKey.create(volume, MediaKind.IMAGE, it).getOrNull()!! }
            assertEquals(HIDDEN, RoomHiddenMedia(database) {}.hide(keys))
            val hidden = measure(database, epoch) { next++ }
            Log.i(TAG, "empty $empty")
            Log.i(TAG, "hidden$HIDDEN $hidden")
            val revision = database.albumDao().presentationSnapshot()!!.presentationRevision
            val plans = plans(database, revision)
            plans.forEach { (query, plan) -> Log.i(TAG, "plan $query=$plan") }
            for (query in listOf("albumCount", "addedCount", "timelineCountBefore")) {
                assertTrue("$query ${plans[query]}", plans.getValue(query).any { "COVERING INDEX" in it })
            }
            assertTrue("${plans["timelineStart"]}", plans.getValue("timelineStart")
                .any { "index_media_item_active_timeline_seek" in it })
            assertTrue("${plans["albumStart"]}", plans.getValue("albumStart").any { "index_media_item_active_album" in it })
            assertTrue("${plans["albumStart"]}", plans.getValue("albumStart").none { "TEMP B-TREE" in it })
            assertTrue("${plans["hiddenRows"]}", plans.getValue("hiddenRows").any { it.startsWith("SCAN h") })
            assertTrue("${plans["hiddenRows"]}", plans.getValue("hiddenRows").none { it.startsWith("SCAN m") || "INDEX index_media_item_" in it })
            for (sample in listOf(empty, hidden)) {
                assertTrue("album count $sample", sample.albumCount < COUNT_LIMIT_MILLIS)
                assertTrue("timeline count $sample", sample.timelineCount < COUNT_LIMIT_MILLIS)
                assertTrue("commit $sample", sample.commitMax < COMMIT_LIMIT_MILLIS)
            }
        } finally { database.close() }
    }

    private data class Sample(val albumCount: Double, val timelineCount: Double, val timelineCountBefore: Double,
        val nameCount: Double, val nameOrdinal: Double, val rootStart: Double, val rootCount: Double, val rootOrdinal: Double,
        val hiddenRows: Double, val commitMedian: Double, val commitMax: Double)

    private suspend fun measure(database: LibraryDatabase, epoch: Long, nextId: () -> Long): Sample {
        val revision = database.albumDao().presentationSnapshot()!!.presentationRevision
        val boundary = descendingTimelineComponent(10_000_000L)
        val name = OrderedMediaRows(database.orderedMediaDao(), MediaScope(volume, camera), MediaSortField.NAME,
            TimelineDirection.NEWEST_FIRST, revision)
        val deep = name.atOrdinal(DEEP)!!.position
        val root = OrderedMediaRows(database.orderedMediaDao(), MediaScope(volume, "", folderRoot = true),
            MediaSortField.DATE_TAKEN, TimelineDirection.NEWEST_FIRST, revision)
        val rootDeep = root.atOrdinal(ROOT - 10)!!.position
        val sample = Sample(
            albumCount = median { database.albumDao().contentCount(revision, volume, camera) },
            timelineCount = median { database.libraryDao().timelineCount() },
            timelineCountBefore = median {
                database.timelineDao().newestRowsBeforeCount(revision, boundary, boundary, volume, MediaKind.IMAGE, boundary)
            },
            nameCount = median { name.count() },
            nameOrdinal = median { name.ordinal(deep) },
            rootStart = median { assertEquals(60, root.start(60).size) },
            rootCount = median { assertTrue(root.count() in ROOT - 1..ROOT) },
            rootOrdinal = median { assertEquals(ROOT - 10, root.ordinal(rootDeep)) },
            hiddenRows = median { database.hiddenDao().hiddenRows() },
            commitMedian = 0.0, commitMax = 0.0,
        )
        val commits = (1..COMMITS).map { timedNanos { commit(database, epoch, nextId()) } / 1e6 }
        return sample.copy(commitMedian = commits.sorted()[commits.size / 2], commitMax = commits.max())
    }

    private suspend fun commit(database: LibraryDatabase, epoch: Long, id: Long) = assertTrue(database.libraryDao().commitExact(
        epoch, FULL_ACCESS, checkpoint(epoch), MediaItemEntity(volume, MediaKind.IMAGE, id, camera, "IMG_$id.jpg", "image/jpeg",
            1, 1, 0, id * 1_000, id, 1, id, epoch), MediaKind.IMAGE, id))

    private fun plans(database: LibraryDatabase, revision: Long): Map<String, List<String>> {
        val boundary = descendingTimelineComponent(10_000_000L)
        val anchor = TimelinePosition(10_000_000L, 10_000L, MediaKey.create(volume, MediaKind.IMAGE, 10_000).getOrNull()!!)
        return mapOf(
            "albumCount" to SimpleSQLiteQuery(AlbumSql.CONTENT_COUNT, arrayOf<Any>(revision, volume, camera)),
            "addedCount" to OrderedMediaSql(MediaScope(volume, camera), MediaSortField.DATE_ADDED, TimelineDirection.NEWEST_FIRST,
                revision).count(),
            "nameCount" to OrderedMediaSql(MediaScope(volume, camera), MediaSortField.NAME, TimelineDirection.NEWEST_FIRST,
                revision).count(),
            "nameCountBefore" to OrderedMediaSql(MediaScope(volume, camera), MediaSortField.NAME, TimelineDirection.NEWEST_FIRST,
                revision).countBefore(anchor),
            "timelineCountBefore" to SimpleSQLiteQuery(TimelineSql.NEWEST_COUNT_BEFORE,
                arrayOf<Any>(revision, boundary, boundary, volume, "IMAGE", boundary)),
            "rootStart" to OrderedMediaSql(MediaScope(volume, "", folderRoot = true), MediaSortField.DATE_TAKEN,
                TimelineDirection.NEWEST_FIRST, revision).start(60),
            "rootCount" to OrderedMediaSql(MediaScope(volume, "", folderRoot = true), MediaSortField.DATE_TAKEN,
                TimelineDirection.NEWEST_FIRST, revision).count(),
            "hiddenRows" to SimpleSQLiteQuery(HIDDEN_ROWS),
            "timelineStart" to SimpleSQLiteQuery(TimelineSql.NEWEST_START, arrayOf<Any>(revision, 60)),
            "albumStart" to SimpleSQLiteQuery(AlbumSql.CONTENT_START, arrayOf<Any>(revision, volume, camera, 60)),
        ).mapValues { (_, query) -> database.plan(query) }
    }

    private suspend fun median(block: suspend () -> Unit): Double {
        repeat(2) { block() }
        val samples = (1..RUNS).map { timedNanos { block() } / 1e6 }
        return samples.sorted()[samples.size / 2]
    }

    private inline fun timedNanos(block: () -> Unit): Long {
        val start = SystemClock.elapsedRealtimeNanos()
        block()
        return SystemClock.elapsedRealtimeNanos() - start
    }

    private fun checkpoint(epoch: Long) = VolumeCheckpointEntity(volume, "v1", 1, true, ReconcileState.READY, epoch)

    private suspend fun publish(database: LibraryDatabase): Long {
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(FULL_ACCESS)
        database.openHelper.writableDatabase.execSQL("""
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < $COUNT)
            INSERT INTO reconcile_staging (runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width,
                height, durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                candidateAccessEpoch, seenInFinalFence, nameSortKey)
            SELECT 'seed', '$volume', 'IMAGE', value,
                CASE WHEN value <= ${ROOT / 2} THEN NULL WHEN value <= $ROOT THEN ''
                     WHEN value <= $CAMERA + $ROOT THEN '$camera' ELSE 'Pictures/A' || (value % 60) || '/' END,
                'IMG_' || value || '.jpg', 'image/jpeg', 1, 1, 0, value * 1000, value, 1, (value * 7919) % 5000000, 0, 0,
                $epoch, 0, '1img_0' || length(value) || value || '.jpg'
            FROM n
        """.trimIndent())
        assertTrue(dao.publishSnapshot("seed", epoch, listOf(checkpoint(epoch))))
        return epoch
    }

    private companion object {
        const val TAG = "MJHiddenScale"
        const val COUNT = 50_000
        const val CAMERA = 20_000
        const val DEEP = 15_000
        const val HIDDEN = 50
        const val ROOT = 500
        const val RUNS = 15
        const val COMMITS = 15
        const val COUNT_LIMIT_MILLIS = 60.0
        const val COMMIT_LIMIT_MILLIS = 250.0
    }
}
