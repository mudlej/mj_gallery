package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_19_20 = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.addColumn("media_item", "dateTakenMillis", "INTEGER")
        db.addColumn("trash_item", "dateTakenMillis", "INTEGER")
        db.addColumn("reconcile_staging", "dateTakenMillis", "INTEGER")
        db.addColumn("reconcile_staging", "fileDated", "INTEGER NOT NULL DEFAULT 0")
        db.addColumn("date_rule_state", "passGeneration", "INTEGER")
        db.addColumn("date_rule_state", "passEpoch", "INTEGER")
        db.addColumn("date_rule_state", "passVersion", "TEXT")
        db.addColumn("date_rule_state", "passImages", "TEXT")
    }
}

internal fun SupportSQLiteDatabase.addColumn(table: String, column: String, type: String) {
    val present = query("PRAGMA table_info(`$table`)").use { cursor ->
        generateSequence { if (cursor.moveToNext()) cursor.getString(1) else null }.any { it == column }
    }
    if (!present) execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $type")
}
