package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TransferMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())
    @Test fun upgradePreservesOutstandingTrashOperationsAndAddsEmptyTransferJournal() {
        helper.createDatabase("transfer-v7-v8", 7).apply {
            execSQL("INSERT INTO mutation_operation(id,action,createdAtMillis,phase,acknowledged) VALUES('keep','TRASH',1,'UNRESOLVED',0)")
            close()
        }
        helper.runMigrationsAndValidate("transfer-v7-v8", 8, true, MIGRATION_7_8).use { db ->
            db.query("SELECT phase FROM mutation_operation WHERE id = 'keep'").use { assertTrue(it.moveToFirst()); assertEquals("UNRESOLVED", it.getString(0)) }
            db.query("SELECT COUNT(*) FROM transfer_operation").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
        }
    }
}
