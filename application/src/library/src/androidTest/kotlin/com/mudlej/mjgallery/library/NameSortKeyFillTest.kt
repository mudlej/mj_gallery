package com.mudlej.mjgallery.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.NAME_SORT_KEY_VERSION
import com.mudlej.mjgallery.domain.media.mediaNameSortKey
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NameSortKeyFillTest {
    private lateinit var database: LibraryDatabase
    private val sql get() = database.openHelper.writableDatabase

    @Before fun create(): Unit = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
        dao.insertStaging((1L..2_500L).map { id ->
            ReconcileStagingEntity(runId = "fill", volumeName = "external_primary", kind = MediaKind.IMAGE, mediaStoreId = id,
                relativePath = "Pictures/A${id % 7}/", displayName = "IMG_$id.JPG", mimeType = "image/jpeg", width = 1, height = 1,
                durationMillis = 0, timelineInstant = id * 1_000, dateAdded = id, generationModified = 1, size = id,
                candidateAccessEpoch = epoch)
        })
        assertTrue(dao.publishSnapshot("fill", epoch,
            listOf(VolumeCheckpointEntity("external_primary", "v1", 1, true, ReconcileState.READY, epoch))))
    }

    @After fun close() = database.close()

    @Test fun legacyRowsGetTheirKeysInShortWritesWithoutTouchingCollectionsAndOneRevision(): Unit = runBlocking {
        sql.execSQL("UPDATE media_item SET nameSortKey = ''")
        val collections = collections()
        val revision = database.albumDao().presentationSnapshot()!!.presentationRevision
        val republished = mutableListOf<Unit>()
        val fill = NameSortKeyFill(database, MutableStateFlow(LibraryState.Bootstrapping), { republished += Unit }, Dispatchers.IO, 0)

        assertTrue(fill.fill())
        assertEquals(0, count("media_item WHERE nameSortKey = ''"))
        (1L..2_500L step 97).forEach { assertEquals(mediaNameSortKey("IMG_$it.JPG"), key(it)) }
        assertEquals(collections, collections())
        assertEquals(revision + 1, database.albumDao().presentationSnapshot()!!.presentationRevision)
        assertEquals(NAME_SORT_KEY_VERSION, database.nameSortKeyDao().version())

        sql.execSQL("UPDATE media_item SET nameSortKey = '' WHERE mediaStoreId = 9")
        assertFalse("A recorded version stops later passes", fill.fill())
        assertEquals("", key(9))
        assertEquals(revision + 1, database.albumDao().presentationSnapshot()!!.presentationRevision)
    }

    @Test fun aRowRenamedSinceItWasReadKeepsTheKeyItsRenameWrote(): Unit = runBlocking {
        sql.execSQL("UPDATE media_item SET displayName = 'renamed.jpg', nameSortKey = '${mediaNameSortKey("renamed.jpg")}' WHERE mediaStoreId = 5")
        assertEquals(0, database.nameSortKeyDao().write("external_primary", MediaKind.IMAGE, 5, "IMG_5.JPG", mediaNameSortKey("IMG_5.JPG")))
        assertEquals(mediaNameSortKey("renamed.jpg"), key(5))
    }

    @Test fun anIndexWithCurrentKeysWritesNothingAndKeepsItsRevision(): Unit = runBlocking {
        val revision = database.albumDao().presentationSnapshot()!!.presentationRevision
        assertFalse(NameSortKeyFill(database, MutableStateFlow(LibraryState.Bootstrapping), {}, Dispatchers.IO, 0).fill())
        assertEquals(revision, database.albumDao().presentationSnapshot()!!.presentationRevision)
        assertEquals(NAME_SORT_KEY_VERSION, database.nameSortKeyDao().version())
    }

    @Test fun aFailingWriteIsContainedLeavesTriggersOnAndTheNextStartFinishesTheFill(): Unit = runBlocking {
        sql.execSQL("UPDATE media_item SET nameSortKey = ''")
        sql.execSQL("UPDATE collection_projection_control SET mediaNameKeyVersion = ''")
        countCollectionWrites()
        sql.execSQL("CREATE TRIGGER fail BEFORE UPDATE OF nameSortKey ON media_item WHEN NEW.mediaStoreId = 300 BEGIN SELECT RAISE(ABORT, 'full'); END")
        val uncaught = Collections.synchronizedList(ArrayList<Throwable>())
        val ready = MutableStateFlow<LibraryState>(LibraryState.Ready(FULL, 2_500, 1, visibility = LibraryVisibility(1, emptyMap())))
        val recorded = Collections.synchronizedList(ArrayList<DiagnosticEvent>())
        val sink = object : DiagnosticSink { override fun record(event: DiagnosticEvent) { recorded += event } }

        startAndJoin(NameSortKeyFill(database, ready, {}, Dispatchers.IO, 0, sink), uncaught)

        assertTrue(uncaught.toString(), uncaught.isEmpty())
        assertEquals(1, recorded.size)
        assertNotEquals(NAME_SORT_KEY_VERSION, database.nameSortKeyDao().version())
        assertEquals(1, count("collection_projection_control WHERE triggersEnabled = 1"))
        assertEquals(NameSortKeyFill.WRITE_CHUNK, 2_500 - count("media_item WHERE nameSortKey = ''"))

        sql.execSQL("DROP TRIGGER fail")
        val republished = AtomicInteger()
        startAndJoin(NameSortKeyFill(database, ready, { republished.incrementAndGet() }, Dispatchers.IO, 0, sink), uncaught)

        assertTrue(uncaught.toString(), uncaught.isEmpty())
        assertEquals(1, republished.get())
        assertEquals(NAME_SORT_KEY_VERSION, database.nameSortKeyDao().version())
        assertEquals(0, count("media_item WHERE nameSortKey = ''"))
        (1L..2_500L step 97).forEach { assertEquals(mediaNameSortKey("IMG_$it.JPG"), key(it)) }
        assertEquals(1, count("collection_projection_control WHERE triggersEnabled = 1"))
        assertEquals(0, count("touched"))
    }

    @Test fun theFillNeverRunsTheCollectionTriggers(): Unit = runBlocking {
        sql.execSQL("UPDATE media_item SET nameSortKey = ''")
        countCollectionWrites()
        assertTrue(NameSortKeyFill(database, MutableStateFlow(LibraryState.Bootstrapping), {}, Dispatchers.IO, 0).fill())
        assertEquals(0, count("touched"))
        assertEquals(1, count("collection_projection_control WHERE triggersEnabled = 1"))
        sql.execSQL("UPDATE media_item SET displayName = displayName WHERE mediaStoreId = 1")
        assertTrue("the counting triggers see an ordinary write", count("touched") > 0)
    }

    private fun countCollectionWrites() {
        sql.execSQL("CREATE TABLE touched (name TEXT)")
        for (table in listOf("album_aggregate", "folder_membership")) for (event in listOf("INSERT", "UPDATE", "DELETE")) {
            sql.execSQL("CREATE TRIGGER count_${table}_$event AFTER $event ON $table BEGIN INSERT INTO touched VALUES ('$table'); END")
        }
    }

    private suspend fun startAndJoin(fill: NameSortKeyFill, uncaught: MutableList<Throwable>) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, failure -> uncaught += failure })
        fill.start(scope)
        scope.coroutineContext.job.children.toList().forEach { it.join() }
        scope.cancel()
    }

    private fun key(id: Long) = database.openHelper.readableDatabase
        .query("SELECT nameSortKey FROM media_item WHERE mediaStoreId = $id").use { it.moveToFirst(); it.getString(0) }

    private fun count(from: String) = database.openHelper.readableDatabase
        .query("SELECT COUNT(*) FROM $from").use { it.moveToFirst(); it.getInt(0) }

    private fun collections(): List<String> = listOf("album_aggregate", "folder_node", "folder_membership").flatMap { table ->
        database.openHelper.readableDatabase.query("SELECT * FROM $table ORDER BY 1, 2, 3").use { cursor ->
            buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).joinToString { cursor.getString(it) ?: "null" }) }
        }
    }
}
