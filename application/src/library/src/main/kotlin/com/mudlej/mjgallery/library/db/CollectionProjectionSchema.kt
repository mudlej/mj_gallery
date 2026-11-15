package com.mudlej.mjgallery.library.db

import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

internal val COLLECTION_PROJECTION_CALLBACK = object : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) = installCollectionProjectionSchema(db)
    override fun onOpen(db: SupportSQLiteDatabase) = installCollectionProjectionSchema(db)
}

internal fun installCollectionProjectionSchema(db: SupportSQLiteDatabase) {
    COLLECTION_TABLES.forEach(db::execSQL)
    COLLECTION_INDICES.forEach(db::execSQL)
    db.execSQL("INSERT OR IGNORE INTO `collection_projection_control` (`singletonId`, `triggersEnabled`, `cachedRebuildAllowed`, `sortKeyVersion`) VALUES (1, 1, 1, '')")
    COLLECTION_TRIGGERS.forEach(db::execSQL)
}

private val COLLECTION_TABLES = listOf(
    """
    CREATE TABLE IF NOT EXISTS `collection_projection_control` (
        `singletonId` INTEGER NOT NULL, `triggersEnabled` INTEGER NOT NULL,
        `cachedRebuildAllowed` INTEGER NOT NULL DEFAULT 1,
        `sortKeyVersion` TEXT NOT NULL DEFAULT '',
        PRIMARY KEY(`singletonId`)
    )
    """.trimIndent(),
    """
    CREATE TABLE IF NOT EXISTS `album_aggregate` (
        `volumeName` TEXT NOT NULL, `relativePath` TEXT NOT NULL, `itemCount` INTEGER NOT NULL,
        `pinRank` INTEGER NOT NULL, `coverTimelineSortInstant` INTEGER NOT NULL,
        `coverDateAddedSortValue` INTEGER NOT NULL, `coverKind` TEXT NOT NULL,
        `coverMediaStoreId` INTEGER NOT NULL, `coverMediaStoreIdSortValue` INTEGER NOT NULL,
        PRIMARY KEY(`volumeName`, `relativePath`)
    )
    """.trimIndent(),
    """
    CREATE TABLE IF NOT EXISTS `folder_node` (
        `volumeName` TEXT NOT NULL, `relativePath` TEXT NOT NULL, `parentPath` TEXT,
        `displayName` TEXT NOT NULL, `itemCount` INTEGER NOT NULL,
        `directItemCount` INTEGER NOT NULL, PRIMARY KEY(`volumeName`, `relativePath`)
    )
    """.trimIndent(),
    """
    CREATE TABLE IF NOT EXISTS `folder_membership` (
        `folderVolumeName` TEXT NOT NULL, `folderRelativePath` TEXT NOT NULL,
        `kind` TEXT NOT NULL, `mediaStoreId` INTEGER NOT NULL,
        `timelineSortInstant` INTEGER NOT NULL, `dateAddedSortValue` INTEGER NOT NULL,
        `mediaStoreIdSortValue` INTEGER NOT NULL, `direct` INTEGER NOT NULL,
        PRIMARY KEY(`folderVolumeName`, `folderRelativePath`, `kind`, `mediaStoreId`)
    )
    """.trimIndent(),
    """
    CREATE TABLE IF NOT EXISTS `folder_sort_key` (
        `volumeName` TEXT NOT NULL, `relativePath` TEXT NOT NULL, `parentPath` TEXT,
        `englishKey` BLOB NOT NULL, `arabicKey` BLOB NOT NULL, `keysReady` INTEGER NOT NULL,
        `keyVersion` TEXT NOT NULL,
        PRIMARY KEY(`volumeName`, `relativePath`)
    )
    """.trimIndent(),
)

