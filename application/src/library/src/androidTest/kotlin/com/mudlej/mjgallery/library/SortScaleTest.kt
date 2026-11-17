package com.mudlej.mjgallery.library

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.room.testing.MigrationTestHelper
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MIGRATION_12_13
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SortScaleTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val names = listOf("sort-scale-a.db", "sort-scale-b.db", "sort-scale-c.db")
    private val volume = "external_primary"
    private val camera = "DCIM/Camera/"

    @After fun delete() = names.forEach(context::deleteDatabase)

    @Test fun migrationAddsItsIndexesQuicklyAtFiftyThousandItems() {
        val name = "sort-scale-v12.db"
        context.deleteDatabase(name)
        val db = helper.createDatabase(name, 12)
        db.execSQL("""
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < $COUNT)
            INSERT INTO media_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch,
                timelineSortInstant, dateAddedSortValue, mediaStoreIdSortValue)
            SELECT '$volume', 'IMAGE', value, ${PATH_SQL}, 'IMG_' || value || '.jpg', 'image/jpeg', 1, 1, 0,
                value * 1000, $ADDED_SQL, 1, $SIZE_SQL, 1, 9223372036854775807 - value * 1000,
                9223372036854775807 - ($ADDED_SQL), 9223372036854775807 - value
            FROM n
        """.trimIndent())
        val migration = timed {
            db.beginTransaction()
            try {
                MIGRATION_12_13.migrate(db)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        db.query("SELECT COUNT(*) FROM media_item WHERE nameSortKey = ''").use { it.moveToFirst(); assertEquals(COUNT, it.getInt(0)) }
        db.close()
        context.deleteDatabase(name)
        Log.i(TAG, "migration12to13=${migration}ms rows=$COUNT")
        assertTrue("migration took $migration ms", migration < MIGRATION_LIMIT_MILLIS)
    }

    @Test fun bulkWritesFillAndEveryOrderStayShortAtFiftyThousandItems(): Unit = runBlocking {
        names.forEach(context::deleteDatabase)
        val (withoutIndexes, exactWithout) = variant(names[1], SORT_INDEX_NAMES + TIMELINE_INDEX)
        val (withoutTimeline, exactWithoutTimeline) = variant(names[2], listOf(TIMELINE_INDEX))
        val database = buildLibraryDatabase(context, names[0])
        try {
            var epoch = 0L
            val withIndexes = timed { epoch = publish(database) }
            val exactWith = exactCommits(database, epoch)
            Log.i(TAG, "bulkInsert50k allFourIndexes=${withIndexes}ms withoutTimelineIndex=${withoutTimeline}ms " +
                "withoutAnySortIndex=${withoutIndexes}ms")
            Log.i(TAG, "exactCommit median(max) allFour=${exactWith.median()}(${exactWith.max()})ms " +
                "withoutTimelineIndex=${exactWithoutTimeline.median()}(${exactWithoutTimeline.max()})ms " +
                "withoutAny=${exactWithout.median()}(${exactWithout.max()})ms")
            assertTrue("a new photo's commit took ${exactWith.median()} ms", exactWith.median() < EXACT_LIMIT_MILLIS)
            assertTrue("the slowest new photo's commit took ${exactWith.max()} ms", exactWith.max() < EXACT_MAX_LIMIT_MILLIS)
            assertTrue("bulk insert took $withIndexes ms", withIndexes < BULK_LIMIT_MILLIS)
            assertTrue("indexes made the bulk insert ${withIndexes}ms against ${withoutIndexes}ms",
                withIndexes < withoutIndexes * 3 + 1_000)

            fill(database)
            reads(database)
            timeline(database, epoch)
        } finally { database.close() }
    }

    private suspend fun variant(name: String, dropped: List<String>): Pair<Long, List<Long>> {
        val database = buildLibraryDatabase(context, name)
        return try {
            database.openHelper.writableDatabase.apply { dropped.forEach { execSQL("DROP INDEX $it") } }
            var epoch = 0L
            timed { epoch = publish(database) } to exactCommits(database, epoch)
        } finally { database.close() }
    }

    private suspend fun timeline(database: LibraryDatabase, epoch: Long) {
        val report = StringBuilder()
        val total = COUNT + EXACT
        for (direction in TimelineDirection.entries) {
            val reader = OrderedTimelineReader(database, Dispatchers.IO)
            val query = com.mudlej.mjgallery.domain.media.TimelineQuery(direction, "UTC", MediaSortField.DATE_ADDED)
            lateinit var opened: TimelineGeneration
            val open = timed { opened = reader.open(query, TimelineTarget.Start).getOrNull()!! }
            assertEquals(total, opened.itemCount)
            val days = timed { assertEquals(total, reader.prepareNavigation(query).getOrNull()!!.itemCount) }
            val cachedDays = timed { reader.prepareNavigation(query).getOrNull()!! }
            val far = timed { assertEquals(TIMELINE_DEEP, reader.open(query, TimelineTarget.Ordinal(TIMELINE_DEEP, opened.snapshot))
                .getOrNull()!!.resolvedTarget!!.globalOrdinal) }
            val revision = opened.presentationRevision
            val rows = OrderedMediaRows(database.orderedMediaDao(), MediaScope.TIMELINE, MediaSortField.DATE_ADDED, direction, revision)
            val deep = rows.atOrdinal(TIMELINE_DEEP)!!
            val page = timed { assertEquals(60, rows.after(deep.position, 60).size) }
            var ordinal = -1
            val count = timed { ordinal = rows.ordinal(deep.position) }
            assertEquals(TIMELINE_DEEP, ordinal)
            val media = timed { assertEquals(TIMELINE_DEEP, reader.open(query, TimelineTarget.Media(deep.media.key, deep.position))
                .getOrNull()!!.resolvedTarget!!.globalOrdinal) }
            report.append("$direction open=${open}ms days=${days}ms cachedDays=${cachedDays}ms farSeek=${far}ms deepPage=${page}ms " +
                "ordinal=${count}ms mediaTarget=${media}ms; ")
            assertTrue("$direction open took $open ms", open < TIMELINE_OPEN_LIMIT_MILLIS)
            assertTrue("$direction day scan took $days ms", days < TIMELINE_SCAN_LIMIT_MILLIS)
            assertTrue("$direction far seek took $far ms", far < ORDINAL_LIMIT_MILLIS)
            assertTrue("$direction deep page took $page ms", page < PAGE_LIMIT_MILLIS)
            assertTrue("$direction cached days took $cachedDays ms", cachedDays < PAGE_LIMIT_MILLIS)
            assertTrue("$direction ordinal took $count ms", count < ORDINAL_LIMIT_MILLIS)
            assertTrue("$direction media target took $media ms", media < ORDINAL_LIMIT_MILLIS)
        }
        val reader = OrderedTimelineReader(database, Dispatchers.IO)
        val query = com.mudlej.mjgallery.domain.media.TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC", MediaSortField.DATE_ADDED)
        reader.prepareNavigation(query).getOrNull()!!
        val id = COUNT + EXACT + 1L
        val commit = timed {
            assertTrue(database.libraryDao().commitExact(epoch, FULL_ACCESS, checkpoint(epoch),
                com.mudlej.mjgallery.library.db.MediaItemEntity(volume, com.mudlej.mjgallery.domain.media.MediaKind.IMAGE, id,
                    camera, "IMG_$id.jpg", "image/jpeg", 1, 1, 0, id * 1_000, 10_000_000, 1, id, epoch),
                com.mudlej.mjgallery.domain.media.MediaKind.IMAGE, id))
        }
        lateinit var reopened: TimelineGeneration
        val reopen = timed { reopened = reader.open(query, TimelineTarget.Start).getOrNull()!! }
        assertEquals(id, reopened.initialItems.first().media.key.mediaStoreId)
        val rescan = timed { assertEquals(total + 1, reader.prepareNavigation(query).getOrNull()!!.itemCount) }
        Log.i(TAG, "timeline50k $report")
        Log.i(TAG, "timeline50k newPhoto commit=${commit}ms reopenWithItFirst=${reopen}ms dayRescan=${rescan}ms")
        assertTrue("the day rescan took $rescan ms", rescan < TIMELINE_SCAN_LIMIT_MILLIS)
        assertTrue("the new photo's commit took $commit ms", commit < EXACT_MAX_LIMIT_MILLIS)
        assertTrue("the reopen took $reopen ms", reopen < TIMELINE_OPEN_LIMIT_MILLIS)
    }

    private suspend fun fill(database: LibraryDatabase) {
        database.withTransaction {
            database.libraryDao().setCollectionTriggers(false)
            database.openHelper.writableDatabase.execSQL("UPDATE media_item SET nameSortKey = ''")
            database.openHelper.writableDatabase.execSQL("UPDATE collection_projection_control SET mediaNameKeyVersion = ''")
            database.libraryDao().setCollectionTriggers(true)
        }
        val probes = ArrayList<Long>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val probe = scope.launch {
            while (isActive) {
                probes += timed { database.withTransaction { database.libraryDao().accessState() } }
                delay(5)
            }
        }
        val total = try {
            timed { assertTrue(NameSortKeyFill(database, MutableStateFlow(LibraryState.Bootstrapping), {}, Dispatchers.IO, 0).fill()) }
        } finally {
            probe.cancel()
            probe.join()
            scope.cancel()
        }
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM media_item WHERE nameSortKey = ''")
            .use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        val longest = probes.maxOrNull() ?: 0
        Log.i(TAG, "fill50k total=${total}ms chunks=${COUNT / NameSortKeyFill.CHUNK} probes=${probes.size} longestWriteWait=${longest}ms " +
            "medianWriteWait=${probes.sorted().getOrNull(probes.size / 2)}ms")
        assertTrue("fill took $total ms", total < FILL_LIMIT_MILLIS)
        assertTrue("a write waited $longest ms behind the fill", longest < WRITE_WAIT_LIMIT_MILLIS)
    }

    private suspend fun reads(database: LibraryDatabase) {
        val revision = database.albumDao().presentationSnapshot()!!.presentationRevision
        val report = StringBuilder()
        for (field in MediaSortField.entries) for (direction in TimelineDirection.entries) {
            val rows = OrderedMediaRows(database.orderedMediaDao(), MediaScope(volume, camera), field, direction, revision)
            lateinit var deep: SortedRow
            val atOrdinal = timed { deep = rows.atOrdinal(DEEP)!! }
            var ordinal = -1
            val first = timed { assertEquals(60, rows.start(60).size) }
            val page = timed { assertEquals(60, rows.after(deep.position, 60).size) }
            val count = timed { ordinal = rows.ordinal(deep.position) }
            assertEquals(DEEP, ordinal)
            report.append("$field/$direction first=${first}ms deepPage=${page}ms ordinal=${count}ms atOrdinal=${atOrdinal}ms; ")
            assertTrue("$field $direction first page took $first ms", first < PAGE_LIMIT_MILLIS)
            assertTrue("$field $direction deep page took $page ms", page < PAGE_LIMIT_MILLIS)
            assertTrue("$field $direction ordinal took $count ms", count < ORDINAL_LIMIT_MILLIS)
            assertTrue("$field $direction offset took $atOrdinal ms", atOrdinal < ORDINAL_LIMIT_MILLIS)
        }
        val albums = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)
        val album = com.mudlej.mjgallery.domain.media.AlbumId(volume, camera)
        val addedDays = timed { assertEquals(CAMERA + EXACT, albums.albumDays(album, "UTC", MediaSortField.DATE_ADDED).getOrNull()!!.itemCount) }
        val takenDays = timed { assertEquals(CAMERA + EXACT, albums.albumDays(album, "UTC", MediaSortField.DATE_TAKEN).getOrNull()!!.itemCount) }
        val openByName = timed { albums.openAlbum(album, "UTC", field = MediaSortField.NAME).getOrNull()!! }
        Log.i(TAG, "album20k $report")
        Log.i(TAG, "album20k days dateAdded=${addedDays}ms dateTaken=${takenDays}ms openByName=${openByName}ms")
        assertTrue("date added days took $addedDays ms", addedDays < DAYS_LIMIT_MILLIS)
        assertTrue("date taken days took $takenDays ms", takenDays < DAYS_LIMIT_MILLIS)
        assertTrue("opening by name took $openByName ms", openByName < TIMELINE_OPEN_LIMIT_MILLIS)

        val folders = StringBuilder()
        for ((path, size) in listOf(camera to CAMERA + EXACT, "Pictures/A7/" to 500)) {
            val before = timed { assertEquals(60, oldFolderStart(database, revision, path)) }
            val beforeCount = timed { assertEquals(size, oldFolderCount(database, revision, path)) }
            val rows = OrderedMediaRows(database.orderedMediaDao(), MediaScope(volume, path), MediaSortField.DATE_TAKEN,
                TimelineDirection.NEWEST_FIRST, revision)
            val after = timed { assertEquals(60, rows.start(60).size) }
            val afterCount = timed { assertEquals(size, rows.count()) }
            folders.append("$path($size) old start=${before}ms count=${beforeCount}ms new start=${after}ms count=${afterCount}ms; ")
            assertTrue("new folder start took $after ms", after < PAGE_LIMIT_MILLIS)
        }
        Log.i(TAG, "folderMedia $folders")
    }

    private suspend fun exactCommits(database: LibraryDatabase, epoch: Long): List<Long> = (1L..EXACT.toLong()).map { n ->
        val id = COUNT + n
        timed {
            assertTrue(database.libraryDao().commitExact(epoch, FULL_ACCESS, checkpoint(epoch),
                com.mudlej.mjgallery.library.db.MediaItemEntity(volume, com.mudlej.mjgallery.domain.media.MediaKind.IMAGE, id,
                    camera, "IMG_$id.jpg", "image/jpeg", 1, 1, 0, id * 1_000, id, 1, id, epoch),
                com.mudlej.mjgallery.domain.media.MediaKind.IMAGE, id))
        }
    }

    private fun List<Long>.median() = sorted()[size / 2]

    private fun checkpoint(epoch: Long) = com.mudlej.mjgallery.library.db.VolumeCheckpointEntity(
        volume, "v1", 1, true, com.mudlej.mjgallery.library.db.ReconcileState.READY, epoch)

    private suspend fun publish(database: LibraryDatabase): Long {
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(FULL_ACCESS)
        database.openHelper.writableDatabase.execSQL("""
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < $COUNT)
            INSERT INTO reconcile_staging (runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width,
                height, durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                candidateAccessEpoch, seenInFinalFence, nameSortKey)
            SELECT 'seed', '$volume', 'IMAGE', value, $PATH_SQL, 'IMG_' || value || '.jpg', 'image/jpeg', 1, 1, 0,
                value * 1000, $ADDED_SQL, 1, $SIZE_SQL, 0, 0, $epoch, 0, '1img_0' || length(value) || value || '.jpg'
            FROM n
        """.trimIndent())
        assertTrue(dao.publishSnapshot("seed", epoch, listOf(checkpoint(epoch))))
        return epoch
    }

    private fun oldFolderStart(database: LibraryDatabase, revision: Long, path: String) =
        database.openHelper.readableDatabase.query(SimpleSQLiteQuery(OLD_SELECT + OLD_DIRECT + OLD_ORDER,
            arrayOf<Any>(revision, volume, path, path, path))).use { it.count }

    private fun oldFolderCount(database: LibraryDatabase, revision: Long, path: String) =
        database.openHelper.readableDatabase.query(SimpleSQLiteQuery("SELECT COUNT(*) $OLD_DIRECT",
            arrayOf<Any>(revision, volume, path, path, path))).use { it.moveToFirst(); it.getInt(0) }

    private inline fun timed(block: () -> Unit): Long {
        val start = SystemClock.elapsedRealtime()
        block()
        return SystemClock.elapsedRealtime() - start
    }

    private companion object {
        const val TAG = "MJSortScale"
        const val COUNT = 50_000
        const val CAMERA = 20_000
        const val DEEP = 15_000
        const val EXACT = 40
        const val PATH_SQL = "CASE WHEN value <= $CAMERA THEN 'DCIM/Camera/' ELSE 'Pictures/A' || (value % 60) || '/' END"
        const val ADDED_SQL = "(value / 4) * 60 + value % 3"
        const val SIZE_SQL = "(value * 7919) % 5000000"
        val SORT_INDEX_NAMES = listOf("index_media_item_album_added", "index_media_item_album_name", "index_media_item_album_size")
        const val MIGRATION_LIMIT_MILLIS = 1_000L
        const val BULK_LIMIT_MILLIS = 7_000L
        const val FILL_LIMIT_MILLIS = 60_000L
        const val WRITE_WAIT_LIMIT_MILLIS = 300L
        const val PAGE_LIMIT_MILLIS = 50L
        const val EXACT_LIMIT_MILLIS = 40L
        const val EXACT_MAX_LIMIT_MILLIS = 100L
        const val TIMELINE_DEEP = 45_000
        const val TIMELINE_INDEX = "index_media_item_timeline_added"
        const val TIMELINE_OPEN_LIMIT_MILLIS = 50L
        const val TIMELINE_SCAN_LIMIT_MILLIS = 800L
        const val ORDINAL_LIMIT_MILLIS = 60L
        const val DAYS_LIMIT_MILLIS = 500L
        const val OLD_SELECT = """
            SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType, m.width, m.height, m.durationMillis,
                   m.timelineInstant, m.dateAdded, m.generationModified, m.size
        """
        const val OLD_DIRECT = """
            FROM media_item AS m
            JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
              AND a.albumMetadataReady = 1 AND a.presentationRevision = ? AND a.accessEpoch = m.accessEpoch
            JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1
              AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
            WHERE m.volumeName = ?
              AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
              AND NOT EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = m.volumeName
                AND h.kind = m.kind AND h.mediaStoreId = m.mediaStoreId AND h.dateAdded = m.dateAdded)
              AND ((? = '' AND (m.relativePath IS NULL OR m.relativePath = '')) OR (? != '' AND m.relativePath = ?))
        """
        const val OLD_ORDER = """
            ORDER BY m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind, m.mediaStoreIdSortValue LIMIT 60
        """
    }
}
