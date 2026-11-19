package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.mediaNameSortKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashNameMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "library-v20-v21"

    @After fun delete() { context.deleteDatabase(name) }

    @Test fun upgradeFillsEveryTrashNameKeyAndKeepsEveryRecordedDeletionTime() {
        val rows = (1L..300L).map { id -> Triple(id, NAMES[(id % NAMES.size).toInt()], if (id % 4 == 0L) null else 1_700_000_000_000L + id) }
        helper.createDatabase(name, 20).use { db ->
            for ((id, display, trashedAt) in rows) {
                db.execSQL("""INSERT INTO trash_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, generationAdded, expiresAtSeconds,
                    trashedAtMillis, displayNameSearch, displayNameTurkic, dateUnknown, dateTakenMillis)
                    VALUES ('external_primary', 'IMAGE', ?, 'DCIM/', ?, 'image/jpeg', 1, 1, 0, ?, ?, 1, 10, 3, NULL, ?, ?, ?, ?, ?, NULL)""",
                    arrayOf<Any?>(id, display, id * 1_000, id, 1_800_000_000L + id, trashedAt, display.lowercase(), display.lowercase(),
                        if (trashedAt == null) 1 else 0))
            }
            db.execSQL("INSERT INTO trash_state (singletonId, initialized, revision) VALUES (1, 1, 7)")
        }
        helper.runMigrationsAndValidate(name, 21, true, MIGRATION_20_21).use { db ->
            val migrated = db.query("SELECT mediaStoreId, displayName, trashedAtMillis, nameSortKey FROM trash_item ORDER BY mediaStoreId")
                .use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(listOf(cursor.getLong(0), cursor.getString(1),
                            if (cursor.isNull(2)) null else cursor.getLong(2), cursor.getString(3)))
                    }
                }
            assertEquals(rows.map { (id, display, trashedAt) -> listOf(id, display, trashedAt, mediaNameSortKey(display)) }, migrated)
            db.query("SELECT initialized, revision FROM trash_state").use {
                it.moveToFirst()
                assertEquals(listOf(1, 7), listOf(it.getInt(0), it.getInt(1)))
            }
        }
    }

    private companion object {
        val NAMES = listOf("IMG_0012.jpg", "img 2.JPG", "صورة ١٠.png", "Ärger.jpg", "video.mp4")
    }
}