private val COLLECTION_INDICES = listOf(
    "CREATE INDEX IF NOT EXISTS `index_album_aggregate_catalog_order` ON `album_aggregate` (`pinRank`, `coverTimelineSortInstant`, `volumeName`, `relativePath`)",
    "CREATE INDEX IF NOT EXISTS `index_folder_node_parent` ON `folder_node` (`volumeName`, `parentPath`)",
    "CREATE INDEX IF NOT EXISTS `index_folder_membership_cover_order` ON `folder_membership` (`folderVolumeName`, `folderRelativePath`, `timelineSortInstant`, `dateAddedSortValue`, `kind`, `mediaStoreIdSortValue`)",
    "CREATE INDEX IF NOT EXISTS `index_folder_membership_media` ON `folder_membership` (`folderVolumeName`, `kind`, `mediaStoreId`)",
    "CREATE INDEX IF NOT EXISTS `index_folder_sort_key_en` ON `folder_sort_key` (`volumeName`, `parentPath`, `englishKey`, `relativePath`)",
    "CREATE INDEX IF NOT EXISTS `index_folder_sort_key_ar` ON `folder_sort_key` (`volumeName`, `parentPath`, `arabicKey`, `relativePath`)",
)

private val COLLECTION_TRIGGERS = listOf(
    mediaInsertTrigger(),
    mediaDeleteTrigger(),
    mediaUpdateTrigger(),
    folderNodeDeleteTrigger(),
    folderSortKeyInsertTrigger(),
)

private fun folderSortKeyInsertTrigger() = """
    CREATE TRIGGER IF NOT EXISTS `folder_sort_key_collection_insert`
    AFTER INSERT ON `folder_sort_key`
    BEGIN
        UPDATE collection_projection_control SET sortKeyVersion = '' WHERE singletonId = 1;
    END
""".trimIndent()

private fun folderNodeDeleteTrigger() = """
    CREATE TRIGGER IF NOT EXISTS `folder_node_collection_delete`
    AFTER DELETE ON `folder_node`
    BEGIN
        DELETE FROM folder_membership
        WHERE folderVolumeName = OLD.volumeName AND folderRelativePath = OLD.relativePath;
        DELETE FROM folder_sort_key
        WHERE volumeName = OLD.volumeName AND relativePath = OLD.relativePath;
    END
""".trimIndent()

private fun mediaInsertTrigger() = """
    CREATE TRIGGER IF NOT EXISTS `media_item_collection_insert`
    AFTER INSERT ON `media_item`
    WHEN (SELECT triggersEnabled FROM collection_projection_control WHERE singletonId = 1) = 1
    BEGIN
        ${albumInsert("NEW")}
        ${folderInsert("NEW")}
    END
""".trimIndent()

private fun mediaDeleteTrigger() = """
    CREATE TRIGGER IF NOT EXISTS `media_item_collection_delete`
    AFTER DELETE ON `media_item`
    WHEN (SELECT triggersEnabled FROM collection_projection_control WHERE singletonId = 1) = 1
    BEGIN
        ${albumRemove("OLD")}
        ${folderRemove("OLD")}
    END
""".trimIndent()

private fun mediaUpdateTrigger() = """
    CREATE TRIGGER IF NOT EXISTS `media_item_collection_update`
    AFTER UPDATE ON `media_item`
    WHEN (SELECT triggersEnabled FROM collection_projection_control WHERE singletonId = 1) = 1
    BEGIN
        ${albumRemove("OLD")}
        ${folderRemove("OLD")}
        ${albumInsert("NEW")}
        ${folderInsert("NEW")}
    END
""".trimIndent()

