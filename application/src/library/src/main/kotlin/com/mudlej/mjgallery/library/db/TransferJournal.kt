package com.mudlej.mjgallery.library.db

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "transfer_operation")
data class TransferOperationEntity(
    @PrimaryKey val slot: Int = 1,
    val id: String,
    val kind: String,
    val phase: String,
    val destinationVolume: String? = null,
    val destinationPath: String? = null,
    val browseVolume: String? = null,
    val browsePath: String? = null,
    val cancelRequested: Boolean = false,
    val openPicker: Boolean = true,
    val needsReview: Boolean = false,
    val consentOrdinal: Int? = null,
    val consentKind: String? = null,
    val consentToken: String? = null,
    val consentOrdinals: String? = null,
)

@Entity(tableName = "transfer_item", primaryKeys = ["operationId", "ordinal"])
data class TransferItemEntity(
    val operationId: String,
    val ordinal: Int,
    val sourceVolume: String,
    val kind: String,
    val sourceId: Long,
    val sourceVersion: String,
    val sourceGeneration: Long,
    val sourceGenerationAdded: Long?,
    val sourceSize: Long,
    val sourceDateAdded: Long,
    val sourcePath: String,
    val sourceName: String,
    val mimeType: String,
    val captureTime: Long?,
    val writeGranted: Boolean = false,
    val phase: String = "READY",
    val failure: String? = null,
    val outputUri: String? = null,
    val outputVersion: String? = null,
    val outputId: Long? = null,
    val outputName: String? = null,
    val outputGeneration: Long? = null,
    val digest: String? = null,
    val bytes: Long = 0,
)

@Dao
interface TransferJournalDao {
    @Query("SELECT * FROM transfer_operation WHERE slot = 1") suspend fun operation(): TransferOperationEntity?
    @Query("SELECT * FROM transfer_operation WHERE slot = 1") fun observeOperation(): Flow<TransferOperationEntity?>
    @Query("SELECT * FROM transfer_item WHERE operationId = :id ORDER BY ordinal") suspend fun items(id: String): List<TransferItemEntity>
    @Upsert suspend fun put(operation: TransferOperationEntity)
    @Upsert suspend fun put(item: TransferItemEntity)
    @Insert suspend fun insert(items: List<TransferItemEntity>)
    @Query("DELETE FROM transfer_operation WHERE id = :id") suspend fun deleteOperation(id: String)
    @Query("DELETE FROM transfer_item WHERE operationId = :id") suspend fun deleteItems(id: String)
    @Query("DELETE FROM mutation_key_claim WHERE operationId = :id") suspend fun releaseClaims(id: String)
}

val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS transfer_operation (
            slot INTEGER NOT NULL PRIMARY KEY, id TEXT NOT NULL, kind TEXT NOT NULL, phase TEXT NOT NULL,
            destinationVolume TEXT, destinationPath TEXT, browseVolume TEXT, browsePath TEXT,
            cancelRequested INTEGER NOT NULL, openPicker INTEGER NOT NULL, needsReview INTEGER NOT NULL,
            consentOrdinal INTEGER, consentKind TEXT, consentToken TEXT, consentOrdinals TEXT)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS transfer_item (
            operationId TEXT NOT NULL, ordinal INTEGER NOT NULL, sourceVolume TEXT NOT NULL,
            kind TEXT NOT NULL, sourceId INTEGER NOT NULL, sourceVersion TEXT NOT NULL,
            sourceGeneration INTEGER NOT NULL, sourceGenerationAdded INTEGER, sourceSize INTEGER NOT NULL,
            sourceDateAdded INTEGER NOT NULL, sourcePath TEXT NOT NULL, sourceName TEXT NOT NULL,
            mimeType TEXT NOT NULL, captureTime INTEGER, writeGranted INTEGER NOT NULL, phase TEXT NOT NULL, failure TEXT,
            outputUri TEXT, outputVersion TEXT, outputId INTEGER, outputName TEXT, outputGeneration INTEGER,
            digest TEXT, bytes INTEGER NOT NULL, PRIMARY KEY(operationId, ordinal))""")
    }
}
