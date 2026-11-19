package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SortMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test fun upgradeFromTwelveAddsTheEmptyNameKeyAndTheThreeIndexesWithoutRewritingRows() {
        val name = "library-v12-v13"
        helper.createDatabase(name, 12).use { db ->
            db.execSQL("INSERT INTO collection_projection_control (singletonId, triggersEnabled, cachedRebuildAllowed, sortKeyVersion) VALUES (1, 1, 1, 'icu')")
            db.execSQL(
                """
                INSERT INTO media_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch,
                    timelineSortInstant, dateAddedSortValue, mediaStoreIdSortValue)
                VALUES ('external_primary', 'IMAGE', 7, 'Pictures/', 'IMG_7.jpg', 'image/jpeg', 1, 1, 0, 7000, 7, 3, 42, 1,
                    9223372036854768807, 9223372036854775800, 9223372036854775800)
                """.trimIndent(),
            )
        }
        helper.runMigrationsAndValidate(name, 13, true, MIGRATION_12_13).use { db ->
            db.query("SELECT nameSortKey, displayName, size, generationModified FROM media_item").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf("", "IMG_7.jpg", "42", "3"), (0..3).map(it::getString))
            }
            db.query("SELECT mediaNameKeyVersion, sortKeyVersion FROM collection_projection_control").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf("", "icu"), (0..1).map(it::getString))
            }
            val indexes = db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'media_item'").use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            assertTrue(indexes.toString(), indexes.containsAll(listOf("index_media_item_album_added", "index_media_item_album_name",
                "index_media_item_album_size", "index_media_item_active_timeline", "index_media_item_active_album",
                "index_media_item_active_timeline_seek")))
            db.query("SELECT COUNT(*) FROM pragma_table_info('reconcile_staging') WHERE name = 'nameSortKey'").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
            }
        }
    }

    @Test fun upgradeFromThirteenOnlyAddsTheTimelineDateAddedIndex() {
        val name = "library-v13-v14"
        helper.createDatabase(name, 13).close()
        helper.runMigrationsAndValidate(name, 14, true, MIGRATION_13_14).use { db ->
            db.query("SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'index_media_item_timeline_added'").use {
                assertTrue(it.moveToFirst())
                assertTrue(it.getString(0), it.getString(0).contains("`accessEpoch`, `dateAddedSortValue`, `timelineSortInstant`"))
            }
        }
    }
}
