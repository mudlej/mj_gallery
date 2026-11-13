package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS hidden_item (
            volumeName TEXT NOT NULL, kind TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
            dateAdded INTEGER NOT NULL, hiddenAtMillis INTEGER NOT NULL,
            PRIMARY KEY(volumeName, kind, mediaStoreId))""")
        db.execSQL("DROP TRIGGER IF EXISTS media_item_collection_insert")
        db.execSQL("DROP TRIGGER IF EXISTS media_item_collection_update")
        db.execSQL("DROP TRIGGER IF EXISTS media_item_collection_delete")
        installCollectionProjectionSchema(db)
    }
}
