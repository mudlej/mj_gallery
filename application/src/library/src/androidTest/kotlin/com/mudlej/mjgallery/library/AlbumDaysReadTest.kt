package com.mudlej.mjgallery.library

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.AlbumDao
import com.mudlej.mjgallery.library.db.AlbumDayRow
import com.mudlej.mjgallery.library.db.AlbumSql
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumDaysReadTest {
    private lateinit var database: LibraryDatabase
    private val album = AlbumId("external_primary", "Pictures/Trips/")
    private val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)

    @Before fun create() {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
    }

    @After fun close() = database.close()

    @Test fun mainCallerGetsAnExactChronologicalIndexFromBoundedIndexedBatches() = runBlocking {
        publish()
        val dao = RecordingDao(database.albumDao())
        val reader = RoomAlbumReader(database, dao, Dispatchers.IO)
        val result = withContext(Dispatchers.Main) { reader.albumDays(album, "UTC") }.getOrNull()!!
        assertEquals(1061, result.itemCount)
        assertEquals(listOf(100L, 101L), (0 until result.size).map(result::epochDay))
        assertEquals(listOf(600, 461), (0 until result.size).map(result::count))
        assertEquals(listOf(512, 512, 37), dao.batchSizes)
        assertSame(result, withContext(Dispatchers.Main) { reader.albumDays(album, "UTC") }.getOrNull())
        assertEquals("The cached day index must avoid another traversal", 3, dao.batchSizes.size)
        val sql = AlbumSql.DAY_START.replace(":expectedRevision", result.presentationRevision.toString())
            .replace(":volumeName", "'external_primary'").replace(":relativePath", "'Pictures/Trips/'")
            .replace(":limit", ALBUM_DAY_BATCH_SIZE.toString())
        val plan = database.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }
        }
        assertTrue(plan.toString(), plan.any { "index_media_item_active_album" in it })
        assertFalse(plan.toString(), plan.any { "TEMP B-TREE" in it })
    }

    @Test fun cancellationBetweenBatchesStopsTraversalAndDoesNotCachePartialDays() = runBlocking {
        publish()
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val dao = RecordingDao(database.albumDao())
        dao.afterBatch = { reached.complete(Unit); release.await() }
        val reader = RoomAlbumReader(database, dao, Dispatchers.IO)
        val reading = async { reader.albumDays(album, "UTC") }
        reached.await()
        reading.cancelAndJoin()
        assertTrue(reading.isCancelled)
        assertEquals(listOf(512), dao.batchSizes)
        dao.afterBatch = {}
        val recovered = reader.albumDays(album, "UTC").getOrNull()!!
        assertEquals(1061, recovered.itemCount)
        assertEquals(listOf(512, 512, 512, 37), dao.batchSizes)
    }

    @Test fun accessRevisionChangesDuringTraversalRejectTheWholeIndex() = runBlocking {
        publish()
        val dao = RecordingDao(database.albumDao())
        dao.afterBatch = { database.libraryDao().beginScopeReplacement(scope) }
        val reader = RoomAlbumReader(database, dao, Dispatchers.IO)
        assertEquals(AlbumReaderFailure.STALE_GENERATION, reader.albumDays(album, "UTC").leftOrNull())
        assertEquals(listOf(512), dao.batchSizes)
        dao.afterBatch = {}
        publish()
        assertEquals(1061, reader.albumDays(album, "UTC").getOrNull()!!.itemCount)
    }

    private class RecordingDao(private val delegate: AlbumDao) : AlbumDao by delegate {
        val batchSizes = mutableListOf<Int>()
        var afterBatch: suspend () -> Unit = {}

        override suspend fun dayStart(expectedRevision: Long, volumeName: String, relativePath: String, limit: Int): List<AlbumDayRow> {
            assertNotSame("Album day computation must leave Main before reading batches", Looper.getMainLooper(), Looper.myLooper())
            assertEquals(ALBUM_DAY_BATCH_SIZE, limit)
            return delegate.dayStart(expectedRevision, volumeName, relativePath, limit).also { batchSizes += it.size; afterBatch() }
        }

        override suspend fun dayAfter(expectedRevision: Long, volumeName: String, relativePath: String,
            timelineSortInstant: Long, dateAddedSortValue: Long, kind: MediaKind, mediaStoreIdSortValue: Long,
            limit: Int): List<AlbumDayRow> {
            assertNotSame(Looper.getMainLooper(), Looper.myLooper())
            assertEquals(ALBUM_DAY_BATCH_SIZE, limit)
            return delegate.dayAfter(expectedRevision, volumeName, relativePath, timelineSortInstant, dateAddedSortValue,
                kind, mediaStoreIdSortValue, limit).also { batchSizes += it.size; afterBatch() }
        }
    }

    private suspend fun publish() {
        val projection = database.libraryDao()
        val epoch = projection.beginScopeReplacement(scope)
        projection.insertStaging((0 until 1062).map { index ->
            ReconcileStagingEntity(runId = "days", volumeName = album.volumeName,
                kind = if (index % 2 == 0) MediaKind.IMAGE else MediaKind.VIDEO, mediaStoreId = index / 2 + 1L,
                relativePath = if (index == 1061) "Pictures/Other/" else album.relativePath,
                displayName = "$index", mimeType = if (index % 2 == 0) "image/jpeg" else "video/mp4",
                width = 1, height = 1, durationMillis = 0,
                timelineInstant = (if (index < 600) 100 else 101) * 86_400_000L,
                dateAdded = 1, generationModified = 1, size = 1, candidateAccessEpoch = epoch)
        })
        assertTrue(projection.publishSnapshot("days", epoch,
            listOf(VolumeCheckpointEntity(album.volumeName, "v1", 1, true, ReconcileState.READY, epoch))))
    }
}
