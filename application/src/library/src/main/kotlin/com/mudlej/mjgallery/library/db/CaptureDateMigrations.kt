package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS capture_date (
            volumeName TEXT NOT NULL, kind TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
            dateModifiedSeconds INTEGER NOT NULL, size INTEGER NOT NULL, instant INTEGER, weak INTEGER NOT NULL,
            PRIMARY KEY(volumeName, kind, mediaStoreId))""")
    }
}

val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS pending_date (
            volumeName TEXT NOT NULL, kind TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
            generationModified INTEGER NOT NULL, timelineInstant INTEGER NOT NULL,
            PRIMARY KEY(volumeName, kind, mediaStoreId))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS date_rule_state (
            volumeName TEXT NOT NULL, ruleVersion INTEGER NOT NULL, PRIMARY KEY(volumeName))""")
        db.execSQL("DROP TRIGGER IF EXISTS media_item_collection_delete")
        db.execSQL("DROP TRIGGER IF EXISTS media_item_collection_update")
    }
}
