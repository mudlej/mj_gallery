package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CaptureDateMigrationsTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test fun upgradeFromTenLeavesEverySyncPositionAloneAndAddsTheDateTables() {
        val name = "library-v10-v12"
        helper.createDatabase(name, 10).use { db ->
            db.execSQL("INSERT INTO volume_checkpoint VALUES('external_primary', 'v1', 73, 1, 'READY', 4)")
            db.execSQL("INSERT INTO volume_checkpoint VALUES('1234-5678', 'v2', 9, 0, 'UNAVAILABLE', 4)")
        }
        helper.runMigrationsAndValidate(name, 12, true, MIGRATION_10_11, MIGRATION_11_12).use { db ->
            db.query(
                "SELECT volumeName, opaqueVersion, durableGeneration, mounted, reconcileState, " +
                    "committedAccessEpoch FROM volume_checkpoint ORDER BY volumeName",
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf("1234-5678", "v2", "9", "0", "UNAVAILABLE", "4"), (0..5).map(it::getString))
                assertTrue(it.moveToNext())
                assertEquals(listOf("external_primary", "v1", "73", "1", "READY", "4"), (0..5).map(it::getString))
                assertFalse(it.moveToNext())
            }
            db.execSQL("INSERT INTO capture_date VALUES('external_primary', 'IMAGE', 6, 1700000000, 42, 1500000000000, 1)")
            db.execSQL("INSERT INTO pending_date VALUES('external_primary', 'IMAGE', 6, 7, 1500000000000)")
            db.query("SELECT COUNT(*) FROM date_rule_state").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
    }

    @Test fun upgradeFromElevenKeepsTheCacheStartsWithNoPendingDatesAndDropsTheSlowTriggers() {
        val name = "library-v11-v12"
        helper.createDatabase(name, 11).use { db ->
            db.execSQL("INSERT INTO capture_date VALUES('external_primary', 'IMAGE', 5, 1700000000, 42, NULL, 0)")
            for (trigger in listOf("media_item_collection_delete", "media_item_collection_update", "media_item_collection_insert")) {
                db.execSQL("CREATE TRIGGER $trigger AFTER DELETE ON media_item BEGIN SELECT 1; END")
            }
        }
        helper.runMigrationsAndValidate(name, 12, true, MIGRATION_11_12).use { db ->
            db.query("SELECT mediaStoreId, dateModifiedSeconds, size, instant, weak FROM capture_date").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf("5", "1700000000", "42", null, "0"), (0..4).map(it::getString))
            }
            db.query("SELECT (SELECT COUNT(*) FROM pending_date) + (SELECT COUNT(*) FROM date_rule_state)").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.query("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'media_item_collection%'").use {
                assertTrue(it.moveToFirst())
                assertEquals("media_item_collection_insert", it.getString(0))
                assertFalse(it.moveToNext())
            }
        }
    }
}
