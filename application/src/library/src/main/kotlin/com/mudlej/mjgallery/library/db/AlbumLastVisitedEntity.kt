package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mudlej.mjgallery.domain.media.MediaKind

@Entity(tableName = "album_last_visited", primaryKeys = ["volumeName", "relativePath"])
data class AlbumLastVisitedEntity(
    val volumeName: String,
    val relativePath: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val size: Long,
    val nameSortKey: String,
    val visitedAtMillis: Long,
)

@Dao
interface AlbumLastVisitedDao {
    @Upsert
    suspend fun upsert(visit: AlbumLastVisitedEntity)

    @Query("SELECT * FROM album_last_visited WHERE volumeName = :volumeName AND relativePath = :relativePath")
    suspend fun find(volumeName: String, relativePath: String): AlbumLastVisitedEntity?

    @Query(
        """DELETE FROM album_last_visited WHERE volumeName = :volumeName AND relativePath = :relativePath
            AND kind = :kind AND mediaStoreId = :mediaStoreId""",
    )
    suspend fun forget(volumeName: String, relativePath: String, kind: MediaKind, mediaStoreId: Long)

    @Query(
        """DELETE FROM album_last_visited WHERE rowid NOT IN
            (SELECT rowid FROM album_last_visited ORDER BY visitedAtMillis DESC, rowid DESC LIMIT :keep)""",
    )
    suspend fun prune(keep: Int)
}

val MIGRATION_23_24 = object : Migration(23, 24) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS `album_last_visited` (`volumeName` TEXT NOT NULL,
            `relativePath` TEXT NOT NULL, `kind` TEXT NOT NULL, `mediaStoreId` INTEGER NOT NULL,
            `timelineInstant` INTEGER NOT NULL, `dateAdded` INTEGER NOT NULL, `size` INTEGER NOT NULL,
            `nameSortKey` TEXT NOT NULL, `visitedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`volumeName`, `relativePath`))""")
    }
}
