package com.mudlej.mjgallery.library.db

import android.os.SystemClock
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.searchFold
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchNameMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val names = mutableListOf<String>()

    @After fun delete() = names.forEach(context::deleteDatabase)

    @Test fun upgradeFoldsEveryNameKeepsTrashDatesAndLeavesTheCollectionsAsARebuildWouldMakeThem() {
        val name = "library-v21-v22".also(names::add)
        val trashed = NAMES.indices.map { index -> if (index % 3 == 0) null else 1_700_000_000_000L + index }
        val collections = helper.createDatabase(name, 21).use { db ->
            installCollectionProjectionSchema(db)
            db.execSQL("INSERT INTO access_state VALUES (1, 'FULL', 'FULL', 3, 'READY', NULL, 9, ${NAMES.size}, 1)")
            db.execSQL("INSERT INTO volume_checkpoint VALUES ('external_primary', 'v1', 1, 1, 'READY', 3)")
            NAMES.forEachIndexed { index, display ->
                val id = index + 1L
                db.execSQL("""INSERT INTO media_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, timelineSortInstant,
                    dateAddedSortValue, mediaStoreIdSortValue, nameSortKey, dateTakenMillis)
                    VALUES ('external_primary', ?, ?, ?, ?, 'image/jpeg', 1, 1, 0, ?, ?, 1, 10, 3, ?, ?, ?, '', NULL)""",
                    arrayOf<Any?>(if (index % 4 == 0) "VIDEO" else "IMAGE", id, PATHS[index % PATHS.size], display, id * 1_000, id,
                        Long.MAX_VALUE - id * 1_000, Long.MAX_VALUE - id, Long.MAX_VALUE - id))
                db.execSQL("""INSERT INTO trash_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, generationAdded, expiresAtSeconds,
                    trashedAtMillis, displayNameSearch, displayNameTurkic, dateUnknown, dateTakenMillis, nameSortKey)
                    VALUES ('external_primary', 'IMAGE', ?, 'DCIM/', ?, 'image/jpeg', 1, 1, 0, ?, ?, 1, 10, 3, NULL, ?, ?, ?, ?, ?, NULL, 'k')""",
                    arrayOf<Any?>(1_000 + id, display, id * 1_000, id, 1_800_000_000L + id, trashed[index], display.lowercase(),
                        display.uppercase(), if (trashed[index] == null) 1 else 0))
            }
            db.execSQL("""INSERT INTO reconcile_staging (runId, volumeName, kind, mediaStoreId, displayName, mimeType, width, height,
                durationMillis, timelineInstant, dateAdded, generationModified, size, candidateAccessEpoch, seenInFinalFence)
                VALUES ('left', 'external_primary', 'IMAGE', 1, 'Ä', 'image/jpeg', 1, 1, 0, 1, 1, 1, 1, 3, 0)""")
            collections(db).also { assertTrue(it.first().isNotEmpty()) }
        }
        helper.runMigrationsAndValidate(name, 22, true, MIGRATION_21_22).use { db ->
            assertEquals(NAMES.map { it to searchFold(it) }, rows(db, "SELECT displayName, displayNameSearch FROM media_item ORDER BY mediaStoreId"))
            assertEquals(NAMES.mapIndexed { index, it -> listOf(it, searchFold(it), "", trashed[index]) },
                db.query("SELECT displayName, displayNameSearch, displayNameTurkic, trashedAtMillis FROM trash_item ORDER BY mediaStoreId")
                    .use { c -> buildList { while (c.moveToNext()) add(listOf(c.getString(0), c.getString(1), c.getString(2),
                        if (c.isNull(3)) null else c.getLong(3))) } })
            assertTrue(single(db, "SELECT sql FROM sqlite_master WHERE name = '$MEDIA_SEARCH_INDEX'")
                .endsWith("(`accessEpoch`, `timelineSortInstant`, `dateAddedSortValue`, `volumeName`, `kind`, `mediaStoreIdSortValue`, " +
                    "`displayNameSearch`, `relativePath`)"))
            assertEquals("0", single(db, "SELECT COUNT(*) FROM reconcile_staging"))
            val plan = db.query("EXPLAIN QUERY PLAN " + TimelineSql.NEWEST_START, arrayOf<Any?>(1L, 60)).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("detail"))) } }
            assertTrue(plan.toString(), plan.any { it.contains("index_media_item_active_timeline_seek") })
            assertEquals("0", single(db, "SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger'"))
            assertEquals(collections, collections(db))
        }
        val database = Room.databaseBuilder(context, LibraryDatabase::class.java, name)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).addMigrations(*LIBRARY_MIGRATIONS).build()
        try {
            val db = database.openHelper.writableDatabase
            assertEquals(TRIGGERS, rows(db, "SELECT name, tbl_name FROM sqlite_master WHERE type = 'trigger' ORDER BY name").toSet())
            assertEquals("1", single(db, "SELECT triggersEnabled FROM collection_projection_control"))
            assertEquals(collections, collections(db))
            runBlocking {
                database.withTransaction {
                    database.libraryDao().beginBulkCollectionProjection(null)
                    database.libraryDao().finishBulkCollectionProjection(null)
                }
            }
            assertEquals(collections, collections(db))
            val albumCount = single(db, "SELECT itemCount FROM album_aggregate WHERE relativePath = 'DCIM/Camera/'").toInt()
            db.execSQL("""INSERT INTO media_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, timelineSortInstant,
                dateAddedSortValue, mediaStoreIdSortValue, displayNameSearch)
                VALUES ('external_primary', 'IMAGE', 999, 'DCIM/Camera/', 'NEW.jpg', 'image/jpeg', 1, 1, 0, 5, 5, 1, 1, 3, 1, 1, 1, 'new.jpg')""")
            assertEquals(albumCount + 1, single(db, "SELECT itemCount FROM album_aggregate WHERE relativePath = 'DCIM/Camera/'").toInt())
        } finally {
            database.close()
        }
    }

    @Test fun upgradeOfOneHundredThousandItemsStaysShort() {
        val name = "library-v21-v22-scale".also(names::add)
        context.deleteDatabase(name)
        helper.createDatabase(name, 21).use { db ->
            installCollectionProjectionSchema(db)
            db.execSQL("UPDATE collection_projection_control SET triggersEnabled = 0")
            db.execSQL("INSERT INTO access_state VALUES (1, 'FULL', 'FULL', 3, 'READY', NULL, 9, $COUNT, 1)")
            db.execSQL("INSERT INTO volume_checkpoint VALUES ('external_primary', 'v1', 1, 1, 'READY', 3)")
            db.execSQL("""
                WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < $COUNT)
                INSERT INTO media_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, timelineSortInstant,
                    dateAddedSortValue, mediaStoreIdSortValue, nameSortKey)
                SELECT 'external_primary', CASE WHEN value % 9 = 0 THEN 'VIDEO' ELSE 'IMAGE' END, value, $PATH_SQL, $NAME_SQL,
                    'image/jpeg', 4000, 3000, 0, $INSTANT_SQL, $ADDED_SQL, 1, (value * 7919) % 5000000, 3,
                    9223372036854775807 - ($INSTANT_SQL), 9223372036854775807 - ($ADDED_SQL), 9223372036854775807 - value, '1' || value
                FROM n
            """.trimIndent())
            db.execSQL("UPDATE collection_projection_control SET triggersEnabled = 1")
            assertEquals((COUNT / 10).toString(),
                single(db, "SELECT COUNT(*) FROM media_item WHERE length(displayName) != length(CAST(displayName AS BLOB))"))
        }
        var body = 0L
        val timed = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val start = SystemClock.elapsedRealtime()
                MIGRATION_21_22.migrate(db)
                body = SystemClock.elapsedRealtime() - start
            }
        }
        val started = SystemClock.elapsedRealtime()
        val database = Room.databaseBuilder(context, LibraryDatabase::class.java, name)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).addMigrations(timed, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26).build()
        try {
            val db = database.openHelper.writableDatabase
            val opened = SystemClock.elapsedRealtime() - started
            Log.i(TAG, "migration21to22 rows=$COUNT migrate=${body}ms open=${opened}ms")
            assertEquals("0", single(db, "SELECT COUNT(*) FROM media_item WHERE displayNameSearch = ''"))
            assertEquals("0", single(db, "SELECT COUNT(*) FROM media_item WHERE length(displayName) = length(CAST(displayName AS BLOB)) " +
                "AND displayNameSearch != lower(displayName)"))
            val unicode = db.query("SELECT displayName, displayNameSearch FROM media_item WHERE length(displayName) != " +
                "length(CAST(displayName AS BLOB))").use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
            assertEquals(COUNT / 10, unicode.size)
            assertTrue(unicode.all { (display, folded) -> folded == searchFold(display) })
            assertEquals(TRIGGERS.size.toString(), single(db, "SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger'"))
            assertTrue("migration took $body ms", body < MIGRATION_LIMIT_MILLIS)
        } finally {
            database.close()
        }
    }

    private fun collections(db: SupportSQLiteDatabase) = listOf(
        "SELECT * FROM album_aggregate ORDER BY volumeName, relativePath",
        "SELECT * FROM folder_node ORDER BY volumeName, relativePath",
        "SELECT * FROM folder_membership ORDER BY folderVolumeName, folderRelativePath, kind, mediaStoreId",
    ).map { sql -> db.query(sql).use { c -> buildList { while (c.moveToNext()) add((0 until c.columnCount).map(c::getString)) } } }

    private fun rows(db: SupportSQLiteDatabase, sql: String) =
        db.query(sql).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }

    private fun single(db: SupportSQLiteDatabase, sql: String) = db.query(sql).use { it.moveToFirst(); it.getString(0) }

    private companion object {
        const val TAG = "MJSearchMigration"
        const val COUNT = 100_000
        const val MIGRATION_LIMIT_MILLIS = 5_000L
        const val INSTANT_SQL = "1400000000000 + value * 3000000 + (value * 7919) % 3600000"
        const val ADDED_SQL = "1400000000 + value * 3000 + value % 7"
        const val PATH_SQL = "CASE WHEN value % 5 < 2 THEN 'DCIM/Camera/' WHEN value % 5 = 2 THEN 'Pictures/Screenshots/' " +
            "ELSE 'Pictures/Album ' || (value % 200) || '/' END"
        const val NAME_SQL = "CASE WHEN value % 20 = 0 THEN 'صورة_' || value || '.jpg' WHEN value % 20 = 10 THEN 'Été_' || value || " +
            "'.JPG' WHEN value % 3 = 0 THEN 'img_' || value || '.jpg' ELSE 'IMG_' || value || '.JPG' END"
        val NAMES = listOf("IMG_2023.JPG", "img_0001.jpg", "ÉTÉ_100%.jpg", "Straße.png", "İSTANBUL.jpg", "ıstanbul.jpg",
            "أحمد.jpg", "مَكَّة.png", "صـــورة ٢٠٢٣.jpg", "ΟΔΟΣ.jpg", "ＩＭＧ.jpg", "कु.jpg", "", " ", "ـ", "́")
        val PATHS = listOf("DCIM/Camera/", "Pictures/Été/", "Pictures/عائلة/", null)
        val TRIGGERS = setOf("media_item_collection_insert" to "media_item", "media_item_collection_delete" to "media_item",
            "media_item_collection_update" to "media_item", "folder_node_collection_delete" to "folder_node",
            "folder_sort_key_collection_insert" to "folder_sort_key")
    }
}
