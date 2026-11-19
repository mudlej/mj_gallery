package com.mudlej.mjgallery.library.db

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.migration.Migration

val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS `hidden_album` (`volumeName` TEXT NOT NULL, `relativePath` TEXT NOT NULL,
            `hiddenAtMillis` INTEGER NOT NULL, PRIMARY KEY(`volumeName`, `relativePath`))""")
    }
}