private fun albumInsert(row: String) = """
    INSERT INTO `album_aggregate` (
        volumeName, relativePath, itemCount, pinRank, coverTimelineSortInstant,
        coverDateAddedSortValue, coverKind, coverMediaStoreId, coverMediaStoreIdSortValue
    )
    SELECT $row.volumeName, $row.relativePath, 1,
        CASE
          WHEN lower(rtrim($row.relativePath, '/')) = 'camera'
            OR lower(rtrim($row.relativePath, '/')) LIKE '%/camera' THEN 0
          WHEN lower(rtrim($row.relativePath, '/')) = 'screenshots'
            OR lower(rtrim($row.relativePath, '/')) LIKE '%/screenshots' THEN 1
          ELSE 2
        END,
        $row.timelineSortInstant, $row.dateAddedSortValue, $row.kind,
        $row.mediaStoreId, $row.mediaStoreIdSortValue
    WHERE $row.relativePath IS NOT NULL AND ${activeRow(row)}
    ON CONFLICT(volumeName, relativePath) DO UPDATE SET
        itemCount = itemCount + 1,
        coverTimelineSortInstant = CASE WHEN
            ($row.timelineSortInstant, $row.dateAddedSortValue, $row.kind, $row.mediaStoreIdSortValue) <
            (coverTimelineSortInstant, coverDateAddedSortValue, coverKind, coverMediaStoreIdSortValue)
            THEN $row.timelineSortInstant ELSE coverTimelineSortInstant END,
        coverDateAddedSortValue = CASE WHEN
            ($row.timelineSortInstant, $row.dateAddedSortValue, $row.kind, $row.mediaStoreIdSortValue) <
            (coverTimelineSortInstant, coverDateAddedSortValue, coverKind, coverMediaStoreIdSortValue)
            THEN $row.dateAddedSortValue ELSE coverDateAddedSortValue END,
        coverKind = CASE WHEN
            ($row.timelineSortInstant, $row.dateAddedSortValue, $row.kind, $row.mediaStoreIdSortValue) <
            (coverTimelineSortInstant, coverDateAddedSortValue, coverKind, coverMediaStoreIdSortValue)
            THEN $row.kind ELSE coverKind END,
        coverMediaStoreId = CASE WHEN
            ($row.timelineSortInstant, $row.dateAddedSortValue, $row.kind, $row.mediaStoreIdSortValue) <
            (coverTimelineSortInstant, coverDateAddedSortValue, coverKind, coverMediaStoreIdSortValue)
            THEN $row.mediaStoreId ELSE coverMediaStoreId END,
        coverMediaStoreIdSortValue = CASE WHEN
            ($row.timelineSortInstant, $row.dateAddedSortValue, $row.kind, $row.mediaStoreIdSortValue) <
            (coverTimelineSortInstant, coverDateAddedSortValue, coverKind, coverMediaStoreIdSortValue)
            THEN $row.mediaStoreIdSortValue ELSE coverMediaStoreIdSortValue END;
""".trimIndent()

private fun albumRemove(row: String) = """
    UPDATE `album_aggregate` SET itemCount = itemCount - 1
    WHERE $row.relativePath IS NOT NULL AND volumeName = $row.volumeName
      AND relativePath = $row.relativePath AND EXISTS (
          SELECT 1 FROM folder_membership AS membership
          WHERE membership.folderVolumeName = $row.volumeName
            AND membership.folderRelativePath = COALESCE($row.relativePath, '')
            AND membership.kind = $row.kind AND membership.mediaStoreId = $row.mediaStoreId
            AND membership.direct = 1
      );
    DELETE FROM `album_aggregate` WHERE itemCount <= 0;
    UPDATE `album_aggregate`
    SET (coverTimelineSortInstant, coverDateAddedSortValue, coverKind,
         coverMediaStoreId, coverMediaStoreIdSortValue) = (
        SELECT timelineSortInstant, dateAddedSortValue, kind, mediaStoreId, mediaStoreIdSortValue
        FROM folder_membership
        WHERE folderVolumeName = $row.volumeName
          AND folderRelativePath = COALESCE($row.relativePath, '') AND direct = 1
          AND NOT (kind = $row.kind AND mediaStoreId = $row.mediaStoreId)
        ORDER BY timelineSortInstant, dateAddedSortValue, kind, mediaStoreIdSortValue
        LIMIT 1
    )
    WHERE $row.relativePath IS NOT NULL AND volumeName = $row.volumeName
      AND relativePath = $row.relativePath AND coverKind = $row.kind
      AND coverMediaStoreId = $row.mediaStoreId;
""".trimIndent()

