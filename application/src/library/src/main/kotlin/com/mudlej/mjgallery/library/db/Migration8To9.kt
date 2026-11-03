package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE mutation_item ADD COLUMN relativePath TEXT")
        db.execSQL("""CREATE TABLE IF NOT EXISTS exact_tombstone (
            volumeName TEXT NOT NULL, kind TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
            generation INTEGER NOT NULL, PRIMARY KEY(volumeName, kind, mediaStoreId))""")
    }
}
