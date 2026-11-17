package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS `memory_progress` (`cohortId` TEXT NOT NULL, `localEpochDay` INTEGER NOT NULL,
            `timeZoneId` TEXT NOT NULL, `resumeVolumeName` TEXT, `resumeKind` TEXT, `resumeMediaStoreId` INTEGER,
            `resumePositionMillis` INTEGER NOT NULL DEFAULT 0, `completed` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`cohortId`))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS `memory_seen_item` (`cohortId` TEXT NOT NULL, `volumeName` TEXT NOT NULL,
            `kind` TEXT NOT NULL, `mediaStoreId` INTEGER NOT NULL, PRIMARY KEY(`cohortId`, `volumeName`, `kind`, `mediaStoreId`))""")
    }
}
