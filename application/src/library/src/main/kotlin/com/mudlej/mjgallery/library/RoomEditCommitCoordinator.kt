package com.mudlej.mjgallery.library

import android.content.IntentSender
import android.database.sqlite.SQLiteException
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticComponent
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticExternalFailureCode
import com.mudlej.mjgallery.diagnostics.DiagnosticOperationPhase
import com.mudlej.mjgallery.diagnostics.DiagnosticOperationTransition
import com.mudlej.mjgallery.diagnostics.DiagnosticSeverity
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadContext
import com.mudlej.mjgallery.library.db.EditCommitEntity
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
internal class RoomEditCommitCoordinator @Inject constructor(
    private val journal: EditJournal,
    private val storage: EditStorage,
    private val admission: MediaOperationAdmission,
    @LibraryIo private val io: CoroutineDispatcher,
    private val diagnostics: DiagnosticSink,
) : EditCommitCoordinator {
    private val owner = AtomicReference<CoroutineScope?>()
    private val recovered = CompletableDeferred<Unit>()
    private val working = ConcurrentHashMap.newKeySet<String>()

    override fun start(scope: CoroutineScope) {
        if (!owner.compareAndSet(null, scope)) return
        scope.launch(io) {
            try { guarded { recover() } } finally { recovered.complete(Unit) }
        }
    }

    override suspend fun writeConsent(source: MediaKey): Either<EditCommitFailure, IntentSender> =
        withContext(io) { storage.writeConsent(source) }

    override suspend fun commit(request: EditCommitRequest): Either<EditCommitFailure, OperationId> = withContext(io + NonCancellable) {
        val scope = checkNotNull(owner.get()) { "Edit commits start with the process" }
        recovered.await()
        val accepted = try { accept(request) } catch (failure: SQLiteException) {
            storageFailure(failure)
            Either.Left(EditCommitFailure.PROVIDER_FAILED)
        }
        when (accepted) {
            is Either.Left -> { request.staged.delete(); accepted }
            is Either.Right -> {
                transition(accepted.value, DiagnosticOperationPhase.ACCEPTED, DiagnosticOperationTransition.STARTED)
                launch(scope, accepted.value)
                Either.Right(operationId(accepted.value.operationId))
            }
        }
    }

    private suspend fun accept(request: EditCommitRequest): Either<EditCommitFailure, EditCommitEntity> {
        val tile = request.source
        if (!request.staged.isFile || request.staged.length() != request.bytes || request.sha256.isBlank()) {
            return Either.Left(EditCommitFailure.VERIFY_FAILED)
        }
        if (tile.readContext != MediaReadContext.ACTIVE) return Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
        return admission.mutex.withLock {
            if (journal.claimant(tile.key) != null) return@withLock Either.Left(EditCommitFailure.BUSY)
            val source = storage.source(tile.key)
            if (source is Either.Left) return@withLock source
            val current = (source as Either.Right).value
            if (current.generation != tile.generationModified || current.size != tile.size) {
                return@withLock Either.Left(EditCommitFailure.SOURCE_CHANGED)
            }
            if (request.mode == EditCommitMode.REPLACE && !current.mimeType.equals(request.mimeType, ignoreCase = true)) {
                return@withLock Either.Left(EditCommitFailure.VERIFY_FAILED)
            }
            if (!enoughSpace(request, current.size)) return@withLock Either.Left(EditCommitFailure.NO_SPACE)
            val id = UUID.randomUUID().toString()
            val adopted = storage.adopt(request.staged, id)
            if (adopted is Either.Left) { storage.discard(id); return@withLock adopted }
            val row = EditCommitEntity(operationId = id, mode = request.mode.name, phase = EditStep.ACCEPTED.name,
                sourceVolume = tile.key.volumeName, kind = tile.key.kind.name, sourceId = tile.key.mediaStoreId,
                sourceName = tile.displayName, sourceVersion = current.version, sourceGeneration = current.generation,
                sourceSize = current.size, sourceDateTaken = current.dateTaken, mimeType = request.mimeType,
                extension = request.extension, stagedPath = (adopted as Either.Right).value, stagedBytes = request.bytes,
                stagedSha256 = request.sha256.lowercase(), createdAtMillis = System.currentTimeMillis())
            val journaled = try { journal.accept(row) } catch (failure: SQLiteException) { storage.discard(id); throw failure }
            if (!journaled) { storage.discard(id); return@withLock Either.Left(EditCommitFailure.BUSY) }
            Either.Right(row)
        }
    }

    private suspend fun enoughSpace(request: EditCommitRequest, sourceSize: Long): Boolean = when (request.mode) {
        EditCommitMode.SAVE_COPY -> storage.freeBytes(COPY_VOLUME) >= request.bytes + SPACE_MARGIN
        EditCommitMode.REPLACE -> {
            val growth = maxOf(0L, request.bytes - sourceSize)
            val volume = request.source.key.volumeName
            val shared = if (volume == COPY_VOLUME) sourceSize + SPACE_MARGIN else 0L
            storage.freeBytes(null) >= sourceSize + SPACE_MARGIN && storage.freeBytes(volume) >= growth + shared
        }
    }

    private fun launch(scope: CoroutineScope, row: EditCommitEntity) {
        scope.launch(io) { exclusive(row.operationId) { guarded { run(row) } } }
    }

    private suspend fun run(row: EditCommitEntity) {
        if (storage.digest(row.stagedPath).getOrNull() != row.staged) return fail(row, EditCommitFailure.VERIFY_FAILED)
        if (row.mode == EditCommitMode.SAVE_COPY.name) saveCopy(row) else replace(row)
    }

    private suspend fun saveCopy(accepted: EditCommitEntity) {
        var row = accepted
        try {
            row = save(row.at(EditStep.CREATING))
            val created = storage.createCopy(row)
            if (created is Either.Left) return abandonCopy(row, created.value)
            val output = (created as Either.Right).value
            row = save(row.copy(phase = EditStep.COPYING.name, outputUri = output.uri, outputId = output.id))
            transition(row, DiagnosticOperationPhase.APPLYING, DiagnosticOperationTransition.ADVANCED)
            storage.writeCopy(row).onLeft { return abandonCopy(row, it) }
            row = save(row.at(EditStep.PUBLISHING))
            transition(row, DiagnosticOperationPhase.VERIFYING, DiagnosticOperationTransition.ADVANCED)
            storage.publishCopy(row).onLeft { return abandonCopy(row, it) }
            row = save(row.at(EditStep.PUBLISHED))
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { if (row.step == EditStep.PUBLISHED) done(row) else abandonCopy(row, EditCommitFailure.INTERRUPTED) }
            throw cancelled
        }
        done(row)
    }

    private suspend fun abandonCopy(row: EditCommitEntity, reason: EditCommitFailure) {
        val output = row.outputUri?.let { row } ?: storage.findCopy(row).getOrNull()
            ?.let { row.copy(outputUri = it.uri, outputId = it.id) }
        output?.let { storage.discardCopy(it).onLeft { failure -> external(row, failure) } }
        fail(row.copy(outputUri = null, outputId = null), reason)
    }

    private suspend fun replace(accepted: EditCommitEntity) {
        var row = accepted
        val backup = storage.backup(row)
        if (backup is Either.Left) return fail(row, backup.value)
        val (path, digest) = (backup as Either.Right).value
        row = save(row.copy(backupPath = path, backupSha256 = digest.sha256))
        if (digest.bytes != row.sourceSize) return fail(row, EditCommitFailure.SOURCE_CHANGED)
        val source = storage.source(row.key)
        if (source is Either.Left) return fail(row, source.value)
        val current = (source as Either.Right).value
        if (current.generation != row.sourceGeneration || current.size != row.sourceSize || current.version != row.sourceVersion) {
            return fail(row, EditCommitFailure.SOURCE_CHANGED)
        }
        row = row.at(EditStep.WRITING).also { journal.put(it) }
        transition(row, DiagnosticOperationPhase.APPLYING, DiagnosticOperationTransition.ADVANCED)
        withContext(NonCancellable) {
            val written = storage.overwrite(row, row.stagedPath, guard = true)
            if (written is Either.Left) {
                val untouched = written.value in UNWRITTEN && storage.providerDigest(row).getOrNull() == row.backup
                return@withContext if (untouched) fail(row, written.value) else rollback(row, written.value)
            }
            row = save(row.at(EditStep.VERIFYING))
            transition(row, DiagnosticOperationPhase.VERIFYING, DiagnosticOperationTransition.ADVANCED)
            storage.verify(row, row.staged, (written as Either.Right).value).onLeft { return@withContext rollback(row, it) }
            done(row)
        }
    }

    private suspend fun rollback(failed: EditCommitEntity, reason: EditCommitFailure) {
        val row = save(failed.copy(phase = EditStep.RESTORING.name, failure = reason.name))
        when (val restored = restoreBackup(row)) {
            is Either.Right -> fail(row, reason)
            is Either.Left -> needsRestore(row, restored.value)
        }
    }

    private suspend fun restoreBackup(row: EditCommitEntity): Either<EditCommitFailure, Unit> {
        val backup = row.backup ?: return Either.Left(EditCommitFailure.VERIFY_FAILED)
        val path = row.backupPath ?: return Either.Left(EditCommitFailure.VERIFY_FAILED)
        if (storage.digest(path).getOrNull() != backup) return Either.Left(EditCommitFailure.VERIFY_FAILED)
        val written = storage.overwrite(row, path, guard = false)
        if (written is Either.Left) return written
        return storage.verify(row, backup, (written as Either.Right).value)
    }

    override suspend fun restore(id: OperationId): Either<EditCommitFailure, Unit> = withContext(io) {
        val scope = checkNotNull(owner.get())
        recovered.await()
        val task = scope.async(io) {
            exclusive<Either<EditCommitFailure, Unit>>(id.value) {
                val row = journal.get(id.value)?.takeIf { it.step == EditStep.NEEDS_RESTORE }
                    ?: return@exclusive Either.Left(EditCommitFailure.BUSY)
                guardedResult { restoreNow(row) }
            } ?: Either.Left(EditCommitFailure.BUSY)
        }
        task.await()
    }

    private suspend fun restoreNow(row: EditCommitEntity): Either<EditCommitFailure, Unit> {
        val current = storage.providerDigest(row)
        if (current is Either.Left) return current
        when ((current as Either.Right).value) {
            null -> { save(row.copy(failure = EditCommitFailure.SOURCE_UNAVAILABLE.name)); return Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE) }
            row.backup -> {
                storage.verify(row, row.backup!!).onLeft { external(row, it) }
                fail(row, EditCommitFailure.INTERRUPTED)
                return Either.Right(Unit)
            }
            else -> Unit
        }
        val restoring = save(row.at(EditStep.RESTORING))
        return withContext(NonCancellable) {
            when (val restored = restoreBackup(restoring)) {
                is Either.Right -> { fail(restoring, EditCommitFailure.INTERRUPTED); restored }
                is Either.Left -> {
                    if (restored.value == EditCommitFailure.WRITE_DENIED) save(row) else needsRestore(restoring, restored.value)
                    restored
                }
            }
        }
    }

    override suspend fun acknowledge(id: OperationId) = withContext(io) {
        exclusive(id.value) {
            guarded {
                val row = journal.get(id.value) ?: return@guarded
                if (row.step == EditStep.DONE || row.step == EditStep.FAILED) journal.put(row.copy(acknowledged = true))
                else if (row.step == EditStep.NEEDS_RESTORE && storage.exists(row).getOrNull() == false) {
                    storage.discard(row.operationId)
                    journal.finish(row.copy(phase = EditStep.FAILED.name, failure = EditCommitFailure.SOURCE_UNAVAILABLE.name,
                        originalKept = false, acknowledged = true))
                }
            }
        }
        Unit
    }

    override fun observe(id: OperationId): Flow<EditCommit?> =
        journal.observe(id.value).map { it?.model() }.catch { failure -> if (failure is SQLiteException) { storageFailure(failure); emit(null) } else throw failure }

    override fun interrupted(): Flow<List<EditCommit>> =
        journal.interrupted().map { rows -> rows.map { it.model() } }
            .catch { failure -> if (failure is SQLiteException) { storageFailure(failure); emit(emptyList()) } else throw failure }

    private suspend fun recover() {
        journal.purge(System.currentTimeMillis() - DAY_MILLIS)
        val active = journal.active()
        val kept = active.mapTo(HashSet()) { it.operationId }
        storage.operations().filterNot { it in kept }.forEach { storage.discard(it) }
        for (row in active) exclusive(row.operationId) { resume(row) }
    }

    private suspend fun resume(row: EditCommitEntity) {
        transition(row, DiagnosticOperationPhase.UNRESOLVED, DiagnosticOperationTransition.STARTED)
        if (row.mode == EditCommitMode.SAVE_COPY.name) when (row.step) {
            EditStep.PUBLISHING, EditStep.PUBLISHED -> {
                val published = storage.publishedCopy(row).getOrNull()
                if (published != null) done(row) else abandonCopy(row, EditCommitFailure.INTERRUPTED)
            }
            EditStep.NEEDS_RESTORE -> Unit
            else -> abandonCopy(row, EditCommitFailure.INTERRUPTED)
        } else when (row.step) {
            EditStep.WRITING, EditStep.VERIFYING, EditStep.RESTORING -> settle(row)
            EditStep.NEEDS_RESTORE -> Unit
            else -> fail(row, EditCommitFailure.INTERRUPTED)
        }
    }

    private suspend fun settle(row: EditCommitEntity) {
        val current = storage.providerDigest(row)
        if (current is Either.Left) return needsRestore(row, current.value)
        when ((current as Either.Right).value) {
            null -> needsRestore(row, EditCommitFailure.SOURCE_UNAVAILABLE)
            row.staged -> when (val verified = storage.verify(row, row.staged)) {
                is Either.Right -> done(row)
                is Either.Left -> needsRestore(row, verified.value)
            }
            row.backup -> {
                storage.verify(row, row.backup!!).onLeft { external(row, it) }
                fail(row, EditCommitFailure.INTERRUPTED)
            }
            else -> needsRestore(row, EditCommitFailure.INTERRUPTED)
        }
    }

    private suspend fun done(row: EditCommitEntity) {
        storage.discard(row.operationId)
        journal.finish(row.copy(phase = EditStep.DONE.name, failure = null, originalKept = row.mode == EditCommitMode.SAVE_COPY.name,
            backupPath = null, backupSha256 = null))
        transition(row, DiagnosticOperationPhase.COMPLETED, DiagnosticOperationTransition.COMPLETED)
    }

    private suspend fun fail(row: EditCommitEntity, reason: EditCommitFailure) {
        storage.discard(row.operationId)
        journal.finish(row.copy(phase = EditStep.FAILED.name, failure = reason.name, originalKept = true,
            backupPath = null, backupSha256 = null))
        external(row, reason)
        transition(row, DiagnosticOperationPhase.FAILED, DiagnosticOperationTransition.FAILED)
    }

    private suspend fun needsRestore(row: EditCommitEntity, reason: EditCommitFailure) {
        save(row.copy(phase = EditStep.NEEDS_RESTORE.name, failure = reason.name, originalKept = false))
        transition(row, DiagnosticOperationPhase.UNRESOLVED, DiagnosticOperationTransition.UNRESOLVED)
    }

    private suspend fun save(row: EditCommitEntity): EditCommitEntity {
        try { journal.put(row) } catch (failure: SQLiteException) { storageFailure(failure) }
        return row
    }

    private suspend inline fun <T> exclusive(id: String, block: () -> T): T? {
        if (!working.add(id)) return null
        return try { block() } finally { working.remove(id) }
    }

    private suspend inline fun guarded(block: () -> Unit) {
        try { block() } catch (failure: SQLiteException) { storageFailure(failure) }
    }

    private suspend inline fun guardedResult(block: () -> Either<EditCommitFailure, Unit>): Either<EditCommitFailure, Unit> =
        try { block() } catch (failure: SQLiteException) { storageFailure(failure); Either.Left(EditCommitFailure.PROVIDER_FAILED) }

    private fun EditCommitEntity.model() = EditCommit(operationId(operationId), EditCommitMode.valueOf(mode), step.phase, key, sourceName,
        result = when {
            step != EditStep.DONE -> null
            mode == EditCommitMode.REPLACE.name -> key
            else -> outputId?.let { MediaKey.create(COPY_VOLUME, MediaKind.valueOf(kind), it).getOrNull() }
        }, failure = failure?.let(EditCommitFailure::valueOf), originalKept = originalKept)

    private fun transition(row: EditCommitEntity, phase: DiagnosticOperationPhase, transition: DiagnosticOperationTransition) =
        diagnostics.record(DiagnosticEvent.OperationTransition(operationId(row.operationId), phase, transition))

    private fun external(row: EditCommitEntity, reason: EditCommitFailure) {
        val code = when (reason) {
            EditCommitFailure.WRITE_DENIED -> DiagnosticExternalFailureCode.PERMISSION_DENIED
            EditCommitFailure.PROVIDER_FAILED -> DiagnosticExternalFailureCode.WRITE_FAILED
            EditCommitFailure.VERIFY_FAILED -> DiagnosticExternalFailureCode.MALFORMED_EXTERNAL_DATA
            EditCommitFailure.NO_SPACE -> DiagnosticExternalFailureCode.QUOTA_EXCEEDED
            EditCommitFailure.SOURCE_UNAVAILABLE -> DiagnosticExternalFailureCode.PROVIDER_UNAVAILABLE
            else -> return
        }
        diagnostics.record(DiagnosticEvent.ExternalFailure(DiagnosticComponent.EDITOR, code, DiagnosticSeverity.WARNING,
            diagnosticId(), operationId(row.operationId)))
    }

    private fun storageFailure(@Suppress("UNUSED_PARAMETER") failure: SQLiteException) =
        diagnostics.record(DiagnosticEvent.ExternalFailure(DiagnosticComponent.DATABASE,
            DiagnosticExternalFailureCode.STORAGE_UNAVAILABLE, DiagnosticSeverity.ERROR, diagnosticId()))

    private fun diagnosticId() = DiagnosticId.create(UUID.randomUUID().toString()).getOrNull()!!
    private fun operationId(id: String) = OperationId.create(id).getOrNull()!!

    private companion object {
        const val COPY_VOLUME = "external_primary"
        const val SPACE_MARGIN = 32L * 1024 * 1024
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
        val UNWRITTEN = setOf(EditCommitFailure.WRITE_DENIED, EditCommitFailure.SOURCE_CHANGED, EditCommitFailure.SOURCE_UNAVAILABLE)
    }
}
