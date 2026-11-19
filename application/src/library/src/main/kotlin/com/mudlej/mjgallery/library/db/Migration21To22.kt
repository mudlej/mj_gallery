package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mudlej.mjgallery.domain.media.searchFold

internal const val MEDIA_SEARCH_INDEX = "index_media_item_search"

internal const val MEDIA_SEARCH_INDEX_SQL = "CREATE INDEX IF NOT EXISTS `$MEDIA_SEARCH_INDEX` ON `media_item` (`accessEpoch`, " +
    "`timelineSortInstant`, `dateAddedSortValue`, `volumeName`, `kind`, `mediaStoreIdSortValue`, `displayNameSearch`, `relativePath`)"

private const val TIMELINE_SEEK_INDEX_SQL = "CREATE INDEX IF NOT EXISTS `index_media_item_active_timeline_seek` ON `media_item` " +
    "(`accessEpoch`, `timelineSortInstant`, `dateAddedSortValue`, `volumeName`, `kind`, `mediaStoreIdSortValue`)"

val MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(db: SupportSQLiteDatabase) {
        COLLECTION_TRIGGER_NAMES.forEach { db.execSQL("DROP TRIGGER IF EXISTS `$it`") }
        db.addColumn("media_item", "displayNameSearch", "TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE media_item SET displayNameSearch = lower(displayName) WHERE length(displayName) = length(CAST(displayName AS BLOB))")
        db.foldNames("media_item", "length(displayName) != length(CAST(displayName AS BLOB))")
        db.execSQL(MEDIA_SEARCH_INDEX_SQL)
        db.execSQL("DROP INDEX IF EXISTS `index_media_item_active_timeline_seek`")
        db.execSQL(TIMELINE_SEEK_INDEX_SQL)
        db.execSQL("UPDATE trash_item SET displayNameTurkic = ''")
        db.foldNames("trash_item", "1")
        db.execSQL("DELETE FROM reconcile_staging")
    }
}

private fun SupportSQLiteDatabase.foldNames(table: String, where: String) {
    compileStatement("UPDATE `$table` SET displayNameSearch = ? WHERE rowid = ?").use { update ->
        var after = Long.MIN_VALUE
        do {
            val rows = query("SELECT rowid, displayName FROM `$table` WHERE rowid > ? AND $where ORDER BY rowid LIMIT $FOLD_BATCH",
                arrayOf(after)).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) } }
            for ((rowId, name) in rows) {
                update.bindString(1, searchFold(name))
                update.bindLong(2, rowId)
                update.executeUpdateDelete()
            }
            rows.lastOrNull()?.let { after = it.first }
        } while (rows.size == FOLD_BATCH)
    }
}

private const val FOLD_BATCH = 1_000
