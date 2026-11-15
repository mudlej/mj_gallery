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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
