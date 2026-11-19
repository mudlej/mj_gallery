package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class Migration9To10Test {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test fun upgradeAddsAnEmptyHiddenTableAndHiddenAwareCollectionTriggers() {
        val name = "library-v9-v10"
        helper.createDatabase(name, 9).close()
        helper.runMigrationsAndValidate(name, 10, true, MIGRATION_9_10).use { db ->
            db.query("SELECT COUNT(*) FROM hidden_item").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.query("SELECT sql FROM sqlite_master WHERE type = 'trigger' AND name = 'media_item_collection_insert'").use {
                assertTrue(it.moveToFirst())
                assertTrue(it.getString(0).contains("hidden_item"))
            }
            db.execSQL("INSERT INTO hidden_item VALUES('external_primary', 'IMAGE', 42, 7, 1)")
        }
    }
}
