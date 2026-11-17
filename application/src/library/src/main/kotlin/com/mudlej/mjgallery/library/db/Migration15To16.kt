package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TRIGGER IF EXISTS `media_item_hidden_album_insert`")
        db.execSQL("DROP TRIGGER IF EXISTS `media_item_hidden_album_update`")
        val albums = db.query("SELECT volumeName, relativePath FROM hidden_album").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) }
        }
        albums.forEach { (volume, path) -> releaseAlbumItems(db, volume, path) }
    }
}

private fun releaseAlbumItems(db: SupportSQLiteDatabase, volume: String, path: String) {
    db.execSQL("""
        DELETE FROM hidden_item WHERE volumeName = ? AND (
            EXISTS (SELECT 1 FROM media_item AS m WHERE m.volumeName = hidden_item.volumeName AND m.kind = hidden_item.kind
                AND m.mediaStoreId = hidden_item.mediaStoreId AND m.relativePath = ?)
            OR EXISTS (SELECT 1 FROM trash_item AS t WHERE t.volumeName = hidden_item.volumeName AND t.kind = hidden_item.kind
                AND t.mediaStoreId = hidden_item.mediaStoreId AND t.relativePath = ?))
    """, arrayOf(volume, path, path))
    val album = arrayOf<Any?>(volume, path)
    val folders = folderChain(path)
    folders.forEach { folder ->
        db.execSQL("""
            INSERT OR IGNORE INTO folder_membership (folderVolumeName, folderRelativePath, kind, mediaStoreId,
                timelineSortInstant, dateAddedSortValue, mediaStoreIdSortValue, direct)
            SELECT m.volumeName, ?, m.kind, m.mediaStoreId, m.timelineSortInstant, m.dateAddedSortValue,
                m.mediaStoreIdSortValue, ? $ALBUM_ACTIVE
        """, arrayOf(folder.path, if (folder.path == path) 1 else 0, *album))
        db.execSQL("INSERT OR IGNORE INTO folder_node VALUES (?, ?, ?, ?, 0, 0)", arrayOf(volume, folder.path, folder.parent, folder.name))
        db.execSQL("""
            INSERT INTO folder_sort_key (volumeName, relativePath, parentPath, englishKey, arabicKey, keysReady, keyVersion)
            SELECT ?, ?, ?, CAST(? AS BLOB), CAST(? AS BLOB), 0, ''
            WHERE NOT EXISTS (SELECT 1 FROM folder_sort_key WHERE volumeName = ? AND relativePath = ?)
        """, arrayOf(volume, folder.path, folder.parent, folder.name, folder.name, volume, folder.path))
        db.execSQL("""
            UPDATE folder_node SET
                itemCount = (SELECT COUNT(*) FROM folder_membership AS f
                    WHERE f.folderVolumeName = folder_node.volumeName AND f.folderRelativePath = folder_node.relativePath),
                directItemCount = (SELECT COUNT(*) FROM folder_membership AS f WHERE f.folderVolumeName = folder_node.volumeName
                    AND f.folderRelativePath = folder_node.relativePath AND f.direct = 1)
            WHERE volumeName = ? AND relativePath = ?
        """, arrayOf(volume, folder.path))
    }
    db.execSQL("DELETE FROM folder_sort_key WHERE (volumeName, relativePath) IN (SELECT volumeName, relativePath FROM folder_node WHERE itemCount <= 0)")
    db.execSQL("DELETE FROM folder_node WHERE itemCount <= 0")
    db.execSQL("DELETE FROM album_aggregate WHERE volumeName = ? AND relativePath = ?", album)
    db.execSQL("""
        INSERT INTO album_aggregate (volumeName, relativePath, itemCount, pinRank, coverTimelineSortInstant,
            coverDateAddedSortValue, coverKind, coverMediaStoreId, coverMediaStoreIdSortValue)
        SELECT m.volumeName, m.relativePath, (SELECT COUNT(*) $ALBUM_ACTIVE),
            CASE WHEN lower(rtrim(m.relativePath, '/')) = 'camera' OR lower(rtrim(m.relativePath, '/')) LIKE '%/camera' THEN 0
                 WHEN lower(rtrim(m.relativePath, '/')) = 'screenshots' OR lower(rtrim(m.relativePath, '/')) LIKE '%/screenshots' THEN 1
                 ELSE 2 END,
            m.timelineSortInstant, m.dateAddedSortValue, m.kind, m.mediaStoreId, m.mediaStoreIdSortValue
        $ALBUM_ACTIVE ORDER BY m.timelineSortInstant, m.dateAddedSortValue, m.kind, m.mediaStoreIdSortValue LIMIT 1
    """, arrayOf(*album, *album))
}

private data class FolderStep(val path: String, val parent: String?, val name: String)

private fun folderChain(path: String): List<FolderStep> = buildList {
    add(FolderStep("", null, "/"))
    var current = ""
    var remainder = path
    while (remainder.isNotEmpty()) {
        val slash = remainder.indexOf('/')
        val part = if (slash < 0) remainder else remainder.substring(0, slash + 1)
        remainder = if (slash < 0) "" else remainder.substring(slash + 1)
        val parent = current
        current += part
        add(FolderStep(current, parent, part.trimEnd('/').ifEmpty { "/" }))
    }
}

private const val ALBUM_ACTIVE = """
    FROM media_item AS m JOIN access_state AS a ON a.singletonId = 1 AND a.accessEpoch = m.accessEpoch
    WHERE m.volumeName = ? AND m.relativePath = ?
      AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
""" + NOT_HIDDEN
