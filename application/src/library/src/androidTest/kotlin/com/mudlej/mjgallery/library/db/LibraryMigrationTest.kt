package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun versionOneCheckpointAndStagingTruthMigratesToVersionTwo() {
        helper.createDatabase(DATABASE_NAME, 1).apply {
            execSQL(
                """
                INSERT INTO access_state (
                    singletonId, imageGrant, videoGrant, accessEpoch, phase, diagnosticId
                ) VALUES (1, 'FULL', 'FULL', 7, 'READY', NULL)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO volume_state (
                    volumeName, mounted, opaqueVersion, observedGeneration, committedAccessEpoch
                ) VALUES ('external_primary', 1, 'v1', 42, 7)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO reconcile_staging (
                    runId, volumeName, kind, mediaStoreId, displayName, mimeType,
                    width, height, durationMillis, timelineInstant, dateAdded,
                    generationModified, size, candidateAccessEpoch, seenInFinalFence
                ) VALUES (
                    'run', 'external_primary', 'IMAGE', 1, 'one', 'image/jpeg',
                    10, 10, 0, 100, 90, 42, 5, 7, 1
                )
                """.trimIndent(),
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            DATABASE_NAME,
            2,
            true,
            MIGRATION_1_2,
        )
        migrated.query(
            """
            SELECT opaqueVersion, durableGeneration, mounted, reconcileState, committedAccessEpoch
            FROM volume_checkpoint WHERE volumeName = 'external_primary'
            """.trimIndent(),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("v1", cursor.getString(0))
            assertEquals(42L, cursor.getLong(1))
            assertEquals(1, cursor.getInt(2))
            assertEquals("READY", cursor.getString(3))
            assertEquals(7L, cursor.getLong(4))
        }
        migrated.query(
            "SELECT isPending, isTrashed FROM reconcile_staging WHERE runId = 'run'",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
            assertEquals(0, cursor.getInt(1))
        }
        migrated.close()
    }

    private companion object {
        const val DATABASE_NAME = "library-migration-test"
    }
}
