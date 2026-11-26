package com.mudlej.mjgallery.library

import android.content.IntentSender
import androidx.room.withTransaction
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.EditCommitEntity
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MutationKeyClaimEntity
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

internal data class EditSource(val version: String, val generation: Long, val size: Long, val dateTaken: Long?, val mimeType: String,
    val relativePath: String?)
internal data class EditDigest(val bytes: Long, val sha256: String)
internal data class EditOutput(val uri: String, val id: Long)
internal data class EditRow(val generation: Long, val size: Long)
internal data class EditProviderState(val digest: EditDigest, val generation: Long)
internal data class EditGuard(val generation: Long, val size: Long? = null)
internal data class EditWriteFailure(val reason: EditCommitFailure, val opened: Boolean)

internal interface EditStorage {
    suspend fun source(key: MediaKey): Either<EditCommitFailure, EditSource>
    suspend fun peek(key: MediaKey, version: String): Either<EditCommitFailure, EditRow?>
    suspend fun freeBytes(volume: String?): Long
    suspend fun writable(folder: FolderId, kind: MediaKind): Boolean
    suspend fun adopt(staged: File, id: String): Either<EditCommitFailure, String>
    suspend fun digest(path: String): Either<EditCommitFailure, EditDigest>
    suspend fun operations(): Set<String>
    suspend fun discard(id: String)

    suspend fun createCopy(row: EditCommitEntity): Either<EditCommitFailure, EditOutput>
    suspend fun findCopy(row: EditCommitEntity): Either<EditCommitFailure, EditOutput?>
    suspend fun writeCopy(row: EditCommitEntity): Either<EditCommitFailure, Unit>
    suspend fun publishCopy(row: EditCommitEntity): Either<EditCommitFailure, MediaKey>
    suspend fun publishedCopy(row: EditCommitEntity): Either<EditCommitFailure, MediaKey?>
    suspend fun discardCopy(row: EditCommitEntity): Either<EditCommitFailure, Unit>

    suspend fun backup(row: EditCommitEntity): Either<EditCommitFailure, Pair<String, EditDigest>>
    suspend fun prepareWrite(row: EditCommitEntity, guard: EditGuard?): Either<EditCommitFailure, Long>
    suspend fun write(row: EditCommitEntity, path: String, since: Long): Either<EditWriteFailure, EditDigest>
    suspend fun generation(row: EditCommitEntity, after: Long?): Either<EditCommitFailure, Long?>
    suspend fun providerState(row: EditCommitEntity, after: Long? = null): Either<EditCommitFailure, EditProviderState?>
    suspend fun verify(row: EditCommitEntity, expected: EditDigest, after: Long? = null): Either<EditCommitFailure, Unit>
    suspend fun writeConsent(key: MediaKey): Either<EditCommitFailure, IntentSender>
}

internal interface EditJournal {
    suspend fun get(id: String): EditCommitEntity?
    suspend fun active(): List<EditCommitEntity>
    suspend fun put(row: EditCommitEntity)
    suspend fun claimant(key: MediaKey): String?
    suspend fun accept(row: EditCommitEntity): Boolean
    suspend fun finish(row: EditCommitEntity)
    suspend fun purge(before: Long)
    fun observe(id: String): Flow<EditCommitEntity?>
    fun interrupted(): Flow<List<EditCommitEntity>>
}

