package com.mudlej.mjgallery.library

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.asDesignA
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenAlbumScaleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "hidden-album-scale.db"
    private val volume = "external_primary"
    private val private = "Pictures/Private/"
    private val album = AlbumId(volume, private)
    private val nextId = AtomicLong(100_000)

    @After fun delete() {
        context.deleteDatabase(name)
        context.deleteDatabase("$name-2")
    }

    @Test fun readsAndWritesWithAHiddenTwentyThousandItemAlbumCostWhatTheyCostWithout(): Unit = runBlocking {
        val firstIndex = (1..3).map { freshIndex(hiddenAlbum = false) }.sorted()[1]
        val firstIndexHidden = (1..3).map { freshIndex(hiddenAlbum = true) }.sorted()[1]
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            val epoch = seed(database)
            settle(database)
            val hidden = RoomHiddenMedia(database) {}
            val shownRuns = ArrayList<Map<String, Double>>()
            val hiddenRuns = ArrayList<Map<String, Double>>()
            val hides = ArrayList<Long>()
            val unhides = ArrayList<Long>()
            val commitShown = ArrayList<Long>()
            val commitElsewhere = ArrayList<Long>()
            val commitInto = ArrayList<Long>()
            repeat(RUNS) {
                shownRuns += measure(database)
                repeat(4) { commitShown += timed { commitNewPhoto(database, epoch, "DCIM/Camera/") } }
                hides += timed { assertTrue(hidden.hideAlbum(album) >= 20_000) }
                assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()!!.status)
                hiddenRuns += measure(database)
                repeat(4) {
                    commitElsewhere += timed { commitNewPhoto(database, epoch, "DCIM/Camera/") }
                    commitInto += timed { commitNewPhoto(database, epoch, private) }
                }
                assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()!!.status)
                assertEquals(database.libraryDao().timelineCount(), database.timelineDao().presentationSnapshot()!!.itemCount)
                unhides += timed { assertTrue(hidden.unhideAlbum(album) >= 20_000) }
                assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()!!.status)
            }
            hidden.hideAlbum(album)
            val (pageRead, page) = timedValue { hidden.read().getOrNull()!! }
            assertEquals(20_000 + 4 * RUNS, page.albums.single().itemCount)
            val (albumRead, content) = timedValue { hidden.readHiddenAlbumContent(album).getOrNull()!! }
            assertEquals(20_000 + 4 * RUNS, content.items.size)
            assertEquals(content.items.size, content.unhideCount)
            val hide = hides.sorted()[RUNS / 2]
            val unhide = unhides.sorted()[RUNS / 2]
            val shown = shownRuns.first().keys.associateWith { key -> shownRuns.map { it.getValue(key) }.sorted()[RUNS / 2] }
            val hiddenReads = shownRuns.first().keys.associateWith { key -> hiddenRuns.map { it.getValue(key) }.sorted()[RUNS / 2] }

            database.close()
            val upgrade = upgradeFromDesignA()
            Log.i(TAG, "firstIndex50k=${firstIndex}ms firstIndex50kWith20kHiddenAlbum=${firstIndexHidden}ms " +
                "commitNoAlbum=${commitShown.sorted()[commitShown.size / 2]}ms commitHiddenAlbumElsewhere=${commitElsewhere.sorted()[commitElsewhere.size / 2]}ms " +
                "commitIntoHiddenAlbum=${commitInto.sorted()[commitInto.size / 2]}ms hideAlbum20k=${hide}ms (max ${hides.max()}) " +
                "unhideAlbum20k=${unhide}ms (max ${unhides.max()}) hiddenPageRead=${pageRead}ms " +
                "hiddenAlbumRead=${albumRead}ms firstOpenFromDesignA=${upgrade}ms")
            for (key in shown.keys) Log.i(TAG, "read $key noAlbum=${shown[key]}ms hiddenAlbum=${hiddenReads[key]}ms")
            assertTrue("hiding the album took $hide ms", hide < WRITE_LIMIT_MILLIS)
            assertTrue("unhiding the album took $unhide ms", unhide < WRITE_LIMIT_MILLIS)
        } finally { if (database.isOpen) database.close() }
    }

    @Test fun hidingAnAlbumSpreadOverYearsIsOneShortWriteAndKeepsDayCountsExact(): Unit = runBlocking {
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            seed(database, spacingMillis = 3_600_000L)
            settle(database, ZONE)
            assertTrue(count("timeline_day_aggregate", database) > 2_000)
            val hidden = RoomHiddenMedia(database) {}
            val hides = ArrayList<Long>()
            val unhides = ArrayList<Long>()
            repeat(RUNS) {
                hides += timed { assertTrue(hidden.hideAlbum(album) >= 20_000) }
                assertDaysMatchRebuild(database)
                unhides += timed { assertTrue(hidden.unhideAlbum(album) >= 20_000) }
                assertDaysMatchRebuild(database)
            }
            val hide = hides.sorted()[RUNS / 2]
            val unhide = unhides.sorted()[RUNS / 2]
            Log.i(TAG, "spreadOverYears hideAlbum20k=${hide}ms (max ${hides.max()}) unhideAlbum20k=${unhide}ms (max ${unhides.max()})")
            assertTrue("hiding the album took $hide ms", hide < WRITE_LIMIT_MILLIS)
            assertTrue("unhiding the album took $unhide ms", unhide < WRITE_LIMIT_MILLIS)
        } finally { if (database.isOpen) database.close() }
    }

    private suspend fun assertDaysMatchRebuild(database: LibraryDatabase) {
        assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()!!.status)
        val incremental = days(database)
        database.openHelper.writableDatabase.execSQL("UPDATE timeline_day_state SET status = 'DIRTY'")
        settle(database, ZONE)
        assertEquals(days(database), incremental)
    }

    private fun days(database: LibraryDatabase): Map<Long, Int> = database.openHelper.readableDatabase
        .query("SELECT epochDay, itemCount FROM timeline_day_aggregate WHERE itemCount > 0").use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getLong(0), cursor.getInt(1)) }
        }

    private suspend fun measure(database: LibraryDatabase): Map<String, Double> {
        val result = LinkedHashMap<String, Double>()
        val revision = database.timelineDao().presentationSnapshot()!!.presentationRevision
        val count = database.timelineDao().presentationSnapshot()!!.itemCount
        suspend fun time(label: String, block: suspend () -> Unit) {
            block()
            val start = System.nanoTime()
            block()
            result[label] = (System.nanoTime() - start) / 100_000 / 10.0
        }
        val taken = RoomTimelineReader(database, database.timelineDao())
        val added = OrderedTimelineReader(database, Dispatchers.IO)
        for (field in listOf(MediaSortField.DATE_TAKEN, MediaSortField.DATE_ADDED)) for (direction in TimelineDirection.entries) {
            val reader: TimelineReader = if (field == MediaSortField.DATE_TAKEN) taken else added
            val query = TimelineQuery(direction, "UTC", field)
            val tag = "$field/$direction"
            lateinit var opened: TimelineGeneration
            time("$tag firstPage") { opened = reader.open(query, TimelineTarget.Start).getOrNull()!! }
            assertEquals(count, opened.itemCount)
            time("$tag farSeek") { reader.open(query, TimelineTarget.Ordinal(count * 3 / 4, opened.snapshot)).getOrNull()!! }
            time("$tag dayIndexCached") { reader.prepareNavigation(query).getOrNull()!! }
            if (field == MediaSortField.DATE_ADDED) {
                val rows = OrderedMediaRows(database.orderedMediaDao(), MediaScope.TIMELINE, field, direction, revision)
                val deep = rows.atOrdinal(count * 3 / 4)!!
                time("$tag count") { assertEquals(count, rows.count()) }
                time("$tag ordinal") { assertEquals(count * 3 / 4, rows.ordinal(deep.position)) }
            }
        }
        val deep = database.timelineDao().newestRows(revision, count * 3 / 4 + 1).last()
        time("DATE_TAKEN count") { assertEquals(count, database.libraryDao().timelineCount()) }
        time("DATE_TAKEN ordinal") {
            assertEquals(count * 3 / 4, database.timelineDao().newestRowsBeforeCount(revision, Long.MAX_VALUE - deep.timelineInstant,
                Long.MAX_VALUE - deep.dateAdded, deep.volumeName, deep.kind, Long.MAX_VALUE - deep.mediaStoreId))
        }
        time("DATE_TAKEN dayIndexScan") {
            database.openHelper.writableDatabase.execSQL("UPDATE timeline_day_state SET status = 'DIRTY'")
            taken.prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")).getOrNull()!!
        }
        time("albumCatalog") { database.albumDao().catalogStart(revision, 60) }
        val trips = AlbumId(volume, "Pictures/Trips/A7/")
        time("albumOpen") {
            val rows = AlbumContentRows(database.albumDao(), database.orderedMediaDao(), trips, revision, TimelineDirection.NEWEST_FIRST,
                MediaSortField.DATE_TAKEN)
            rows.count()
            rows.start(100)
        }
        time("foldersRoot") { database.folderDao().childrenEnglishStart(revision, volume, "", 50) }
        time("foldersPictures") {
            database.folderDao().childrenEnglishStart(revision, volume, "Pictures/", 100)
            database.folderDao().descendantCount(revision, volume, "Pictures/")
        }
        val viewer = RoomViewerReader(database)
        time("viewerWindow") {
            withContext(Dispatchers.Main) {
                viewer.observe(MediaCollection(MediaCollectionMembership.Timeline), deep.position()).first().getOrNull()!!
            }
        }
        val keys = database.timelineDao().newestRows(revision, 200).map { MediaKey.create(it.volumeName, it.kind, it.mediaStoreId).getOrNull()!! }
        val selection = RoomMediaSelectionReader(database)
        time("selection200") { withContext(Dispatchers.Main) { selection.observe(MediaSelectionScope.Timeline, keys.toSet()).first().getOrNull()!! } }
        settle(database)
        return result
    }

    private suspend fun upgradeFromDesignA(): Long {
        context.deleteDatabase(name)
        buildLibraryDatabase(context, name).let { database ->
            seed(database)
            settle(database)
            RoomHiddenMedia(database) {}.hideAlbum(album)
            asDesignA(database)
            assertEquals(20_000, count("hidden_item", database))
            database.close()
        }
        val start = SystemClock.elapsedRealtime()
        val database = buildLibraryDatabase(context, name)
        return try {
            database.openHelper.writableDatabase
            (SystemClock.elapsedRealtime() - start).also {
                assertEquals(0, count("hidden_item", database))
                assertEquals(30_000, database.timelineDao().presentationSnapshot()!!.itemCount)
                assertEquals(20_000, count("folder_membership WHERE folderRelativePath = '$private'", database))
            }
        } finally { database.close() }
    }

    private suspend fun freshIndex(hiddenAlbum: Boolean): Long {
        context.deleteDatabase("$name-2")
        val database = buildLibraryDatabase(context, "$name-2")
        return try {
            if (hiddenAlbum) database.openHelper.writableDatabase.execSQL("INSERT INTO hidden_album VALUES ('$volume', '$private', 1)")
            timed { seed(database) }.also {
                assertEquals(if (hiddenAlbum) 30_000 else 50_000, database.timelineDao().presentationSnapshot()!!.itemCount)
            }
        } finally {
            database.close()
            context.deleteDatabase("$name-2")
        }
    }

    private suspend fun seed(database: LibraryDatabase, spacingMillis: Long = 1_000L): Long {
        val publication = database.libraryDao()
        val epoch = publication.beginScopeReplacement(FULL_ACCESS)
        database.openHelper.writableDatabase.execSQL("""
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < 50000)
            INSERT INTO reconcile_staging (
                runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                candidateAccessEpoch, seenInFinalFence
            )
            SELECT 'seed', '$volume', 'IMAGE', value,
                   CASE WHEN value % 5 < 2 THEN '$private' ELSE 'Pictures/Trips/A' || (value % 60) || '/' END,
                   CAST(value AS TEXT), 'image/jpeg', 1, 1, 0, value * $spacingMillis, value, 1, 1, 0, 0, $epoch, 0
            FROM n
        """.trimIndent())
        assertTrue(publication.publishSnapshot("seed", epoch, listOf(checkpoint(epoch))))
        return epoch
    }

    private suspend fun settle(database: LibraryDatabase, zone: String = "UTC") {
        RoomTimelineReader(database, database.timelineDao())
            .prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, zone)).getOrNull()!!
        assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()!!.status)
    }

    private suspend fun medianCommit(database: LibraryDatabase, epoch: Long, path: String) =
        (1..20).map { timed { commitNewPhoto(database, epoch, path) } }.sorted()[10]

    private suspend fun commitNewPhoto(database: LibraryDatabase, epoch: Long, path: String) {
        val id = nextId.incrementAndGet()
        assertTrue(database.libraryDao().commitExact(epoch, FULL_ACCESS, checkpoint(epoch),
            MediaItemEntity(volume, MediaKind.IMAGE, id, path, "IMG_$id.jpg", "image/jpeg", 1, 1, 0, id * 1_000, id, 1, 1, epoch),
            MediaKind.IMAGE, id))
    }

    private fun checkpoint(epoch: Long) = VolumeCheckpointEntity(volume, "v1", 1, true, ReconcileState.READY, epoch)

    private suspend fun timed(block: suspend () -> Unit): Long = timedValue(block).first

    private suspend fun <T> timedValue(block: suspend () -> T): Pair<Long, T> {
        val start = SystemClock.elapsedRealtime()
        val value = block()
        return (SystemClock.elapsedRealtime() - start) to value
    }

    private fun count(from: String, database: LibraryDatabase): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $from").use { it.moveToFirst(); it.getInt(0) }

    private companion object {
        const val TAG = "MJHiddenAlbum"
        const val WRITE_LIMIT_MILLIS = 100L
        const val RUNS = 7
        const val ZONE = "Europe/Paris"
    }
}
