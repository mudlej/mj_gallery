package com.mudlej.mjgallery.library.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.RoomAlbumLastVisited
import com.mudlej.mjgallery.library.RoomHiddenMedia
import com.mudlej.mjgallery.library.TimelineReaderRoomFixture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AlbumLastVisitedTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    private val primary = "external_primary"
    private val trip = AlbumId(primary, "Pictures/Trip/")
    private val camera = AlbumId(primary, "DCIM/Camera/")

    @Test fun upgradeKeepsUserStateAndAddsAnEmptyTable() {
        val name = "library-v23-v24"
        helper.createDatabase(name, 23).use { db ->
            db.execSQL("INSERT INTO hidden_item VALUES ('external_primary', 'IMAGE', 7, 70, 1)")
            db.execSQL("INSERT INTO hidden_album VALUES ('external_primary', 'Pictures/Secret/', 2)")
            db.execSQL("INSERT INTO memory_progress (cohortId, localEpochDay, timeZoneId, completed) VALUES ('Y1:20000', 20365, 'UTC', 1)")
            db.execSQL("INSERT INTO mutation_key_claim (volumeName, kind, mediaStoreId, operationId) VALUES ('external_primary', 'IMAGE', 5, 'op')")
        }
        helper.runMigrationsAndValidate(name, 24, true, MIGRATION_23_24).use { db ->
            db.query("""SELECT (SELECT COUNT(*) FROM hidden_item), (SELECT COUNT(*) FROM hidden_album),
                (SELECT COUNT(*) FROM memory_progress), (SELECT COUNT(*) FROM mutation_key_claim),
                (SELECT COUNT(*) FROM album_last_visited)""").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf(1, 1, 1, 1, 0), (0..4).map(it::getInt))
            }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.databaseBuilder(context, LibraryDatabase::class.java, name)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).addMigrations(*LIBRARY_MIGRATIONS).build()
        try {
            runBlocking {
                val visit = AlbumLastVisitedEntity(primary, "Pictures/Trip/", MediaKind.VIDEO, 9, 900, 90, 12, "a", 1)
                database.albumLastVisitedDao().upsert(visit)
                assertEquals(visit, database.albumLastVisitedDao().find(primary, "Pictures/Trip/"))
                assertEquals(1, count(database, "hidden_album"))
            }
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun upsertReplacesTheAlbumRowAndPruneKeepsTheMostRecentAlbums(): Unit = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val dao = fixture.database.albumLastVisitedDao()
            for (index in 1..6) dao.upsert(visit("Album$index/", id = index.toLong(), at = index * 10L))
            dao.upsert(visit("Album2/", id = 22, at = 100))
            assertEquals(22L, dao.find(primary, "Album2/")?.mediaStoreId)
            assertEquals(6, count(fixture.database, "album_last_visited"))
            dao.prune(3)
            assertEquals(listOf("Album2/", "Album5/", "Album6/"),
                (1..6).map { "Album$it/" }.filter { dao.find(primary, it) != null })
            dao.forget(primary, "Album2/", MediaKind.IMAGE, 21)
            assertEquals(22L, dao.find(primary, "Album2/")?.mediaStoreId)
            dao.forget(primary, "Album2/", MediaKind.IMAGE, 22)
            assertNull(dao.find(primary, "Album2/"))
        } finally { fixture.close() }
    }

    @Test fun recordingPrunesToTheLimit(): Unit = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            var now = 0L
            val store = RoomAlbumLastVisited(fixture.database) { ++now }
            for (index in 0..300) store.record(AlbumId(primary, "A$index/"), position(1, index.toLong()))
            assertEquals(300, count(fixture.database, "album_last_visited"))
            assertNull(fixture.database.albumLastVisitedDao().find(primary, "A0/"))
            store.record(trip, position(1, 2).copy(key = key(2, "1234-5678")))
            assertNull(fixture.database.albumLastVisitedDao().find(primary, trip.relativePath))
        } finally { fixture.close() }
    }

    @Test fun findReturnsOnlyAnItemTheAlbumStillShows(): Unit = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val rows = (1L..6L).map { row(it, if (it <= 4) trip.relativePath else camera.relativePath) }
            fixture.publish(rows)
            val store = RoomAlbumLastVisited(fixture.database) { 1 }
            val hidden = RoomHiddenMedia(fixture.database, null) {}

            val stored = position(3_000, 3, size = 7, name = "c")
            store.record(trip, stored)
            assertEquals(stored, store.find(trip))
            assertNull(store.find(AlbumId(primary, "Pictures/Other/")))

            store.record(camera, position(5_000, 2))
            assertNull(store.find(camera))
            assertNull(fixture.database.albumLastVisitedDao().find(primary, camera.relativePath))

            store.record(trip, position(2_000, 2))
            hidden.hide(listOf(key(2)))
            assertNull(store.find(trip))
            assertNull(fixture.database.albumLastVisitedDao().find(primary, trip.relativePath))

            store.record(trip, position(4_000, 4))
            fixture.publish(rows.filter { it.mediaStoreId != 4L })
            assertNull(store.find(trip))
            assertNull(fixture.database.albumLastVisitedDao().find(primary, trip.relativePath))

            store.record(trip, stored)
            hidden.hideAlbum(trip)
            assertNull(store.find(trip))
        } finally { fixture.close() }
    }

    private fun visit(path: String, id: Long, at: Long) =
        AlbumLastVisitedEntity(primary, path, MediaKind.IMAGE, id, 1_000, 1, 0, "", at)

    private fun position(instant: Long, id: Long, size: Long = 0, name: String = "") =
        TimelinePosition(instant, id + 100, key(id), size, name)

    private fun key(id: Long, volume: String = primary) = requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, id).getOrNull())

    private fun row(id: Long, path: String) = ReconcileStagingEntity(
        runId = "fixture", volumeName = primary, kind = MediaKind.IMAGE, mediaStoreId = id, relativePath = path,
        displayName = "$id.jpg", mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0,
        timelineInstant = id * 1_000, dateAdded = id + 100, generationModified = 1, size = 1, candidateAccessEpoch = 0,
    )

    private fun count(database: LibraryDatabase, table: String) =
        database.query("SELECT COUNT(*) FROM $table", emptyArray()).use { it.moveToFirst(); it.getInt(0) }
}
