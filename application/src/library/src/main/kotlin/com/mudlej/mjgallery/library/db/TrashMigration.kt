package com.mudlej.mjgallery.library.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS trash_item (
                volumeName TEXT NOT NULL, kind TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
                relativePath TEXT, displayName TEXT NOT NULL, mimeType TEXT NOT NULL,
                width INTEGER NOT NULL, height INTEGER NOT NULL, durationMillis INTEGER NOT NULL,
                timelineInstant INTEGER NOT NULL, dateAdded INTEGER NOT NULL, generationModified INTEGER NOT NULL,
                size INTEGER NOT NULL, accessEpoch INTEGER NOT NULL, generationAdded INTEGER,
                expiresAtSeconds INTEGER, trashedAtMillis INTEGER, displayNameSearch TEXT NOT NULL,
                displayNameTurkic TEXT NOT NULL, dateUnknown INTEGER NOT NULL, PRIMARY KEY(volumeName,kind,mediaStoreId)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS index_trash_newest ON trash_item(accessEpoch,dateUnknown,trashedAtMillis DESC,volumeName,kind,mediaStoreId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_trash_oldest ON trash_item(accessEpoch,dateUnknown,trashedAtMillis,volumeName,kind,mediaStoreId)")
        db.execSQL("CREATE TABLE IF NOT EXISTS trash_state (singletonId INTEGER NOT NULL PRIMARY KEY, initialized INTEGER NOT NULL, revision INTEGER NOT NULL)")
        db.execSQL("INSERT INTO trash_state(singletonId,initialized,revision) VALUES(1,0,0)")
        db.execSQL("ALTER TABLE reconcile_staging ADD COLUMN generationAdded INTEGER")
        db.execSQL("ALTER TABLE reconcile_staging ADD COLUMN expiresAtSeconds INTEGER")
        db.execSQL("ALTER TABLE reconcile_staging ADD COLUMN trashedAtMillis INTEGER")
        db.execSQL("ALTER TABLE reconcile_staging ADD COLUMN displayNameSearch TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE reconcile_staging ADD COLUMN displayNameTurkic TEXT NOT NULL DEFAULT ''")
        installMutationSchema(db)
    }
}