private fun folderInsert(row: String) = """
    INSERT INTO `folder_node` (
        volumeName, relativePath, parentPath, displayName, itemCount, directItemCount
    )
    SELECT $row.volumeName, path, parentPath, displayName, 1, direct
    FROM (${folderRows(row)}) WHERE ${activeRow(row)}
    ON CONFLICT(volumeName, relativePath) DO UPDATE SET
        itemCount = itemCount + 1, directItemCount = directItemCount + excluded.directItemCount;

    INSERT INTO `folder_sort_key` (
        volumeName, relativePath, parentPath, englishKey, arabicKey, keysReady, keyVersion
    )
    SELECT $row.volumeName, folder.path, folder.parentPath, CAST(folder.displayName AS BLOB),
           CAST(folder.displayName AS BLOB), 0, ''
    FROM (${folderRows(row)}) AS folder
    WHERE ${activeRow(row)} AND NOT EXISTS (
        SELECT 1 FROM folder_sort_key AS existing
        WHERE existing.volumeName = $row.volumeName
          AND existing.relativePath = folder.path
    );

    INSERT INTO `folder_membership` (
        folderVolumeName, folderRelativePath, kind, mediaStoreId,
        timelineSortInstant, dateAddedSortValue, mediaStoreIdSortValue, direct
    )
    SELECT $row.volumeName, path, $row.kind, $row.mediaStoreId,
           $row.timelineSortInstant, $row.dateAddedSortValue, $row.mediaStoreIdSortValue, direct
    FROM (${folderRows(row)}) WHERE ${activeRow(row)};
""".trimIndent()

private fun folderRemove(row: String) = """
    UPDATE `folder_node`
    SET itemCount = itemCount - 1,
        directItemCount = directItemCount - COALESCE((
            SELECT direct FROM folder_membership AS membership
            WHERE membership.folderVolumeName = $row.volumeName
              AND membership.folderRelativePath = folder_node.relativePath
              AND membership.kind = $row.kind AND membership.mediaStoreId = $row.mediaStoreId
        ), 0)
    WHERE volumeName = $row.volumeName AND relativePath IN (
        SELECT folderRelativePath FROM folder_membership INDEXED BY index_folder_membership_media
        WHERE folderVolumeName = $row.volumeName AND kind = $row.kind
          AND mediaStoreId = $row.mediaStoreId
    );
    DELETE FROM `folder_membership`
    WHERE folderVolumeName = $row.volumeName AND kind = $row.kind
      AND mediaStoreId = $row.mediaStoreId;
    DELETE FROM `folder_sort_key` WHERE (volumeName, relativePath) IN (
        SELECT volumeName, relativePath FROM folder_node WHERE itemCount <= 0
    );
    DELETE FROM `folder_node` WHERE itemCount <= 0;
""".trimIndent()

private fun folderRows(row: String) = """
    WITH RECURSIVE folders(path, parentPath, displayName, remainder, direct) AS (
        SELECT '', NULL, '/', COALESCE($row.relativePath, ''),
               CASE WHEN COALESCE($row.relativePath, '') = '' THEN 1 ELSE 0 END
        UNION ALL
        SELECT path || CASE WHEN instr(remainder, '/') = 0 THEN remainder
                            ELSE substr(remainder, 1, instr(remainder, '/')) END,
               path,
               CASE WHEN rtrim(CASE WHEN instr(remainder, '/') = 0 THEN remainder
                                    ELSE substr(remainder, 1, instr(remainder, '/')) END, '/') = ''
                    THEN '/'
                    ELSE rtrim(CASE WHEN instr(remainder, '/') = 0 THEN remainder
                                    ELSE substr(remainder, 1, instr(remainder, '/')) END, '/') END,
               CASE WHEN instr(remainder, '/') = 0 THEN ''
                    ELSE substr(remainder, instr(remainder, '/') + 1) END,
               CASE WHEN path || CASE WHEN instr(remainder, '/') = 0 THEN remainder
                                      ELSE substr(remainder, 1, instr(remainder, '/')) END =
                              COALESCE($row.relativePath, '') THEN 1 ELSE 0 END
        FROM folders WHERE remainder != ''
    )
    SELECT path, parentPath, displayName, direct FROM folders
""".trimIndent()

private fun activeRow(row: String) = """
    EXISTS (
        SELECT 1 FROM access_state AS access
        WHERE access.singletonId = 1 AND access.accessEpoch = $row.accessEpoch
          AND (($row.kind = 'IMAGE' AND access.imageGrant != 'DENIED')
            OR ($row.kind = 'VIDEO' AND access.videoGrant != 'DENIED'))
    ) AND NOT EXISTS (
        SELECT 1 FROM hidden_item AS hidden
        WHERE hidden.volumeName = $row.volumeName AND hidden.kind = $row.kind
          AND hidden.mediaStoreId = $row.mediaStoreId AND hidden.dateAdded = $row.dateAdded
    )
""".trimIndent()
