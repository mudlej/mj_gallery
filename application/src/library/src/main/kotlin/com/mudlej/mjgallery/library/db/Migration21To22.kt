package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS edit_commit (
            operationId TEXT NOT NULL PRIMARY KEY, mode TEXT NOT NULL, phase TEXT NOT NULL,
            sourceVolume TEXT NOT NULL, kind TEXT NOT NULL, sourceId INTEGER NOT NULL, sourceName TEXT NOT NULL,
            sourceVersion TEXT NOT NULL, sourceGeneration INTEGER NOT NULL, sourceSize INTEGER NOT NULL,
            sourceDateTaken INTEGER, mimeType TEXT NOT NULL, extension TEXT NOT NULL, stagedPath TEXT NOT NULL,
            stagedBytes INTEGER NOT NULL, stagedSha256 TEXT NOT NULL, backupPath TEXT, backupSha256 TEXT,
            outputUri TEXT, outputId INTEGER, failure TEXT, originalKept INTEGER NOT NULL,
            acknowledged INTEGER NOT NULL, createdAtMillis INTEGER NOT NULL, observedGeneration INTEGER)""")
    }
}
