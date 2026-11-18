package com.mudlej.mjgallery.library.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MemoryMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test fun upgradeFromSixteenOnlyCreatesTheEmptyMemoryTablesAndKeepsHiddenState() {
        val name = "library-v16-v17"
        helper.createDatabase(name, 16).use { db ->
            db.execSQL("INSERT INTO hidden_item VALUES ('external_primary', 'IMAGE', 7, 70, 1)")
            db.execSQL("INSERT INTO hidden_album VALUES ('external_primary', 'Pictures/Secret/', 2)")
        }
        helper.runMigrationsAndValidate(name, 17, true, MIGRATION_16_17).use { db ->
            for (table in listOf("memory_progress", "memory_seen_item")) {
                db.query("SELECT COUNT(*) FROM $table").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(table, 0, it.getInt(0))
                }
            }
            db.query("SELECT (SELECT COUNT(*) FROM hidden_item), (SELECT COUNT(*) FROM hidden_album)").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf(1, 1), listOf(it.getInt(0), it.getInt(1)))
            }
            db.execSQL("INSERT INTO memory_progress (cohortId, localEpochDay, timeZoneId) VALUES ('Y1:20000', 20365, 'UTC')")
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.databaseBuilder(context, LibraryDatabase::class.java, name)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).addMigrations(*LIBRARY_MIGRATIONS).build()
        try {
            runBlocking {
                assertEquals(MemoryProgressEntity("Y1:20000", 20365, "UTC"), database.memoryDao().progressOf("Y1:20000"))
                database.memoryDao().write(MemoryProgressEntity("Y1:20000", 20365, "UTC", "external_primary", MediaKind.VIDEO, 9, 1_500, true))
                assertEquals(MediaKind.VIDEO, database.memoryDao().progress(20365, "UTC").single().resumeKind)
            }
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun upgradeFromSeventeenAddsEmptySourceTablesAndKeepsProgress() {
        val name = "library-v17-v18"
        helper.createDatabase(name, 17).use { db ->
            db.execSQL("INSERT INTO memory_progress (cohortId, localEpochDay, timeZoneId, completed) VALUES ('M3:20000', 20092, 'UTC', 1)")
            db.execSQL("INSERT INTO memory_seen_item VALUES ('M3:20000', 'external_primary', 'IMAGE', 4)")
        }
        helper.runMigrationsAndValidate(name, 18, true, MIGRATION_17_18).use { db ->
            db.query("SELECT (SELECT COUNT(*) FROM memory_source_state), (SELECT COUNT(*) FROM memory_source_album)").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf(0, 0), listOf(it.getInt(0), it.getInt(1)))
            }
            db.execSQL("INSERT INTO memory_source_state VALUES (1)")
            db.execSQL("INSERT INTO memory_source_album VALUES ('external_primary', 'DCIM/Camera/')")
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.databaseBuilder(context, LibraryDatabase::class.java, name)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).addMigrations(*LIBRARY_MIGRATIONS).build()
        try {
            runBlocking {
                assertEquals(MemoryProgressEntity("M3:20000", 20092, "UTC", completed = true), database.memoryDao().progressOf("M3:20000"))
                assertEquals(1, database.memorySourceDao().customized())
                database.memorySourceDao().clearCustomized()
                assertEquals(0, database.memorySourceDao().customized())
            }
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }
}
