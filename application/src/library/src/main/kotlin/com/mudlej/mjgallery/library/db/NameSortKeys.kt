package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mudlej.mjgallery.domain.media.MediaKind

val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE media_item ADD COLUMN nameSortKey TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE reconcile_staging ADD COLUMN nameSortKey TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE collection_projection_control ADD COLUMN mediaNameKeyVersion TEXT NOT NULL DEFAULT ''")
        SORT_INDEXES.forEach(db::execSQL)
    }
}

val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) = db.execSQL(TIMELINE_ADDED_INDEX)
}

internal const val TIMELINE_ADDED_INDEX = "CREATE INDEX IF NOT EXISTS `index_media_item_timeline_added` ON `media_item` " +
    "(`accessEpoch`, `dateAddedSortValue`, `timelineSortInstant`, `volumeName`, `kind`, `mediaStoreIdSortValue`)"

internal val SORT_INDEXES = listOf(
    "CREATE INDEX IF NOT EXISTS `index_media_item_album_added` ON `media_item` (`accessEpoch`, `volumeName`, " +
        "`relativePath`, `dateAddedSortValue`, `timelineSortInstant`, `kind`, `mediaStoreIdSortValue`)",
    "CREATE INDEX IF NOT EXISTS `index_media_item_album_name` ON `media_item` (`accessEpoch`, `volumeName`, " +
        "`relativePath`, `nameSortKey`, `kind`, `mediaStoreIdSortValue`)",
    "CREATE INDEX IF NOT EXISTS `index_media_item_album_size` ON `media_item` (`accessEpoch`, `volumeName`, " +
        "`relativePath`, `size`, `kind`, `mediaStoreIdSortValue`)",
)

data class NameSortKeyRow(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val displayName: String,
    val nameSortKey: String,
)

@Dao
interface NameSortKeyDao {
    @Query("SELECT mediaNameKeyVersion FROM collection_projection_control WHERE singletonId = 1")
    suspend fun version(): String?

    @Query("UPDATE collection_projection_control SET mediaNameKeyVersion = :version WHERE singletonId = 1")
    suspend fun writeVersion(version: String)

    @Query("""
        SELECT volumeName, kind, mediaStoreId, displayName, nameSortKey FROM media_item
        ORDER BY volumeName, kind, mediaStoreId LIMIT :limit
    """)
    suspend fun first(limit: Int): List<NameSortKeyRow>

    @Query("""
        SELECT volumeName, kind, mediaStoreId, displayName, nameSortKey FROM media_item
        WHERE (volumeName, kind, mediaStoreId) > (:volumeName, :kind, :mediaStoreId)
        ORDER BY volumeName, kind, mediaStoreId LIMIT :limit
    """)
    suspend fun after(volumeName: String, kind: MediaKind, mediaStoreId: Long, limit: Int): List<NameSortKeyRow>

    @Query("""
        UPDATE media_item SET nameSortKey = :key
        WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId = :mediaStoreId
          AND displayName = :displayName AND nameSortKey != :key
    """)
    suspend fun write(volumeName: String, kind: MediaKind, mediaStoreId: Long, displayName: String, key: String): Int
}
