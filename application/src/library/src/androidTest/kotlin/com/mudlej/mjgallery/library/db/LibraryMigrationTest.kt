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
    fun versionOneCheckpointAndStagingTruthMigratesThroughVersionThree() {
        helper.createDatabase(VERSION_ONE_DATABASE, 1).apply {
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
            VERSION_ONE_DATABASE,
            3,
            true,
            MIGRATION_1_2,
            MIGRATION_2_3,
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
        migrated.query(
            "SELECT presentationRevision, timelineItemCount FROM access_state WHERE singletonId = 1",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0L, cursor.getLong(0))
            assertEquals(0, cursor.getInt(1))
        }
        assertDirtySeekState(migrated, revision = 0, epoch = 7, itemCount = 0)
        assertDisposableAnchorsEmpty(migrated)
        migrated.close()
    }

    @Test
    fun versionTwoReadyProjectionBackfillsOnlyActiveTimelineCount() {
        helper.createDatabase(VERSION_TWO_READY_DATABASE, 2).apply {
            execSQL(
                """
                INSERT INTO access_state (
                    singletonId, imageGrant, videoGrant, accessEpoch, phase, diagnosticId
                ) VALUES (1, 'FULL', 'DENIED', 7, 'READY', NULL)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO volume_checkpoint (
                    volumeName, opaqueVersion, durableGeneration, mounted,
                    reconcileState, committedAccessEpoch
                ) VALUES
                    ('external_primary', 'v1', 10, 1, 'READY', 7),
                    ('card', 'v1', 10, 0, 'UNAVAILABLE', 7),
                    ('stale', 'v1', 10, 1, 'READY', 6)
                """.trimIndent(),
            )
            insertVersionTwoMedia("external_primary", "IMAGE", 1, 7)
            insertVersionTwoMedia("external_primary", "VIDEO", 2, 7)
            insertVersionTwoMedia("card", "IMAGE", 3, 7)
            insertVersionTwoMedia("stale", "IMAGE", 4, 6)
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            VERSION_TWO_READY_DATABASE,
            3,
            true,
            MIGRATION_2_3,
        )
        migrated.query(
            "SELECT presentationRevision, timelineItemCount FROM access_state WHERE singletonId = 1",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0L, cursor.getLong(0))
            assertEquals(1, cursor.getInt(1))
        }
        migrated.query(
            """
            SELECT COUNT(*),
                   MAX(CASE WHEN mediaStoreId = 1 THEN timelineSortInstant END),
                   MAX(CASE WHEN mediaStoreId = 1 THEN dateAddedSortValue END),
                   MAX(CASE WHEN mediaStoreId = 1 THEN mediaStoreIdSortValue END)
            FROM media_item
            """.trimIndent(),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(4, cursor.getInt(0))
            assertEquals(Long.MAX_VALUE - 1, cursor.getLong(1))
            assertEquals(Long.MAX_VALUE - 1, cursor.getLong(2))
            assertEquals(Long.MAX_VALUE - 1, cursor.getLong(3))
        }
        assertDirtySeekState(migrated, revision = 0, epoch = 7, itemCount = 1)
        assertDisposableAnchorsEmpty(migrated)
        migrated.close()
    }

    @Test
    fun versionTwoUnavailableProjectionDoesNotMigrateRowsAsReadyEmptyTruth() {
        helper.createDatabase(VERSION_TWO_UNAVAILABLE_DATABASE, 2).apply {
            execSQL(
                """
                INSERT INTO access_state (
                    singletonId, imageGrant, videoGrant, accessEpoch, phase, diagnosticId
                ) VALUES (1, 'FULL', 'FULL', 9, 'UNAVAILABLE', 'diagnostic')
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO volume_checkpoint (
                    volumeName, opaqueVersion, durableGeneration, mounted,
                    reconcileState, committedAccessEpoch
                ) VALUES ('external_primary', 'v1', 10, 1, 'READY', 9)
                """.trimIndent(),
            )
            insertVersionTwoMedia("external_primary", "IMAGE", 1, 9)
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            VERSION_TWO_UNAVAILABLE_DATABASE,
            3,
            true,
            MIGRATION_2_3,
        )
        migrated.query(
            """
            SELECT phase, diagnosticId, presentationRevision, timelineItemCount
            FROM access_state WHERE singletonId = 1
            """.trimIndent(),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("UNAVAILABLE", cursor.getString(0))
            assertEquals("diagnostic", cursor.getString(1))
            assertEquals(0L, cursor.getLong(2))
            assertEquals(0, cursor.getInt(3))
        }
        assertDirtySeekState(migrated, revision = 0, epoch = 9, itemCount = 0)
        assertDisposableAnchorsEmpty(migrated)
        migrated.close()
    }

    private fun assertDirtySeekState(
        database: androidx.sqlite.db.SupportSQLiteDatabase,
        revision: Long,
        epoch: Long,
        itemCount: Int,
    ) {
        database.query(
            """
            SELECT presentationRevision, accessEpoch, itemCount, stride, status
            FROM timeline_seek_state WHERE singletonId = 1
            """.trimIndent(),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(revision, cursor.getLong(0))
            assertEquals(epoch, cursor.getLong(1))
            assertEquals(itemCount, cursor.getInt(2))
            assertEquals(512, cursor.getInt(3))
            assertEquals("DIRTY", cursor.getString(4))
        }
    }

    private fun assertDisposableAnchorsEmpty(
        database: androidx.sqlite.db.SupportSQLiteDatabase,
    ) {
        database.query("SELECT COUNT(*) FROM timeline_seek_anchor").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
    }

    private fun androidx.sqlite.db.SupportSQLiteDatabase.insertVersionTwoMedia(
        volumeName: String,
        kind: String,
        mediaStoreId: Long,
        accessEpoch: Long,
    ) {
        execSQL(
            """
            INSERT INTO media_item (
                volumeName, kind, mediaStoreId, displayName, mimeType, width, height,
                durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch
            ) VALUES (?, ?, ?, ?, ?, 1, 1, 0, ?, ?, 1, 1, ?)
            """.trimIndent(),
            arrayOf<Any?>(
                volumeName,
                kind,
                mediaStoreId,
                mediaStoreId.toString(),
                if (kind == "IMAGE") "image/jpeg" else "video/mp4",
                mediaStoreId,
                mediaStoreId,
                accessEpoch,
            ),
        )
    }

    private companion object {
        const val VERSION_ONE_DATABASE = "library-migration-v1-test"
        const val VERSION_TWO_READY_DATABASE = "library-migration-v2-ready-test"
        const val VERSION_TWO_UNAVAILABLE_DATABASE = "library-migration-v2-unavailable-test"
    }
}
