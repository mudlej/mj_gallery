package com.mudlej.mjgallery.library.db

import android.os.SystemClock
import android.util.Log
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.LibraryCoordinatorFixture
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.row
import com.mudlej.mjgallery.library.withFence
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LocalCaptureMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val names = ArrayList<String>()

    @After fun delete() = names.forEach { context.deleteDatabase(it) }

    @Test fun upgradeEmptiesTheDerivedIndexAndKeepsUserState() {
        val name = "library-v18-v19".also(names::add)
        helper.createDatabase(name, 18).use { db -> seed(db, items = 20) }
        helper.runMigrationsAndValidate(name, 19, true, MIGRATION_18_19).use { db ->
            for (table in listOf("media_item", "folder_membership", "folder_node", "album_aggregate", "timeline_day_aggregate",
                "timeline_day_state", "timeline_seek_state", "volume_checkpoint", "capture_date", "pending_date", "date_rule_state")) {
                assertEquals(table, 0, count(db, table))
            }
            for (table in listOf("hidden_item", "hidden_album", "memory_progress", "memory_seen_item", "memory_source_album", "access_state",
                "trash_item", "trash_state")) {
                assertTrue(table, count(db, table) > 0)
            }
            db.query("SELECT phase, accessEpoch, presentationRevision, timelineItemCount, albumMetadataReady FROM access_state").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf("EVALUATING", "3", "10", "0", "0"), (0 until 5).map(it::getString))
            }
            db.execSQL("INSERT INTO capture_date VALUES ('external_primary', 'IMAGE', 1, 2, 3, 4, 0, -14400)")
            db.execSQL("INSERT INTO timeline_day_state VALUES (1, 1, 1, 0, 1, 'DIRTY')")
        }
        helper.runMigrationsAndValidate(name, 20, true, MIGRATION_19_20).use { db ->
            assertEquals(TRASHED.map { listOf(it, 1_700_000_000_000L + it) }, trashDates(db))
            db.execSQL("INSERT INTO date_rule_state VALUES ('external_primary', 2, 9, 3, 'v1', 'FULL')")
        }
    }

    @Test fun everyUserTableAndEveryTrashDateSurviveTheUpgradeAndTheFirstIndex(): Unit = runBlocking {
        val name = "library-v18-v20-user".also(names::add)
        val items = 200
        var before = emptyMap<String, List<String>>()
        helper.createDatabase(name, 18).use { db ->
            seed(db, items)
            seedJournals(db)
            before = USER_TABLES.associateWith { rows(db, it) }
        }
        val fixture = LibraryCoordinatorFixture(name, migrate = true)
        try {
            fixture.mediaStore.rows = (1L..items).map { id ->
                row("external_primary", MediaKind.IMAGE, id).copy(relativePath = if (id <= 100) "Pictures/Secret/" else "DCIM/Camera/")
            } + trashedRows()
            fixture.coordinator.refreshForTest()
            assertTrue(fixture.coordinator.state.value is LibraryState.Ready)
            val db = fixture.database.openHelper.readableDatabase
            assertEquals(before, USER_TABLES.associateWith { rows(db, it) })
            assertEquals(TRASHED.map { listOf(it, 1_700_000_000_000L + it) }, trashDates(db))
            assertEquals(listOf("0"), rows(db, "SELECT dateUnknown FROM trash_item").distinct())
            db.query("SELECT initialized FROM trash_state").use { assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)) }
        } finally {
            fixture.close()
        }
    }

    @Test fun firstOpenAfterUpgradeIndexesAsAFirstStartAndHiddenItemsStayHidden(): Unit = runBlocking {
        val name = "library-v18-v19-50k".also(names::add)
        val items = 50_000
        helper.createDatabase(name, 18).use { db -> seed(db, items) }
        val fixture = LibraryCoordinatorFixture(name, migrate = true)
        try {
            fixture.mediaStore.rows = (1L..items).map { id ->
                row("external_primary", MediaKind.IMAGE, id).copy(relativePath = if (id <= 100) "Pictures/Secret/" else "DCIM/Camera/")
            } + trashedRows()
            val started = SystemClock.elapsedRealtime()
            fixture.database.openHelper.writableDatabase
            val opened = SystemClock.elapsedRealtime()
            fixture.coordinator.refreshForTest()
            val indexed = SystemClock.elapsedRealtime()
            val state = fixture.coordinator.state.value as LibraryState.Ready
            assertEquals(items - 100 - 2, state.itemCount)
            assertEquals(items - 100 - 2, fixture.database.libraryDao().timelineCount())
            assertEquals(2, count(fixture.database.openHelper.readableDatabase, "hidden_item"))
            assertEquals(1, count(fixture.database.openHelper.readableDatabase, "hidden_album"))
            assertTrue(state.presentationRevision > 10)
            assertEquals(TRASHED.map { listOf(it, 1_700_000_000_000L + it) }, trashDates(fixture.database.openHelper.readableDatabase))
            Log.i(TAG, "firstOpenAfterUpgrade50k migration=${opened - started}ms firstIndex=${indexed - opened}ms total=${indexed - started}ms")
        } finally {
            fixture.close()
        }
    }

    @Test fun aRowIndexedBeforeVersion20IsDatedAgainWhenItsGenerationAndDateTakenChangeAndOthersKeepTheirTime(): Unit = runBlocking {
        val name = "library-v19-v20".also(names::add)
        helper.createDatabase(name, 19).use { db ->
            installCollectionProjectionSchema(db)
            db.execSQL("UPDATE collection_projection_control SET triggersEnabled = 0, sortKeyVersion = 'v'")
            db.execSQL("INSERT INTO access_state VALUES (1, 'FULL', 'FULL', 3, 'READY', NULL, 9, 20, 1)")
            db.execSQL("INSERT INTO volume_checkpoint VALUES ('external_primary', 'v1', 1, 1, 'READY', 3)")
            db.execSQL("""
                WITH RECURSIVE n(id) AS (SELECT 1 UNION ALL SELECT id + 1 FROM n WHERE id < 20)
                INSERT INTO media_item SELECT 'external_primary', 'VIDEO', id, 'DCIM/Camera/', id || '.mp4', 'video/mp4', 10, 10, 0,
                    id * 1000 + $KEPT, id, 1, 1, 3, 9223372036854775807 - (id * 1000 + $KEPT), 9223372036854775807 - id,
                    9223372036854775807 - id, ''
                FROM n
            """)
            db.execSQL("UPDATE collection_projection_control SET triggersEnabled = 1")
        }
        val fixture = LibraryCoordinatorFixture(name, migrate = true)
        try {
            fixture.mediaStore.rows = (1L..20L).map { id ->
                row("external_primary", MediaKind.VIDEO, id).copy(relativePath = "DCIM/Camera/", timelineInstant = id * 1000,
                    generationModified = if (id <= 5) 2 else 1, dateTakenMillis = id * 1000)
            }
            fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("external_primary", "v1", 2)
            fixture.coordinator.refreshForTest()
            val db = fixture.database.openHelper.readableDatabase
            assertEquals((1L..20L).map { "$it, ${if (it <= 5) it * 1000 else it * 1000 + KEPT}" },
                rows(db, "SELECT mediaStoreId, timelineInstant FROM media_item ORDER BY mediaStoreId").sortedBy { it.substringBefore(',').toLong() })
            assertEquals(listOf("0"), rows(db, "SELECT COUNT(*) FROM media_item WHERE dateTakenMillis IS NOT mediaStoreId * 1000"))
            assertEquals(listOf("0"), rows(db, "SELECT COUNT(*) FROM pending_date"))
        } finally {
            fixture.close()
        }
    }

    private fun seed(db: SupportSQLiteDatabase, items: Int) {
        installCollectionProjectionSchema(db)
        db.execSQL("UPDATE collection_projection_control SET triggersEnabled = 0, sortKeyVersion = 'v'")
        db.execSQL("INSERT INTO access_state VALUES (1, 'FULL', 'FULL', 3, 'READY', NULL, 9, $items, 1)")
        db.execSQL("INSERT INTO volume_checkpoint VALUES ('external_primary', 'v1', 1, 1, 'READY', 3)")
        db.execSQL("""
            WITH RECURSIVE n(id) AS (SELECT 1 UNION ALL SELECT id + 1 FROM n WHERE id < $items)
            INSERT INTO media_item SELECT 'external_primary', 'IMAGE', id, 'DCIM/Camera/', id || '.jpg', 'image/jpeg', 1, 1, 0,
                id * 1000, id, 1, 1, 3, 9223372036854775807 - id * 1000, 9223372036854775807 - id, 9223372036854775807 - id, ''
            FROM n
        """)
        db.execSQL("""
            INSERT INTO folder_membership SELECT 'external_primary', p.path, m.kind, m.mediaStoreId, m.timelineSortInstant,
                m.dateAddedSortValue, m.mediaStoreIdSortValue, p.direct
            FROM media_item AS m, (SELECT '' AS path, 0 AS direct UNION ALL SELECT 'DCIM/', 0 UNION ALL SELECT 'DCIM/Camera/', 1) AS p
        """)
        db.execSQL("UPDATE collection_projection_control SET triggersEnabled = 1")
        db.execSQL("INSERT INTO hidden_item VALUES ('external_primary', 'IMAGE', 5000, 5000, 1), ('external_primary', 'IMAGE', 5001, 5001, 1)")
        db.execSQL("INSERT INTO hidden_album VALUES ('external_primary', 'Pictures/Secret/', 2)")
        db.execSQL("INSERT INTO memory_progress (cohortId, localEpochDay, timeZoneId, completed) VALUES ('M3:20000', 20092, 'UTC', 1)")
        db.execSQL("INSERT INTO memory_seen_item VALUES ('M3:20000', 'external_primary', 'IMAGE', 4)")
        db.execSQL("INSERT INTO memory_source_album VALUES ('external_primary', 'DCIM/Camera/')")
        db.execSQL("INSERT INTO capture_date VALUES ('external_primary', 'IMAGE', 1, 1, 1, 1000, 0)")
        db.execSQL("INSERT INTO pending_date VALUES ('external_primary', 'IMAGE', 1, 1, 2000)")
        db.execSQL("INSERT INTO date_rule_state VALUES ('external_primary', 1)")
        db.execSQL("INSERT INTO timeline_day_state VALUES (1, 9, 3, $items, 'America/New_York', 9, 'READY')")
        db.execSQL("INSERT INTO trash_state VALUES (1, 1, 4)")
        TRASHED.forEach { id ->
            db.execSQL("""INSERT INTO trash_item VALUES ('external_primary', 'IMAGE', $id, 'DCIM/Camera/', '$id', 'image/jpeg', 10, 10, 0,
                $id, $id, 1, 1, 3, NULL, $EXPIRES, ${1_700_000_000_000L + id}, '$id', '$id', 0)""")
        }
    }

    private fun seedJournals(db: SupportSQLiteDatabase) {
        for (table in listOf("mutation_operation", "mutation_item", "mutation_batch", "mutation_key_claim",
            "transfer_operation", "transfer_item", "memory_source_state")) {
            val columns = db.query("PRAGMA table_info($table)").use { c -> buildList { while (c.moveToNext()) add(c.getString(1) to c.getString(2)) } }
            db.execSQL("INSERT INTO $table (${columns.joinToString { it.first }}) VALUES (${columns.joinToString { if (it.second == "TEXT") "'x'" else "1" }})")
        }
    }

    private fun trashedRows() = TRASHED.map { id ->
        row("external_primary", MediaKind.IMAGE, id).copy(relativePath = "DCIM/Camera/", isTrashed = true, expiresAtSeconds = EXPIRES)
    }

    private fun trashDates(db: SupportSQLiteDatabase): List<List<Long>> =
        db.query("SELECT mediaStoreId, trashedAtMillis FROM trash_item ORDER BY mediaStoreId").use { c ->
            buildList { while (c.moveToNext()) add(listOf(c.getLong(0), c.getLong(1))) }
        }

    private fun rows(db: SupportSQLiteDatabase, table: String): List<String> =
        db.query(if (table.startsWith("SELECT")) table else "SELECT * FROM $table").use { c ->
            buildList { while (c.moveToNext()) add((0 until c.columnCount).joinToString { c.getString(it) ?: "null" }) }
        }.sorted()

    private fun count(db: SupportSQLiteDatabase, table: String): Int =
        db.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getInt(0) }

    private companion object {
        const val TAG = "MJLocalCapture"
        const val EXPIRES = 2_000_000_000L
        const val KEPT = 3_600_000L
        val TRASHED = listOf(60_001L, 60_002L, 60_003L)
        val USER_TABLES = listOf("hidden_item", "hidden_album", "memory_progress", "memory_seen_item", "memory_source_state",
            "memory_source_album", "mutation_operation", "mutation_item", "mutation_batch", "mutation_key_claim",
            "transfer_operation", "transfer_item")
    }
}
