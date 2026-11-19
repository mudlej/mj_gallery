package com.mudlej.mjgallery.library

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.PendingDateEntity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureDateGatewayTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    private val folder = "Pictures/mj-date-test-${UUID.randomUUID()}/"
    private val embedded = 1_500_000_000_000L
    private val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java)
        .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
    private val gateway = AndroidMediaStoreGateway(context, Dispatchers.IO, database.captureDateDao())

    @After fun close() {
        context.contentResolver.delete(MediaStore.Images.Media.getContentUri(volume),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(folder))
        database.close()
    }

    @Test fun pendingAndChangedFilesKeepTheirFileDateAndEveryOtherCachedDateIsUsedAcrossBatches(): Unit = runBlocking {
        val before = gateway.currentFence(setOf(volume)).getOrNull()!!.volumes.getValue(volume)
        val inserted = context.contentResolver.bulkInsert(MediaStore.Images.Media.getContentUri(volume), Array(COUNT) { index ->
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "d$index.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            }
        })
        assertEquals(COUNT, inserted)
        val files = files()
        assertEquals(COUNT, files.size)
        val waiting = files[COUNT - 3]
        val changed = files[COUNT - 2]
        val dao = database.captureDateDao()
        dao.upsert(files.map { file ->
            CaptureDateEntity(volume, MediaKind.IMAGE, file.id, file.modified, if (file == changed) file.size + 1 else file.size, embedded, false)
        })
        dao.upsertPending(listOf(PendingDateEntity(volume, MediaKind.IMAGE, waiting.id, waiting.generation, embedded)))

        val staged = ArrayList<StagedMedia>()
        val sink = object : SnapshotRunSink {
            override suspend fun stage(rows: List<StagedMedia>) { staged += rows }
            override suspend fun markAccessible(volumeName: String, kind: MediaKind, mediaStoreIds: List<Long>) = Unit
            override suspend fun discardInaccessible(volumeName: String, kind: MediaKind) = Unit
        }
        assertTrue(gateway.stageCanonicalDelta(volume, FULL, before.opaqueVersion, before.generation, sink).isRight())

        val instants = staged.filter { it.relativePath == folder }.associate { it.mediaStoreId to it.timelineInstant }
        assertEquals(files.map { it.id }.toSet(), instants.keys)
        assertEquals(COUNT - 2, instants.values.count { it == embedded })
        assertNotEquals(embedded, instants.getValue(waiting.id))
        assertNotEquals(embedded, instants.getValue(changed.id))

        assertEquals(embedded, gateway.queryExact(key(volume, MediaKind.IMAGE, files.last().id)).getOrNull()!!.timelineInstant)
        assertEquals(instants.getValue(waiting.id), gateway.queryExact(key(volume, MediaKind.IMAGE, waiting.id)).getOrNull()!!.timelineInstant)
        assertEquals(instants.getValue(changed.id), gateway.queryExact(key(volume, MediaKind.IMAGE, changed.id)).getOrNull()!!.timelineInstant)
    }

    @Test fun aHeldRowWhoseCorrectionWasAppliedBeforeItsInsertIsStagedAgainAtTheAppliedDate(): Unit = runBlocking {
        val before = gateway.currentFence(setOf(volume)).getOrNull()!!.volumes.getValue(volume)
        assertEquals(2, context.contentResolver.bulkInsert(MediaStore.Images.Media.getContentUri(volume), Array(2) { index ->
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "h$index.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            }
        }))
        val files = files()
        val dao = database.captureDateDao()
        dao.upsert(files.map { CaptureDateEntity(volume, MediaKind.IMAGE, it.id, it.modified, it.size, embedded, false) })
        dao.upsertPending(listOf(PendingDateEntity(volume, MediaKind.IMAGE, files[0].id, files[0].generation, embedded)))
        val stages = ArrayList<List<StagedMedia>>()
        val sink = object : SnapshotRunSink {
            override suspend fun stage(rows: List<StagedMedia>) {
                stages += rows.filter { it.relativePath == folder }
                dao.clearPending()
            }
            override suspend fun markAccessible(volumeName: String, kind: MediaKind, mediaStoreIds: List<Long>) = Unit
            override suspend fun discardInaccessible(volumeName: String, kind: MediaKind) = Unit
        }
        assertTrue(gateway.stageCanonicalDelta(volume, FULL, before.opaqueVersion, before.generation, sink).isRight())

        val first = stages.first().associate { it.mediaStoreId to it.timelineInstant }
        assertNotEquals(embedded, first.getValue(files[0].id))
        assertEquals(embedded, first.getValue(files[1].id))
        assertEquals(listOf(files[0].id to embedded), stages.drop(1).flatten().map { it.mediaStoreId to it.timelineInstant })
    }

    private data class File(val id: Long, val modified: Long, val size: Long, val generation: Long)

    private fun files(): List<File> = context.contentResolver.query(
        MediaStore.Images.Media.getContentUri(volume),
        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.GENERATION_MODIFIED),
        "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(folder), "${MediaStore.MediaColumns._ID} ASC",
    )!!.use { cursor ->
        buildList { while (cursor.moveToNext()) add(File(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2), cursor.getLong(3))) }
    }

    private companion object {
        const val COUNT = 410
    }
}
