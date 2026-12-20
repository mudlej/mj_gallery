package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "mutation_operation")
data class MutationOperationEntity(
    @PrimaryKey val id: String,
    val action: String,
    val createdAtMillis: Long,
    val phase: String,
    val acknowledged: Boolean,
)

@Entity(tableName = "mutation_item", primaryKeys = ["operationId", "ordinal"])
data class MutationItemEntity(
    val operationId: String,
    val ordinal: Int,
    val batchId: Int,
    val volumeName: String,
    val kind: String,
    val mediaStoreId: Long,
    val uri: String,
    val displayName: String,
    val expectedVersion: String,
    val expectedEpoch: Long,
    val imageGrant: String,
    val videoGrant: String,
    val expectedGeneration: Long,
    val expectedGenerationAdded: Long?,
    val expectedSize: Long,
    val expectedTrashed: Boolean,
    val expectedDateAdded: Long,
    val status: String,
    val reason: String,
    val relativePath: String?,
)

@Entity(tableName = "mutation_batch", primaryKeys = ["operationId", "batchId"])
data class MutationBatchEntity(
    val operationId: String,
    val batchId: Int,
    val phase: String,
    val launchToken: String?,
)

@Entity(tableName = "mutation_key_claim", primaryKeys = ["volumeName", "kind", "mediaStoreId"])
data class MutationKeyClaimEntity(
    val volumeName: String,
    val kind: String,
    val mediaStoreId: Long,
    val operationId: String,
)

@Dao
interface MutationJournalDao {
    @Insert suspend fun insertOperation(row: MutationOperationEntity)
    @Insert suspend fun insertItems(rows: List<MutationItemEntity>)
    @Insert suspend fun insertBatches(rows: List<MutationBatchEntity>)
    @Insert suspend fun insertClaims(rows: List<MutationKeyClaimEntity>)
    @Upsert suspend fun updateOperation(row: MutationOperationEntity)
    @Upsert suspend fun updateItem(row: MutationItemEntity)
    @Upsert suspend fun updateItems(rows: List<MutationItemEntity>)
    @Upsert suspend fun updateBatch(row: MutationBatchEntity)
    @Query("DELETE FROM mutation_item WHERE operationId = :id") suspend fun deleteItems(id: String)
    @Query("DELETE FROM mutation_batch WHERE operationId = :id") suspend fun deleteBatches(id: String)
    @Query("DELETE FROM mutation_operation WHERE id = :id") suspend fun deleteOperation(id: String)
    @Query("SELECT * FROM mutation_operation WHERE id = :id")
    suspend fun operation(id: String): MutationOperationEntity?
    @Query("SELECT * FROM mutation_operation WHERE acknowledged = 0 ORDER BY createdAtMillis")
    fun observePending(): Flow<List<MutationOperationEntity>>
    @Query("SELECT * FROM mutation_operation WHERE id = :id")
    fun observeOperation(id: String): Flow<MutationOperationEntity?>
    @Query("SELECT * FROM mutation_operation WHERE phase IN ('REVALIDATED','WAITING_CONSENT','EXECUTING','VERIFYING','UNRESOLVED')")
    suspend fun recoverable(): List<MutationOperationEntity>
    @Query("SELECT * FROM mutation_item WHERE operationId = :id ORDER BY ordinal")
    suspend fun items(id: String): List<MutationItemEntity>
    @Query("SELECT * FROM mutation_batch WHERE operationId = :id ORDER BY batchId")
    suspend fun batches(id: String): List<MutationBatchEntity>
    @Query("SELECT * FROM mutation_batch WHERE phase = 'LAUNCHED' LIMIT 1")
    suspend fun activeLaunch(): MutationBatchEntity?
    @Query("SELECT operationId FROM mutation_key_claim WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :mediaId")
    suspend fun claimant(volume: String, kind: String, mediaId: Long): String?
    @Query("DELETE FROM mutation_key_claim WHERE operationId = :id AND (volumeName, kind, mediaStoreId) NOT IN (SELECT volumeName, kind, mediaStoreId FROM mutation_item WHERE operationId = :id AND status = 'UNRESOLVED')")
    suspend fun releaseResolvedClaims(id: String)
}

internal fun installMutationSchema(db: SupportSQLiteDatabase) {
    db.execSQL("""CREATE TABLE IF NOT EXISTS mutation_operation (
        id TEXT NOT NULL PRIMARY KEY, action TEXT NOT NULL, createdAtMillis INTEGER NOT NULL,
        phase TEXT NOT NULL, acknowledged INTEGER NOT NULL)""")
    db.execSQL("""CREATE TABLE IF NOT EXISTS mutation_item (
        operationId TEXT NOT NULL, ordinal INTEGER NOT NULL, batchId INTEGER NOT NULL,
        volumeName TEXT NOT NULL, kind TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
        uri TEXT NOT NULL, displayName TEXT NOT NULL, expectedVersion TEXT NOT NULL,
        expectedEpoch INTEGER NOT NULL, imageGrant TEXT NOT NULL, videoGrant TEXT NOT NULL,
        expectedGeneration INTEGER NOT NULL, expectedGenerationAdded INTEGER,
        expectedSize INTEGER NOT NULL, expectedTrashed INTEGER NOT NULL, expectedDateAdded INTEGER NOT NULL,
        status TEXT NOT NULL, reason TEXT NOT NULL, PRIMARY KEY(operationId, ordinal))""")
    db.execSQL("""CREATE TABLE IF NOT EXISTS mutation_batch (
        operationId TEXT NOT NULL, batchId INTEGER NOT NULL, phase TEXT NOT NULL,
        launchToken TEXT, PRIMARY KEY(operationId, batchId))""")
    db.execSQL("""CREATE TABLE IF NOT EXISTS mutation_key_claim (
        volumeName TEXT NOT NULL, kind TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
        operationId TEXT NOT NULL, PRIMARY KEY(volumeName, kind, mediaStoreId))""")
}
