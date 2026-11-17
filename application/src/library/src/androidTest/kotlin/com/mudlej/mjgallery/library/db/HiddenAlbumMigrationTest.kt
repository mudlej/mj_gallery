package com.mudlej.mjgallery.library.db

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.FULL_ACCESS
import com.mudlej.mjgallery.library.RoomHiddenMedia
import com.mudlej.mjgallery.library.RoomTimelineReader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HiddenAlbumMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun upgradeFromFourteenOnlyCreatesTheEmptyHiddenAlbumTableAndKeepsHiddenItems() {
        val name = "library-v14-v15"
        helper.createDatabase(name, 14).use { db ->
            db.execSQL("INSERT INTO hidden_item VALUES ('external_primary', 'IMAGE', 7, 70, 1)")
        }
        helper.runMigrationsAndValidate(name, 15, true, MIGRATION_14_15).use { db ->
            db.query("SELECT COUNT(*) FROM hidden_album").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.query("SELECT mediaStoreId, dateAdded FROM hidden_item").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf(7L, 70L), listOf(it.getLong(0), it.getLong(1)))
            }
        }
        helper.runMigrationsAndValidate(name, 16, true, MIGRATION_15_16).close()
    }

    @Test fun aVersionFifteenLibraryWithAHiddenAlbumKeepsWhatItShowsAndLosesTheAlbumItemRows(): Unit = runBlocking {
        val name = "library-a-to-b.db"
        context.deleteDatabase(name)
        var before = emptyList<List<String>>()
        var projection = emptyList<List<String>>()
        buildLibraryDatabase(context, name).let { database ->
            try {
                seed(database)
                RoomHiddenMedia(database) {}.hide(listOf(com.mudlej.mjgallery.domain.media.MediaKey.create(VOLUME, MediaKind.IMAGE, 2).getOrNull()!!))
                RoomHiddenMedia(database) {}.hideAlbum(AlbumId(VOLUME, PRIVATE))
                projection = PROJECTION.map { rows(database, it) }
                before = VISIBLE.map { rows(database, it) }
                asDesignA(database)
                assertEquals(before, VISIBLE.map { rows(database, it) })
            } finally { database.close() }
        }
        buildLibraryDatabase(context, name).let { database ->
            try {
                assertEquals(16, database.openHelper.readableDatabase.version)
                assertEquals(listOf<String>(), rows(database, "SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE '%hidden_album%'"))
                assertEquals(listOf("2"), rows(database, "SELECT mediaStoreId FROM hidden_item"))
                assertEquals(projection, PROJECTION.map { rows(database, it) })
                assertEquals(before, VISIBLE.map { rows(database, it) })
                assertEquals(listOf("READY"), rows(database, "SELECT status FROM timeline_day_state"))
            } finally {
                database.close()
                context.deleteDatabase(name)
            }
        }
    }

    private suspend fun seed(database: LibraryDatabase) {
        val publication = database.libraryDao()
        val epoch = publication.beginScopeReplacement(FULL_ACCESS)
        database.openHelper.writableDatabase.execSQL("""
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < 40)
            INSERT INTO reconcile_staging (runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width,
                height, durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                candidateAccessEpoch, seenInFinalFence)
            SELECT 'seed', '$VOLUME', 'IMAGE', value, CASE WHEN value % 3 = 0 THEN '$PRIVATE' WHEN value % 3 = 1 THEN 'DCIM/Camera/'
                ELSE 'Pictures/Trips/' END, CAST(value AS TEXT), 'image/jpeg', 1, 1, 0, value * 3600000, value, 1, 1, 0, 0, $epoch, 0
            FROM n
        """.trimIndent())
        assertTrue(publication.publishSnapshot("seed", epoch, listOf(VolumeCheckpointEntity(VOLUME, "v1", 1, true, ReconcileState.READY, epoch))))
        RoomTimelineReader(database, database.timelineDao()).prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")).getOrNull()!!
    }

    private companion object {
        const val VOLUME = "external_primary"
        const val PRIVATE = "Pictures/Private/"
        val PROJECTION = listOf(
            "SELECT * FROM album_aggregate ORDER BY volumeName, relativePath",
            "SELECT * FROM folder_node ORDER BY volumeName, relativePath",
            "SELECT * FROM folder_membership ORDER BY folderVolumeName, folderRelativePath, kind, mediaStoreId",
            "SELECT volumeName, relativePath, parentPath FROM folder_sort_key ORDER BY volumeName, relativePath",
        )
        val VISIBLE = listOf(
            "SELECT timelineItemCount, presentationRevision FROM access_state",
            "SELECT * FROM timeline_day_aggregate WHERE itemCount > 0 ORDER BY epochDay",
            "SELECT status FROM timeline_day_state",
        )

        fun rows(database: LibraryDatabase, sql: String): List<String> = database.openHelper.readableDatabase.query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).joinToString { cursor.getString(it) ?: "null" }) }
        }
    }
}

internal suspend fun asDesignA(database: LibraryDatabase) {
    val db = database.openHelper.writableDatabase
    db.execSQL("""
        INSERT OR IGNORE INTO hidden_item (volumeName, kind, mediaStoreId, dateAdded, hiddenAtMillis)
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.dateAdded, 1 FROM media_item AS m
        JOIN hidden_album AS ha ON ha.volumeName = m.volumeName AND ha.relativePath = m.relativePath
    """)
    database.libraryDao().beginBulkCollectionProjection(null)
    database.libraryDao().finishBulkCollectionProjection(null)
    for ((name, event) in listOf("insert" to "INSERT", "update" to "UPDATE OF relativePath, dateAdded")) {
        db.execSQL("""
            CREATE TRIGGER `media_item_hidden_album_$name` BEFORE $event ON `media_item`
            WHEN NEW.relativePath IS NOT NULL AND EXISTS (
                SELECT 1 FROM hidden_album WHERE volumeName = NEW.volumeName AND relativePath = NEW.relativePath)
            BEGIN
                INSERT INTO hidden_item (volumeName, kind, mediaStoreId, dateAdded, hiddenAtMillis)
                VALUES (NEW.volumeName, NEW.kind, NEW.mediaStoreId, NEW.dateAdded, 1)
                ON CONFLICT(volumeName, kind, mediaStoreId) DO UPDATE SET dateAdded = excluded.dateAdded
                WHERE hidden_item.dateAdded != excluded.dateAdded;
            END
        """)
    }
    db.version = 15
}
