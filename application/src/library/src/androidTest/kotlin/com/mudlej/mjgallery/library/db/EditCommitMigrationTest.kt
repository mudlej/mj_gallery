package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditCommitMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "library-v22-v23"

    @After fun delete() { context.deleteDatabase(name) }

    @Test fun upgradeKeepsJournalsAndClaimsAndAddsAnEmptyEditJournal() {
        helper.createDatabase(name, 22).use { db ->
            db.execSQL("INSERT INTO mutation_key_claim (volumeName, kind, mediaStoreId, operationId) VALUES ('external_primary', 'IMAGE', 5, 'op')")
            db.execSQL("""INSERT INTO trash_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, generationAdded, expiresAtSeconds,
                trashedAtMillis, displayNameSearch, displayNameTurkic, dateUnknown, dateTakenMillis, nameSortKey)
                VALUES ('external_primary', 'IMAGE', 9, 'DCIM/', 'a.jpg', 'image/jpeg', 1, 1, 0, 1000, 1, 1, 10, 3, NULL, 1800000000, 1700000000000,
                'a.jpg', 'a.jpg', 0, NULL, 'a.jpg')""")
        }
        helper.runMigrationsAndValidate(name, 23, true, MIGRATION_22_23).use { db ->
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

    @Test fun upgradeTo25KeepsMetadataAndTargetsCopiesAtTheEditAlbum() {
        val upgraded = "library-v24-v25"
        try {
            helper.createDatabase(upgraded, 24).use { db ->
                for ((id, mode) in listOf("copy" to "SAVE_COPY", "replace" to "REPLACE")) db.execSQL("""INSERT INTO edit_commit (operationId,
                    mode, phase, sourceVolume, kind, sourceId, sourceName, sourceVersion, sourceGeneration, sourceSize, sourceDateTaken,
                    mimeType, extension, stagedPath, stagedBytes, stagedSha256, backupPath, backupSha256, outputUri, outputId, failure,
                    originalKept, acknowledged, createdAtMillis, observedGeneration)
                    VALUES ('$id', '$mode', 'COPYING', 'external_primary', 'IMAGE', 5, 'a.jpg', 'v', 3, 10, 7, 'image/jpeg', 'jpg',
                    '/s', 12, 'ab', NULL, NULL, NULL, NULL, NULL, 1, 0, 1, NULL)""")
            }
            helper.runMigrationsAndValidate(upgraded, 25, true, MIGRATION_24_25).use { db ->
                db.query("SELECT operationId, metadataPolicy, targetVolume, targetPath, sourceDateTaken FROM edit_commit ORDER BY operationId").use {
                    it.moveToFirst()
                    assertEquals(listOf("copy", "KEEP", "external_primary", "Pictures/MJ Gallery/", "7"), (0..4).map(it::getString))
                    it.moveToNext()
                    assertEquals(listOf("replace", "KEEP", null, null), (0..3).map(it::getString))
                }
                db.execSQL("""INSERT INTO edit_commit (operationId, mode, phase, sourceVolume, kind, sourceId, sourceName, sourceVersion,
                    sourceGeneration, sourceSize, mimeType, extension, stagedPath, stagedBytes, stagedSha256, originalKept, acknowledged,
                    createdAtMillis, metadataPolicy, targetVolume, targetPath)
                    VALUES ('convert', 'CONVERT', 'ACCEPTED', 'card', 'VIDEO', 6, 'b.mov', 'v', 3, 10, 'video/mp4', 'mp4', '/s', 12, 'ab',
                    1, 0, 2, 'REMOVE', 'card', 'DCIM/Camera/')""")
                db.query("SELECT metadataPolicy, targetVolume, targetPath FROM edit_commit WHERE operationId = 'convert'").use {
                    it.moveToFirst()
                    assertEquals(listOf("REMOVE", "card", "DCIM/Camera/"), (0..2).map(it::getString))
                }
            }
        } finally { context.deleteDatabase(upgraded) }
    }

    @Test fun upgradeTo26KeepsEveryRowAndAllowsImportedRowsAndAnOutputKind() {
        val upgraded = "library-v25-v26"
        try {
            helper.createDatabase(upgraded, 25).use { db ->
                db.execSQL("""INSERT INTO edit_commit (operationId, mode, phase, sourceVolume, kind, sourceId, sourceName, sourceVersion,
                    sourceGeneration, sourceSize, sourceDateTaken, mimeType, extension, stagedPath, stagedBytes, stagedSha256, backupPath,
                    backupSha256, outputUri, outputId, failure, originalKept, acknowledged, createdAtMillis, observedGeneration,
                    metadataPolicy, targetVolume, targetPath)
                    VALUES ('replace', 'REPLACE', 'NEEDS_RESTORE', 'external_primary', 'IMAGE', 5, 'a.jpg', 'v', 3, 10, 7, 'image/jpeg',
                    'jpg', '/s', 12, 'ab', '/b', 'cd', NULL, NULL, 'INTERRUPTED', 0, 1, 1, 4, 'REMOVE', NULL, NULL)""")
                db.execSQL("""INSERT INTO edit_commit (operationId, mode, phase, sourceVolume, kind, sourceId, sourceName, sourceVersion,
                    sourceGeneration, sourceSize, mimeType, extension, stagedPath, stagedBytes, stagedSha256, outputUri, outputId,
                    originalKept, acknowledged, createdAtMillis, targetVolume, targetPath)
                    VALUES ('copy', 'SAVE_COPY', 'COPYING', 'card', 'VIDEO', 6, 'b.mp4', 'w', 8, 20, 'video/mp4', 'mp4', '/t', 30, 'ef',
                    'content://media/external_primary/video/media/9', 9, 1, 0, 2, 'external_primary', 'Pictures/MJ Gallery/')""")
                db.execSQL("INSERT INTO mutation_key_claim (volumeName, kind, mediaStoreId, operationId) VALUES ('card', 'VIDEO', 6, 'copy')")
            }
            helper.runMigrationsAndValidate(upgraded, 26, true, MIGRATION_25_26).use { db ->
                db.query("""SELECT operationId, mode, phase, sourceVolume, kind, sourceId, sourceName, sourceVersion, sourceGeneration,
                    sourceSize, sourceDateTaken, mimeType, extension, stagedPath, stagedBytes, stagedSha256, backupPath, backupSha256,
                    outputUri, outputId, failure, originalKept, acknowledged, createdAtMillis, observedGeneration, metadataPolicy,
                    targetVolume, targetPath, outputKind FROM edit_commit ORDER BY operationId""").use {
                    it.moveToFirst()
                    assertEquals(listOf("copy", "SAVE_COPY", "COPYING", "card", "VIDEO", "6", "b.mp4", "w", "8", "20", null, "video/mp4",
                        "mp4", "/t", "30", "ef", null, null, "content://media/external_primary/video/media/9", "9", null, "1", "0", "2", null,
                        "KEEP", "external_primary", "Pictures/MJ Gallery/", null), (0..28).map(it::getString))
                    it.moveToNext()
                    assertEquals(listOf("replace", "REPLACE", "NEEDS_RESTORE", "external_primary", "IMAGE", "5", "a.jpg", "v", "3", "10",
                        "7", "image/jpeg", "jpg", "/s", "12", "ab", "/b", "cd", null, null, "INTERRUPTED", "0", "1", "1", "4", "REMOVE",
                        null, null, null), (0..28).map(it::getString))
                    assertFalse(it.moveToNext())
                }
                db.query("SELECT operationId FROM mutation_key_claim").use { it.moveToFirst(); assertEquals("copy", it.getString(0)) }
                db.execSQL("""INSERT INTO edit_commit (operationId, mode, phase, sourceVolume, kind, sourceId, sourceName, sourceVersion,
                    sourceGeneration, sourceSize, sourceDateTaken, mimeType, extension, stagedPath, stagedBytes, stagedSha256, originalKept,
                    acknowledged, createdAtMillis, targetVolume, targetPath, outputKind)
                    VALUES ('imported', 'SAVE_COPY', 'ACCEPTED', NULL, 'IMAGE', NULL, 'holiday.jpg', NULL, NULL, NULL, 5, 'image/jpeg',
                    'jpg', '/u', 40, 'gh', 1, 0, 3, 'external_primary', 'Pictures/MJ Gallery/', 'IMAGE')""")
                db.query("SELECT sourceVolume, sourceId, sourceSize, metadataPolicy, outputKind FROM edit_commit WHERE operationId = 'imported'").use {
                    it.moveToFirst()
                    assertEquals(listOf(null, null, null, "KEEP", "IMAGE"), (0..4).map(it::getString))
                }
            }
        } finally { context.deleteDatabase(upgraded) }
    }
}
