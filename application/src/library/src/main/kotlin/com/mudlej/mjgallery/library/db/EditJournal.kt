package com.mudlej.mjgallery.library.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "edit_commit")
data class EditCommitEntity(
    @PrimaryKey val operationId: String,
    val mode: String,
    val phase: String,
    val sourceVolume: String?,
    val kind: String,
    val sourceId: Long?,
    val sourceName: String,
    val sourceVersion: String?,
    val sourceGeneration: Long?,
    val sourceSize: Long?,
    val sourceDateTaken: Long?,
    val mimeType: String,
    val extension: String,
    val stagedPath: String,
    val stagedBytes: Long,
    val stagedSha256: String,
    val backupPath: String? = null,
    val backupSha256: String? = null,
    val outputUri: String? = null,
    val outputId: Long? = null,
    val failure: String? = null,
    val originalKept: Boolean = true,
    val acknowledged: Boolean = false,
    val createdAtMillis: Long,
    val observedGeneration: Long? = null,
    @ColumnInfo(defaultValue = "'KEEP'") val metadataPolicy: String = "KEEP",
    val targetVolume: String? = null,
    val targetPath: String? = null,
    val outputKind: String? = null,
)

@Dao
interface EditJournalDao {
    @Query("SELECT * FROM edit_commit WHERE operationId = :id") suspend fun get(id: String): EditCommitEntity?
    @Query("SELECT * FROM edit_commit WHERE operationId = :id") fun observe(id: String): Flow<EditCommitEntity?>
    @Query("SELECT * FROM edit_commit WHERE phase NOT IN ('DONE', 'FAILED') ORDER BY createdAtMillis")
    suspend fun active(): List<EditCommitEntity>
    @Query("SELECT * FROM edit_commit WHERE phase IN ('WRITING', 'VERIFYING', 'RESTORING', 'NEEDS_RESTORE') ORDER BY createdAtMillis")
    fun observeInterrupted(): Flow<List<EditCommitEntity>>
    @Upsert suspend fun put(row: EditCommitEntity)
    @Query("DELETE FROM edit_commit WHERE acknowledged = 1 AND phase IN ('DONE', 'FAILED') AND createdAtMillis < :before")
    suspend fun purge(before: Long)
    @Query("SELECT operationId FROM mutation_key_claim WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    suspend fun claimant(volume: String, kind: String, id: Long): String?
    @Insert suspend fun claim(row: MutationKeyClaimEntity)
    @Query("DELETE FROM mutation_key_claim WHERE operationId = :id") suspend fun release(id: String)
}

val MIGRATION_24_25 = object : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.addColumn("edit_commit", "metadataPolicy", "TEXT NOT NULL DEFAULT 'KEEP'")
        db.addColumn("edit_commit", "targetVolume", "TEXT")
        db.addColumn("edit_commit", "targetPath", "TEXT")
        db.execSQL("UPDATE edit_commit SET targetVolume = 'external_primary', targetPath = 'Pictures/MJ Gallery/' " +
            "WHERE mode = 'SAVE_COPY' AND targetVolume IS NULL")
    }
}

val MIGRATION_25_26 = object : Migration(25, 26) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS `edit_commit_new` (`operationId` TEXT NOT NULL, `mode` TEXT NOT NULL,
            `phase` TEXT NOT NULL, `sourceVolume` TEXT, `kind` TEXT NOT NULL, `sourceId` INTEGER, `sourceName` TEXT NOT NULL,
            `sourceVersion` TEXT, `sourceGeneration` INTEGER, `sourceSize` INTEGER, `sourceDateTaken` INTEGER, `mimeType` TEXT NOT NULL,
            `extension` TEXT NOT NULL, `stagedPath` TEXT NOT NULL, `stagedBytes` INTEGER NOT NULL, `stagedSha256` TEXT NOT NULL,
            `backupPath` TEXT, `backupSha256` TEXT, `outputUri` TEXT, `outputId` INTEGER, `failure` TEXT, `originalKept` INTEGER NOT NULL,
            `acknowledged` INTEGER NOT NULL, `createdAtMillis` INTEGER NOT NULL, `observedGeneration` INTEGER,
            `metadataPolicy` TEXT NOT NULL DEFAULT 'KEEP', `targetVolume` TEXT, `targetPath` TEXT, `outputKind` TEXT,
            PRIMARY KEY(`operationId`))""")
        val columns = "operationId, mode, phase, sourceVolume, kind, sourceId, sourceName, sourceVersion, sourceGeneration, sourceSize, " +
            "sourceDateTaken, mimeType, extension, stagedPath, stagedBytes, stagedSha256, backupPath, backupSha256, outputUri, outputId, " +
            "failure, originalKept, acknowledged, createdAtMillis, observedGeneration, metadataPolicy, targetVolume, targetPath"
        db.execSQL("INSERT INTO edit_commit_new ($columns) SELECT $columns FROM edit_commit")
        db.execSQL("DROP TABLE edit_commit")
        db.execSQL("ALTER TABLE edit_commit_new RENAME TO edit_commit")
    }
}
