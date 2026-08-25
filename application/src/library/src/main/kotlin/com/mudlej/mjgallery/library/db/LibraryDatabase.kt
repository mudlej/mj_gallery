package com.mudlej.mjgallery.library.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AccessStateEntity::class,
        VolumeCheckpointEntity::class,
        MediaItemEntity::class,
        ReconcileStagingEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(LibraryTypeConverters::class)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
}

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `volume_checkpoint` (
                `volumeName` TEXT NOT NULL,
                `opaqueVersion` TEXT NOT NULL,
                `durableGeneration` INTEGER NOT NULL,
                `mounted` INTEGER NOT NULL,
                `reconcileState` TEXT NOT NULL,
                `committedAccessEpoch` INTEGER NOT NULL,
                PRIMARY KEY(`volumeName`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `volume_checkpoint` (
                `volumeName`, `opaqueVersion`, `durableGeneration`, `mounted`,
                `reconcileState`, `committedAccessEpoch`
            )
            SELECT `volumeName`, `opaqueVersion`, `observedGeneration`, `mounted`,
                CASE WHEN `mounted` = 1 THEN 'READY' ELSE 'UNAVAILABLE' END,
                `committedAccessEpoch`
            FROM `volume_state`
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE `volume_state`")
        db.execSQL(
            "ALTER TABLE `reconcile_staging` ADD COLUMN `isPending` INTEGER NOT NULL DEFAULT 0",
        )
        db.execSQL(
            "ALTER TABLE `reconcile_staging` ADD COLUMN `isTrashed` INTEGER NOT NULL DEFAULT 0",
        )
    }
}
