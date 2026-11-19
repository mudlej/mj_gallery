package com.mudlej.mjgallery.library.db

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mudlej.mjgallery.domain.media.mediaNameSortKey

val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.addColumn("trash_item", "nameSortKey", "TEXT NOT NULL DEFAULT ''")
        val rows = db.query("SELECT volumeName, kind, mediaStoreId, displayName FROM trash_item").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(listOf(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getString(3)))
            }
        }
        for ((volume, kind, id, name) in rows) {
            db.update("trash_item", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply {
                put("nameSortKey", mediaNameSortKey(name as String))
            }, "volumeName = ? AND kind = ? AND mediaStoreId = ?", arrayOf(volume, kind, id))
        }
    }
}
