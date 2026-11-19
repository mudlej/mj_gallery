package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `memory_source_state` (`singletonId` INTEGER NOT NULL, PRIMARY KEY(`singletonId`))")
        db.execSQL("""CREATE TABLE IF NOT EXISTS `memory_source_album` (`volumeName` TEXT NOT NULL, `relativePath` TEXT NOT NULL,
            PRIMARY KEY(`volumeName`, `relativePath`))""")
    }
}
