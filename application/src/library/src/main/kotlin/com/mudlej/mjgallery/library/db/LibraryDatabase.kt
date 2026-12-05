package com.mudlej.mjgallery.library.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TransferOperationEntity::class,
        TransferItemEntity::class,
        EditCommitEntity::class,
        TrashItemEntity::class,
        TrashStateEntity::class,
        MutationOperationEntity::class,
        MutationItemEntity::class,
        MutationBatchEntity::class,
        MutationKeyClaimEntity::class,
        ExactTombstoneEntity::class,
        HiddenItemEntity::class,
        HiddenAlbumEntity::class,
        AlbumLastVisitedEntity::class,
        MemoryProgressEntity::class,
        MemorySeenItemEntity::class,
        MemorySourceStateEntity::class,
        MemorySourceAlbumEntity::class,
        CaptureDateEntity::class,
        PendingDateEntity::class,
        DateRuleStateEntity::class,
        AccessStateEntity::class,
        VolumeCheckpointEntity::class,
        MediaItemEntity::class,
        ReconcileStagingEntity::class,
        TimelineSeekStateEntity::class,
        TimelineSeekAnchorEntity::class,
        TimelineDayStateEntity::class,
        TimelineDayAggregateEntity::class,
        AlbumAggregateEntity::class,
        FolderNodeEntity::class,
        FolderMembershipEntity::class,
        FolderSortKeyEntity::class,
        CollectionProjectionControlEntity::class,
    ],
    version = 26,
    exportSchema = true,
)
@TypeConverters(LibraryTypeConverters::class)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun transferDao(): TransferJournalDao
    abstract fun editDao(): EditJournalDao
    abstract fun trashDao(): TrashDao
    abstract fun mutationDao(): MutationJournalDao
    abstract fun libraryDao(): LibraryProjectionDao
    abstract fun timelineDao(): TimelineDao
    abstract fun albumDao(): AlbumDao
    abstract fun folderDao(): FolderDao
    abstract fun hiddenDao(): HiddenDao
    abstract fun lockedDao(): LockedDao
    abstract fun albumLastVisitedDao(): AlbumLastVisitedDao
    abstract fun memoryDao(): MemoryDao
    abstract fun memorySourceDao(): MemorySourceDao
    abstract fun captureDateDao(): CaptureDateDao
    abstract fun orderedMediaDao(): OrderedMediaDao
    abstract fun nameSortKeyDao(): NameSortKeyDao
    abstract fun searchDao(): SearchDao
}

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `volume_checkpoint` (
                `volumeName` TEXT NOT NULL,
                `opaqueVersion` TEXT NOT NULL,
                `durableGeneration` INTEGER NOT NULL,
                `mounted` INTEGER NOT NULL,
                `reconcileState` TEXT NOT NULL,
                `committedAccessEpoch` INTEGER NOT NULL,
                PRIMARY KEY(`volumeName`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `volume_checkpoint` (
                `volumeName`, `opaqueVersion`, `durableGeneration`, `mounted`,
                `reconcileState`, `committedAccessEpoch`
            )
            SELECT `volumeName`, `opaqueVersion`, `observedGeneration`, `mounted`,
                CASE WHEN `mounted` = 1 THEN 'READY' ELSE 'UNAVAILABLE' END,
                `committedAccessEpoch`
            FROM `volume_state`
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE `volume_state`")
        db.execSQL(
            "ALTER TABLE `reconcile_staging` ADD COLUMN `isPending` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            "ALTER TABLE `reconcile_staging` ADD COLUMN `isTrashed` INTEGER NOT NULL DEFAULT 0",
        )
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE `access_state` ADD COLUMN `presentationRevision` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            "ALTER TABLE `access_state` ADD COLUMN `timelineItemCount` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            "ALTER TABLE `media_item` ADD COLUMN `timelineSortInstant` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            "ALTER TABLE `media_item` ADD COLUMN `dateAddedSortValue` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            "ALTER TABLE `media_item` ADD COLUMN `mediaStoreIdSortValue` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            """
            UPDATE `media_item`
            SET `timelineSortInstant` = 9223372036854775807 - `timelineInstant`,
                `dateAddedSortValue` = 9223372036854775807 - `dateAdded`,
                `mediaStoreIdSortValue` = 9223372036854775807 - `mediaStoreId`
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS `index_media_item_active_timeline_seek`
            ON `media_item` (
                `accessEpoch`, `timelineSortInstant`, `dateAddedSortValue`,
                `volumeName`, `kind`, `mediaStoreIdSortValue`
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            UPDATE `access_state`
            SET `timelineItemCount` = CASE
                WHEN `phase` != 'READY' THEN 0
                ELSE (
                    SELECT COUNT(*)
                    FROM `media_item` AS m
                    JOIN `volume_checkpoint` AS v
                      ON v.`volumeName` = m.`volumeName`
                     AND v.`mounted` = 1
                     AND v.`reconcileState` = 'READY'
                     AND v.`committedAccessEpoch` = `access_state`.`accessEpoch`
                    WHERE m.`accessEpoch` = `access_state`.`accessEpoch`
                      AND (
                          (m.`kind` = 'IMAGE' AND `access_state`.`imageGrant` != 'DENIED')
                          OR
                          (m.`kind` = 'VIDEO' AND `access_state`.`videoGrant` != 'DENIED')
                      )
                )
            END
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `timeline_seek_state` (
                `singletonId` INTEGER NOT NULL,
                `presentationRevision` INTEGER NOT NULL,
                `accessEpoch` INTEGER NOT NULL,
                `itemCount` INTEGER NOT NULL,
                `stride` INTEGER NOT NULL,
                `status` TEXT NOT NULL,
                PRIMARY KEY(`singletonId`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `timeline_seek_anchor` (
                `ordinal` INTEGER NOT NULL,
                `presentationRevision` INTEGER NOT NULL,
                `accessEpoch` INTEGER NOT NULL,
                `timelineInstant` INTEGER NOT NULL,
                `dateAdded` INTEGER NOT NULL,
                `volumeName` TEXT NOT NULL,
                `kind` TEXT NOT NULL,
                `mediaStoreId` INTEGER NOT NULL,
                `timelineSortInstant` INTEGER NOT NULL,
                `dateAddedSortValue` INTEGER NOT NULL,
                `mediaStoreIdSortValue` INTEGER NOT NULL,
                PRIMARY KEY(`ordinal`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS `index_timeline_seek_anchor_position`
            ON `timeline_seek_anchor` (
                `presentationRevision` ASC,
                `accessEpoch` ASC,
                `timelineSortInstant` ASC,
                `dateAddedSortValue` ASC,
                `volumeName` ASC,
                `kind` ASC,
                `mediaStoreIdSortValue` ASC
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS `index_timeline_seek_anchor_ordinal`
            ON `timeline_seek_anchor` (
                `presentationRevision`, `accessEpoch`, `ordinal`
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT OR REPLACE INTO `timeline_seek_state` (
                `singletonId`, `presentationRevision`, `accessEpoch`, `itemCount`, `stride`, `status`
            )
            SELECT 1, `presentationRevision`, `accessEpoch`, `timelineItemCount`, 512, 'DIRTY'
            FROM `access_state`
            WHERE `singletonId` = 1
            """.trimIndent(),
        )
    }
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `access_state` ADD COLUMN `albumMetadataReady` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `media_item` ADD COLUMN `relativePath` TEXT")
        db.execSQL("ALTER TABLE `reconcile_staging` ADD COLUMN `relativePath` TEXT")
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS `index_media_item_active_album`
            ON `media_item` (
                `accessEpoch`, `volumeName`, `relativePath`, `timelineSortInstant`,
                `dateAddedSortValue`, `kind`, `mediaStoreIdSortValue`
            )
            """.trimIndent(),
        )
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        installCollectionProjectionSchema(db)
        db.execSQL(
            "UPDATE `collection_projection_control` SET `cachedRebuildAllowed` = " +
                "(SELECT `albumMetadataReady` FROM `access_state` WHERE `singletonId` = 1)",
        )
        db.execSQL("UPDATE `access_state` SET `albumMetadataReady` = 0")
    }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `timeline_day_state` (
                `singletonId` INTEGER NOT NULL,
                `presentationRevision` INTEGER NOT NULL,
                `accessEpoch` INTEGER NOT NULL,
                `itemCount` INTEGER NOT NULL,
                `timeZoneId` TEXT NOT NULL,
                `baseRevision` INTEGER NOT NULL,
                `status` TEXT NOT NULL,
                PRIMARY KEY(`singletonId`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `timeline_day_aggregate` (
                `epochDay` INTEGER NOT NULL,
                `itemCount` INTEGER NOT NULL,
                `changedRevision` INTEGER NOT NULL,
                PRIMARY KEY(`epochDay`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS `index_timeline_day_aggregate_changedRevision`
            ON `timeline_day_aggregate` (`changedRevision`)
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT OR REPLACE INTO `timeline_day_state` (
                `singletonId`, `presentationRevision`, `accessEpoch`, `itemCount`,
                `timeZoneId`, `baseRevision`, `status`
            )
            SELECT 1, `presentationRevision`, `accessEpoch`, `timelineItemCount`,
                   '', `presentationRevision`, 'DIRTY'
            FROM `access_state`
            WHERE `singletonId` = 1
            """.trimIndent(),
        )
        db.execSQL("DROP TRIGGER IF EXISTS `media_item_collection_insert`")
        db.execSQL("DROP TRIGGER IF EXISTS `media_item_collection_update`")
        installCollectionProjectionSchema(db)
    }
}