internal class RoomEditJournal @Inject constructor(private val database: LibraryDatabase) : EditJournal {
    private val dao get() = database.editDao()
    override suspend fun get(id: String) = dao.get(id)
    override suspend fun active() = dao.active()
    override suspend fun put(row: EditCommitEntity) = dao.put(row)
    override suspend fun claimant(key: MediaKey) = dao.claimant(key.volumeName, key.kind.name, key.mediaStoreId)
    override suspend fun accept(row: EditCommitEntity) = database.withTransaction {
        val volume = row.sourceVolume
        val id = row.sourceId
        if (volume != null && id != null) {
            if (dao.claimant(volume, row.kind, id) != null) return@withTransaction false
            dao.claim(MutationKeyClaimEntity(volume, row.kind, id, row.operationId))
        }
        dao.put(row)
        true
    }
    override suspend fun finish(row: EditCommitEntity) = database.withTransaction {
        dao.put(row)
        dao.release(row.operationId)
    }
    override suspend fun purge(before: Long) = dao.purge(before)
    override fun observe(id: String) = dao.observe(id)
    override fun interrupted() = dao.observeInterrupted()
}

internal enum class EditStep(val phase: EditCommitPhase) {
    ACCEPTED(EditCommitPhase.ACCEPTED),
    CREATING(EditCommitPhase.WRITING),
    COPYING(EditCommitPhase.WRITING),
    PUBLISHING(EditCommitPhase.VERIFYING),
    PUBLISHED(EditCommitPhase.VERIFYING),
    WRITING(EditCommitPhase.WRITING),
    VERIFYING(EditCommitPhase.VERIFYING),
    RESTORING(EditCommitPhase.WRITING),
    SAVING(EditCommitPhase.WRITING),
    DONE(EditCommitPhase.DONE),
    FAILED(EditCommitPhase.FAILED),
    NEEDS_RESTORE(EditCommitPhase.NEEDS_RESTORE),
}

internal val EditCommitEntity.step get() = EditStep.valueOf(phase)
internal val EditCommitEntity.sourceKey: MediaKey? get() {
    val volume = sourceVolume ?: return null
    return MediaKey.create(volume, MediaKind.valueOf(kind), sourceId ?: return null).getOrNull()
}
internal val EditCommitEntity.imported get() = sourceKey == null
internal val EditCommitEntity.key get() = checkNotNull(sourceKey) { "No library source" }
internal val EditCommitEntity.originalSize get() = checkNotNull(sourceSize) { "No library source" }
internal val EditCommitEntity.originalVersion get() = checkNotNull(sourceVersion) { "No library source" }
internal val EditCommitEntity.staged get() = EditDigest(stagedBytes, stagedSha256)
internal val EditCommitEntity.backup get() = backupSha256?.let { EditDigest(originalSize, it) }
internal fun EditCommitEntity.at(step: EditStep) = copy(phase = step.name)
internal val EditCommitEntity.policy get() = EditMetadataPolicy.valueOf(metadataPolicy)
internal val EditCommitEntity.target get() = if (mode == EditCommitMode.REPLACE.name) FolderId(EDIT_COPY_VOLUME, EDIT_COPY_ALBUM_PATH)
    else FolderId(targetVolume!!, targetPath!!)
internal fun EditCommitEntity.asOriginal() = copy(stagedPath = backupPath!!, stagedBytes = originalSize, stagedSha256 = backupSha256!!,
    metadataPolicy = EditMetadataPolicy.KEEP.name)
internal val EditCommitEntity.outputMediaKind: MediaKind get() = MediaKind.valueOf(outputKind ?: kind)
internal val EditCommitEntity.frame: Boolean get() = outputKind != null && outputKind != kind
internal fun EditCommitEntity.copyName(): String {
    val base = sourceName.lastIndexOf('.').takeIf { it > 0 }?.let { sourceName.substring(0, it) } ?: sourceName
    return when (EditCommitMode.valueOf(mode)) {
        EditCommitMode.REPLACE -> sourceName
        EditCommitMode.CONVERT -> "$base.$extension"
        EditCommitMode.SAVE_COPY -> when {
            policy == EditMetadataPolicy.REMOVE -> "MJ_edit_${operationId.filter { it.isLetterOrDigit() }.take(8)}.$extension"
            frame -> sourceName
            else -> "${base}_edited.$extension"
        }
    }
}
internal fun EditCommitEntity.stagingPrefix() = "mj-edit-$operationId."
