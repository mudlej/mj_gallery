package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_18_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        COLLECTION_TRIGGER_NAMES.forEach { db.execSQL("DROP TRIGGER IF EXISTS `$it`") }
        DERIVED_TABLES.forEach { db.execSQL("DELETE FROM `$it`") }
        db.execSQL("DROP TABLE IF EXISTS `capture_date`")
        db.execSQL("""CREATE TABLE IF NOT EXISTS `capture_date` (`volumeName` TEXT NOT NULL, `kind` TEXT NOT NULL,
            `mediaStoreId` INTEGER NOT NULL, `dateModifiedSeconds` INTEGER NOT NULL, `size` INTEGER NOT NULL,
            `localMillis` INTEGER, `weak` INTEGER NOT NULL, `offsetSeconds` INTEGER,
            PRIMARY KEY(`volumeName`, `kind`, `mediaStoreId`))""")
        db.execSQL("DROP TABLE IF EXISTS `timeline_day_state`")
        db.execSQL("""CREATE TABLE IF NOT EXISTS `timeline_day_state` (`singletonId` INTEGER NOT NULL,
            `presentationRevision` INTEGER NOT NULL, `accessEpoch` INTEGER NOT NULL, `itemCount` INTEGER NOT NULL,
            `baseRevision` INTEGER NOT NULL, `status` TEXT NOT NULL, PRIMARY KEY(`singletonId`))""")
        db.execSQL("""UPDATE `access_state` SET `phase` = 'EVALUATING', `diagnosticId` = NULL, `timelineItemCount` = 0,
            `albumMetadataReady` = 0, `presentationRevision` = `presentationRevision` + 1""")
        db.execSQL("UPDATE `collection_projection_control` SET `triggersEnabled` = 1, `sortKeyVersion` = ''")
    }
}

internal val COLLECTION_TRIGGER_NAMES = listOf(
    "media_item_collection_insert", "media_item_collection_delete", "media_item_collection_update",
    "folder_node_collection_delete", "folder_sort_key_collection_insert",
)

private val DERIVED_TABLES = listOf(
    "media_item", "reconcile_staging", "exact_tombstone", "volume_checkpoint", "timeline_seek_state",
    "timeline_seek_anchor", "timeline_day_aggregate", "album_aggregate", "folder_membership", "folder_node",
    "folder_sort_key", "pending_date", "date_rule_state",
)
