package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditCommitMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "library-v21-v22"

    @After fun delete() { context.deleteDatabase(name) }

    @Test fun upgradeKeepsJournalsAndClaimsAndAddsAnEmptyEditJournal() {
        helper.createDatabase(name, 21).use { db ->
            db.execSQL("INSERT INTO mutation_key_claim (volumeName, kind, mediaStoreId, operationId) VALUES ('external_primary', 'IMAGE', 5, 'op')")
            db.execSQL("""INSERT INTO trash_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, generationAdded, expiresAtSeconds,
                trashedAtMillis, displayNameSearch, displayNameTurkic, dateUnknown, dateTakenMillis, nameSortKey)
                VALUES ('external_primary', 'IMAGE', 9, 'DCIM/', 'a.jpg', 'image/jpeg', 1, 1, 0, 1000, 1, 1, 10, 3, NULL, 1800000000, 1700000000000,
                'a.jpg', 'a.jpg', 0, NULL, 'a.jpg')""")
        }
        helper.runMigrationsAndValidate(name, 22, true, MIGRATION_21_22).use { db ->
            db.query("SELECT operationId FROM mutation_key_claim").use { it.moveToFirst(); assertEquals("op", it.getString(0)) }
            db.query("SELECT displayName, trashedAtMillis FROM trash_item").use {
                it.moveToFirst()
                assertEquals("a.jpg" to 1_700_000_000_000L, it.getString(0) to it.getLong(1))
            }
            db.query("SELECT COUNT(*) FROM edit_commit").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
            db.execSQL("""INSERT INTO edit_commit (operationId, mode, phase, sourceVolume, kind, sourceId, sourceName, sourceVersion,
                sourceGeneration, sourceSize, sourceDateTaken, mimeType, extension, stagedPath, stagedBytes, stagedSha256, backupPath,
                backupSha256, outputUri, outputId, failure, originalKept, acknowledged, createdAtMillis)
                VALUES ('id', 'REPLACE', 'WRITING', 'external_primary', 'IMAGE', 5, 'a.jpg', 'v', 3, 10, NULL, 'image/jpeg', 'jpg',
                '/s', 12, 'ab', '/b', 'cd', NULL, NULL, NULL, 1, 0, 1)""")
            db.query("SELECT phase, backupSha256 FROM edit_commit").use {
                it.moveToFirst()
                assertEquals("WRITING" to "cd", it.getString(0) to it.getString(1))
            }
        }
    }
}
