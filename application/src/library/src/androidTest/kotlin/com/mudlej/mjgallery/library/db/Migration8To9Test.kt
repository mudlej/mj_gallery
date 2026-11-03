package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class Migration8To9Test {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test fun upgradePreservesMutationItemsAndAddsNullablePathAndEmptyTombstones() {
        val name = "library-v8-v9"
        helper.createDatabase(name, 8).apply {
            execSQL("INSERT INTO mutation_operation VALUES('keep', 'TRASH', 1, 'UNRESOLVED', 0)")
            execSQL("""INSERT INTO mutation_item (
                operationId, ordinal, batchId, volumeName, kind, mediaStoreId, uri, displayName,
                expectedVersion, expectedEpoch, imageGrant, videoGrant, expectedGeneration,
                expectedGenerationAdded, expectedSize, expectedTrashed, expectedDateAdded, status, reason
            ) VALUES ('keep', 0, 0, 'external_primary', 'IMAGE', 42, 'uri', 'photo.jpg',
                'v1', 1, 'FULL', 'FULL', 5, 2, 100, 0, 123, 'UNRESOLVED', 'PROVIDER_UNAVAILABLE')""")
            execSQL("INSERT INTO mutation_key_claim VALUES('external_primary', 'IMAGE', 42, 'keep')")
            close()
        }
        helper.runMigrationsAndValidate(name, 9, true, MIGRATION_8_9).use { db ->
            db.query("SELECT mediaStoreId, expectedGenerationAdded, status, relativePath FROM mutation_item WHERE operationId = 'keep'").use {
                assertTrue(it.moveToFirst())
                assertEquals(42L, it.getLong(0))
                assertEquals(2L, it.getLong(1))
                assertEquals("UNRESOLVED", it.getString(2))
                assertTrue(it.isNull(3))
                assertEquals(1, it.count)
            }
            db.query("SELECT operationId FROM mutation_key_claim").use {
                assertTrue(it.moveToFirst())
                assertEquals("keep", it.getString(0))
            }
            db.query("SELECT COUNT(*) FROM exact_tombstone").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.execSQL("UPDATE mutation_item SET relativePath = 'DCIM/Camera/' WHERE operationId = 'keep'")
            db.execSQL("INSERT INTO exact_tombstone VALUES('external_primary', 'IMAGE', 42, 6)")
        }
    }

    @Test fun versionSixCanStillMigrateThroughTheOriginalMutationSchema() {
        val name = "library-v6-v9"
        helper.createDatabase(name, 6).close()
        helper.runMigrationsAndValidate(name, 9, true, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9).close()
    }
}
