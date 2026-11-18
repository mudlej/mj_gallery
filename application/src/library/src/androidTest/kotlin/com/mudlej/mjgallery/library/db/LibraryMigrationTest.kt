package com.mudlej.mjgallery.library.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.runBlocking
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
    fun versionFivePreservesProjectionRecoveryRowsAndAddsDirtyDayMetadata() {
        helper.createDatabase(VERSION_FIVE_DATABASE, 5).apply {
            execSQL(
                """
                INSERT INTO access_state (
                    singletonId, imageGrant, videoGrant, accessEpoch, phase, diagnosticId,
                    presentationRevision, timelineItemCount, albumMetadataReady
                ) VALUES (1, 'FULL', 'FULL', 21, 'READY', NULL, 12, 1, 1)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO volume_checkpoint (
                    volumeName, opaqueVersion, durableGeneration, mounted,
                    reconcileState, committedAccessEpoch
                ) VALUES ('external_primary', 'v5', 31, 1, 'READY', 21)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO media_item (
                    volumeName, kind, mediaStoreId, relativePath, displayName, mimeType,
                    width, height, durationMillis, timelineInstant, dateAdded,
                    generationModified, size, accessEpoch, timelineSortInstant,
                    dateAddedSortValue, mediaStoreIdSortValue
                ) VALUES (
                    'external_primary', 'IMAGE', 5, 'Pictures/Test/', 'five.jpg',
                    'image/jpeg', 1, 1, 0, 500, 5, 31, 1, 21,
                    9223372036854775307, 9223372036854775802, 9223372036854775802
                )
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO reconcile_staging (
                    runId, volumeName, kind, mediaStoreId, relativePath, displayName,
                    mimeType, width, height, durationMillis, timelineInstant, dateAdded,
                    generationModified, size, isPending, isTrashed, candidateAccessEpoch,
                    seenInFinalFence
                ) VALUES (
                    'unfinished-v5', 'external_primary', 'IMAGE', 6, 'Pictures/Test/',
                    'six.jpg', 'image/jpeg', 1, 1, 0, 600, 6, 32, 1, 0, 0, 21, 1
                )
                """.trimIndent(),
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            VERSION_FIVE_DATABASE,
            6,
            true,
            MIGRATION_5_6,
        )

        listOf("media_item", "volume_checkpoint", "reconcile_staging").forEach { table ->
            migrated.query("SELECT COUNT(*) FROM $table").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
            }
        }
        migrated.query(
            "SELECT presentationRevision, accessEpoch, itemCount, timeZoneId, baseRevision, status " +
                "FROM timeline_day_state WHERE singletonId = 1",
        ).use {
            assertTrue(it.moveToFirst())
            assertEquals(12L, it.getLong(0))
            assertEquals(21L, it.getLong(1))
            assertEquals(1, it.getInt(2))
            assertEquals("", it.getString(3))
            assertEquals(12L, it.getLong(4))
            assertEquals("DIRTY", it.getString(5))
        }
        migrated.query("SELECT COUNT(*) FROM timeline_day_aggregate").use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
        migrated.close()
    }

    @Test
    fun versionFourPreservesAuthorityRowsAndRequiresCollectionProjectionRebuild() {
        helper.createDatabase(VERSION_FOUR_DATABASE, 4).apply {
            execSQL(
                """
                INSERT INTO access_state (
                    singletonId, imageGrant, videoGrant, accessEpoch, phase, diagnosticId,
                    presentationRevision, timelineItemCount, albumMetadataReady
                ) VALUES (1, 'FULL', 'FULL', 13, 'READY', NULL, 8, 1, 1)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO volume_checkpoint (
                    volumeName, opaqueVersion, durableGeneration, mounted,
                    reconcileState, committedAccessEpoch
                ) VALUES ('external_primary', 'v4', 22, 1, 'READY', 13)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO media_item (
                    volumeName, kind, mediaStoreId, relativePath, displayName, mimeType,
                    width, height, durationMillis, timelineInstant, dateAdded,
                    generationModified, size, accessEpoch, timelineSortInstant,
                    dateAddedSortValue, mediaStoreIdSortValue
                ) VALUES (
                    'external_primary', 'IMAGE', 7, 'Pictures/Trips/', 'seven.jpg',
                    'image/jpeg', 1, 1, 0, 700, 7, 22, 1, 13,
                    9223372036854775107, 9223372036854775800, 9223372036854775800
                )
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO reconcile_staging (
                    runId, volumeName, kind, mediaStoreId, relativePath, displayName,
                    mimeType, width, height, durationMillis, timelineInstant, dateAdded,
                    generationModified, size, isPending, isTrashed, candidateAccessEpoch,
                    seenInFinalFence
                ) VALUES (
                    'unfinished', 'external_primary', 'IMAGE', 9, 'Pictures/Pending/',
                    'nine.jpg', 'image/jpeg', 1, 1, 0, 900, 9, 23, 1, 0, 0, 13, 1
                )
                """.trimIndent(),
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            VERSION_FOUR_DATABASE,
            6,
            true,
            MIGRATION_4_5,
            MIGRATION_5_6,
        )
        migrated.query("SELECT albumMetadataReady FROM access_state WHERE singletonId = 1").use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
        migrated.query("SELECT cachedRebuildAllowed FROM collection_projection_control").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
        }
        listOf("media_item", "volume_checkpoint", "reconcile_staging").forEach { table ->
            migrated.query("SELECT COUNT(*) FROM $table").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
            }
        }
        listOf("album_aggregate", "folder_node", "folder_membership", "folder_sort_key").forEach { table ->
            migrated.query("SELECT COUNT(*) FROM $table").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
        migrated.close()

        val database = Room.databaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            LibraryDatabase::class.java,
            VERSION_FOUR_DATABASE,
        ).addCallback(COLLECTION_PROJECTION_CALLBACK)
            .addMigrations(MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18).build()
        try {
            runBlocking {
                val dao = database.libraryDao()
                assertEquals(false, requireNotNull(dao.readPublishedProjection()).albumMetadataReady)
                assertTrue(dao.rebuildCachedCollectionProjectionIfRequired())
                val rebuilt = requireNotNull(dao.readPublishedProjection())
                assertTrue(rebuilt.albumMetadataReady)
                assertEquals(1, rebuilt.itemCount)
                assertEquals("Pictures/Trips/", database.albumDao()
                    .catalogStart(rebuilt.presentationRevision, 1).single().relativePath)
                assertEquals(1, dao.mediaRowsForTest().size)
                assertEquals(1, dao.stagingCountForTest("unfinished"))
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun versionOneCheckpointAndStagingTruthMigratesThroughCurrentVersion() {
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
            6,
            true,
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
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
            6,
            true,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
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
            6,
            true,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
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

    @Test
    fun versionThreeRowsAwaitAuthoritativeAlbumMetadataBackfillWithoutFakePaths() {
        helper.createDatabase(VERSION_THREE_DATABASE, 3).apply {
            execSQL(
                """
                INSERT INTO access_state (
                    singletonId, imageGrant, videoGrant, accessEpoch, phase, diagnosticId,
                    presentationRevision, timelineItemCount
                ) VALUES (1, 'FULL', 'FULL', 11, 'READY', NULL, 4, 1)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO volume_checkpoint (
                    volumeName, opaqueVersion, durableGeneration, mounted,
                    reconcileState, committedAccessEpoch
                ) VALUES ('external_primary', 'v3', 17, 1, 'READY', 11)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO media_item (
                    volumeName, kind, mediaStoreId, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size,
                    accessEpoch, timelineSortInstant, dateAddedSortValue, mediaStoreIdSortValue
                ) VALUES (
                    'external_primary', 'IMAGE', 8, 'eight.jpg', 'image/jpeg', 1, 1,
                    0, 800, 8, 17, 2, 11,
                    9223372036854775007, 9223372036854775799, 9223372036854775799
                )
                """.trimIndent(),
            )
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            VERSION_THREE_DATABASE,
            6,
            true,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
        )
        migrated.query(
            "SELECT albumMetadataReady, presentationRevision, timelineItemCount FROM access_state",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
            assertEquals(4L, cursor.getLong(1))
            assertEquals(1, cursor.getInt(2))
        }
        migrated.query(
            "SELECT volumeName, kind, mediaStoreId, relativePath FROM media_item",
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("external_primary", cursor.getString(0))
            assertEquals("IMAGE", cursor.getString(1))
            assertEquals(8L, cursor.getLong(2))
            assertTrue(cursor.isNull(3))
        }
        migrated.query("SELECT cachedRebuildAllowed FROM collection_projection_control").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        migrated.close()

        val database = Room.databaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            LibraryDatabase::class.java,
            VERSION_THREE_DATABASE,
        ).addCallback(COLLECTION_PROJECTION_CALLBACK)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18).build()
        try {
            runBlocking {
                val dao = database.libraryDao()
                val before = requireNotNull(dao.readPublishedProjection())
                assertEquals(1, before.itemCount)
                assertEquals(false, before.albumMetadataReady)
                assertTrue(dao.mediaRowsForTest().single().relativePath == null)

                val run = "migration-album-backfill"
                dao.insertStaging(
                    listOf(
                        ReconcileStagingEntity(
                            runId = run,
                            volumeName = "external_primary",
                            kind = MediaKind.IMAGE,
                            mediaStoreId = 8,
                            relativePath = "DCIM/Camera/",
                            displayName = "eight.jpg",
                            mimeType = "image/jpeg",
                            width = 1,
                            height = 1,
                            durationMillis = 0,
                            timelineInstant = 800,
                            dateAdded = 8,
                            generationModified = 17,
                            size = 2,
                            candidateAccessEpoch = 11,
                        ),
                    ),
                )
                val checkpoint = requireNotNull(dao.checkpoint("external_primary"))
                assertTrue(
                    dao.publishBackgroundSnapshot(
                        run,
                        11,
                        MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                        listOf(checkpoint),
                    ),
                )
                val after = requireNotNull(dao.readPublishedProjection())
                assertEquals(1, after.itemCount)
                assertTrue(after.albumMetadataReady)
                assertEquals("DCIM/Camera/", dao.mediaRowsForTest().single().relativePath)
            }
        } finally {
            database.close()
        }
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
        const val VERSION_THREE_DATABASE = "library-migration-v3-album-test"
        const val VERSION_FOUR_DATABASE = "library-migration-v4-collection-test"
        const val VERSION_FIVE_DATABASE = "library-migration-v5-day-test"
    }
}
