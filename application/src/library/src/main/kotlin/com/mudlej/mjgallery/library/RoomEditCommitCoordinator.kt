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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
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
    private val busy = MutableStateFlow<Set<String>>(emptySet())
    private val recovering = MutableStateFlow(false)

    override fun start(scope: CoroutineScope) {
        if (!owner.compareAndSet(null, scope)) return
        recovering.value = true
        scope.launch(io) {
            try { guarded { recover() } } finally { recovering.value = false; recovered.complete(Unit) }
        }
    }

    override fun working(): Flow<Boolean> = combine(busy, recovering) { ids, starting -> ids.isNotEmpty() || starting }.distinctUntilChanged()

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
                val row = accepted.value
                transition(row, DiagnosticOperationPhase.ACCEPTED, DiagnosticOperationTransition.STARTED)
                scope.launch(io) { try { guarded { run(row) } } finally { release(row.operationId) } }
                Either.Right(operationId(row.operationId))
            }
        }
    }

    private suspend fun accept(request: EditCommitRequest): Either<EditCommitFailure, EditCommitEntity> {
        val tile = request.source
        if (!request.staged.isFile || request.staged.length() != request.bytes || request.sha256.isBlank()) {
            return Either.Left(EditCommitFailure.VERIFY_FAILED)
        }
        if (tile.readContext != MediaReadContext.ACTIVE) return Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
        val source = storage.source(tile.key)
        if (source is Either.Left) return source
        val current = (source as Either.Right).value
        if (current.generation != tile.generationModified || current.size != tile.size) return Either.Left(EditCommitFailure.SOURCE_CHANGED)
        if (request.mode == EditCommitMode.REPLACE && !current.mimeType.equals(request.mimeType, ignoreCase = true)) {
            return Either.Left(EditCommitFailure.VERIFY_FAILED)
        }
        if (!enoughSpace(request, current.size)) return Either.Left(EditCommitFailure.NO_SPACE)
        return admission.mutex.withLock {
            if (journal.claimant(tile.key) != null) return@withLock Either.Left(EditCommitFailure.BUSY)
            val now = storage.peek(tile.key, current.version)
            if (now is Either.Left) return@withLock now
            val row = (now as Either.Right).value ?: return@withLock Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
            if (row.generation != current.generation || row.size != current.size) return@withLock Either.Left(EditCommitFailure.SOURCE_CHANGED)
            val id = UUID.randomUUID().toString()
            val adopted = storage.adopt(request.staged, id)
            if (adopted is Either.Left) { storage.discard(id); return@withLock adopted }
            val entity = EditCommitEntity(operationId = id, mode = request.mode.name, phase = EditStep.ACCEPTED.name,
                sourceVolume = tile.key.volumeName, kind = tile.key.kind.name, sourceId = tile.key.mediaStoreId,
                sourceName = tile.displayName, sourceVersion = current.version, sourceGeneration = current.generation,
                sourceSize = current.size, sourceDateTaken = current.dateTaken, mimeType = request.mimeType,
                extension = request.extension, stagedPath = (adopted as Either.Right).value, stagedBytes = request.bytes,
                stagedSha256 = request.sha256.lowercase(), createdAtMillis = System.currentTimeMillis())
            claim(id)
            val journaled = try { journal.accept(entity) } catch (failure: SQLiteException) { storage.discard(id); release(id); throw failure }
            if (!journaled) { storage.discard(id); release(id); return@withLock Either.Left(EditCommitFailure.BUSY) }
            Either.Right(entity)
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
        removeOutput(row)
        fail(row.copy(outputUri = null, outputId = null), reason)
    }

    private suspend fun removeOutput(row: EditCommitEntity) {
        val output = row.outputUri?.let { row } ?: storage.findCopy(row).getOrNull()?.let { row.copy(outputUri = it.uri, outputId = it.id) }
        output?.let { storage.discardCopy(it).onLeft { failure -> external(row, failure) } }
    }

    private suspend fun replace(accepted: EditCommitEntity) {
        var row = accepted
        val backup = storage.backup(row)
        if (backup is Either.Left) return fail(row, backup.value)
        val (path, digest) = (backup as Either.Right).value
        row = save(row.copy(backupPath = path, backupSha256 = digest.sha256))
        if (digest.bytes != row.sourceSize) return fail(row, EditCommitFailure.SOURCE_CHANGED)
        val before = storage.prepareWrite(row, EditGuard(row.sourceGeneration, row.sourceSize))
        if (before is Either.Left) return fail(row, before.value)
        val generation = (before as Either.Right).value
        row = row.copy(phase = EditStep.WRITING.name, observedGeneration = generation).also { journal.put(it) }
        transition(row, DiagnosticOperationPhase.APPLYING, DiagnosticOperationTransition.ADVANCED)
        withContext(NonCancellable) {
            val written = storage.write(row, row.stagedPath, generation)
            if (written is Either.Left) {
                return@withContext if (written.value.opened) rollback(row, written.value.reason) else fail(row, written.value.reason)
            }
            row = save(row.at(EditStep.VERIFYING))
            transition(row, DiagnosticOperationPhase.VERIFYING, DiagnosticOperationTransition.ADVANCED)
            when (val verified = storage.verify(row, row.staged, generation)) {
                is Either.Right -> done(row)
                is Either.Left -> if (verified.value == EditCommitFailure.VERIFY_FAILED) park(row, verified.value) else external(row, verified.value)
            }
        }
    }

    private suspend fun rollback(failed: EditCommitEntity, reason: EditCommitFailure) {
        val row = failed.copy(failure = reason.name)
        val state = storage.providerState(row, after = row.observedGeneration)
        if (state is Either.Left) return park(row, reason)
        val current = (state as Either.Right).value ?: return park(row, EditCommitFailure.SOURCE_UNAVAILABLE)
        when (current.digest) {
            row.backup -> return fail(row, reason)
            row.staged -> return when (val verified = storage.verify(row, row.staged)) {
                is Either.Right -> done(row)
                is Either.Left -> park(row, verified.value, current.generation)
            }
            else -> Unit
        }
        val restored = restoreInPlace(row, current.generation)
        if (restored is Either.Right) fail(row, reason) else park(journal.get(row.operationId) ?: row, reason)
    }

    private suspend fun restoreInPlace(row: EditCommitEntity, guard: Long): Either<EditWriteFailure, Unit> {
        val backup = row.backup ?: return Either.Left(EditWriteFailure(EditCommitFailure.VERIFY_FAILED, false))
        val path = row.backupPath ?: return Either.Left(EditWriteFailure(EditCommitFailure.VERIFY_FAILED, false))
        if (storage.digest(path).getOrNull() != backup) return Either.Left(EditWriteFailure(EditCommitFailure.VERIFY_FAILED, false))
        val before = storage.prepareWrite(row, EditGuard(guard))
        if (before is Either.Left) return Either.Left(EditWriteFailure(before.value, false))
        val generation = (before as Either.Right).value
        val restoring = save(row.copy(phase = EditStep.RESTORING.name, observedGeneration = generation))
        val written = storage.write(restoring, path, generation)
        if (written is Either.Left) return written
        return storage.verify(restoring, backup, generation).mapLeft { EditWriteFailure(it, true) }
    }

    private suspend fun saveOriginal(parked: EditCommitEntity): Either<EditCommitFailure, Unit> {
        val row = save(parked.copy(phase = EditStep.SAVING.name, outputUri = null, outputId = null))
        val original = row.asOriginal()
        if (storage.digest(original.stagedPath).getOrNull() != original.staged) return backToRestore(row, EditCommitFailure.VERIFY_FAILED)
        val created = storage.createCopy(original)
        if (created is Either.Left) return backToRestore(row, created.value)
        val output = (created as Either.Right).value
        val writing = save(row.copy(outputUri = output.uri, outputId = output.id))
        storage.writeCopy(writing.asOriginal()).onLeft { return backToRestore(writing, it) }
        storage.publishCopy(writing.asOriginal()).onLeft { return backToRestore(writing, it) }
        keptAsNewItem(writing)
        return Either.Right(Unit)
    }

    private suspend fun backToRestore(row: EditCommitEntity, reason: EditCommitFailure): Either<EditCommitFailure, Unit> {
        removeOutput(row)
        save(row.copy(phase = EditStep.NEEDS_RESTORE.name, outputUri = null, outputId = null))
        return Either.Left(reason)
    }

    private suspend fun keptAsNewItem(row: EditCommitEntity) {
        storage.discard(row.operationId)
        journal.finish(row.copy(phase = EditStep.FAILED.name, failure = EditCommitFailure.INTERRUPTED.name, originalKept = true,
            backupPath = null, backupSha256 = null))
        transition(row, DiagnosticOperationPhase.FAILED, DiagnosticOperationTransition.FAILED)
    }

    override suspend fun restore(id: OperationId): Either<EditCommitFailure, Unit> = withContext(io) {
        val scope = checkNotNull(owner.get())
        recovered.await()
        scope.async(io) {
            exclusive<Either<EditCommitFailure, Unit>>(id.value) {
                val row = journal.get(id.value)?.takeIf { it.mode == EditCommitMode.REPLACE.name && it.step in RESTORABLE }
                    ?: return@exclusive Either.Left(EditCommitFailure.BUSY)
                guardedResult { withContext(NonCancellable) { restoreNow(row) } }
            } ?: Either.Left(EditCommitFailure.BUSY)
        }.await()
    }

    private suspend fun restoreNow(initial: EditCommitEntity): Either<EditCommitFailure, Unit> {
        if (initial.step != EditStep.NEEDS_RESTORE) settle(initial)
        val row = journal.get(initial.operationId) ?: return Either.Left(EditCommitFailure.BUSY)
        if (row.step == EditStep.DONE || row.step == EditStep.FAILED) return Either.Right(Unit)
        if (row.step != EditStep.NEEDS_RESTORE) return Either.Left(EditCommitFailure.PROVIDER_FAILED)
        val state = storage.providerState(row)
        if (state is Either.Left) return if (state.value == EditCommitFailure.SOURCE_CHANGED) saveOriginal(row) else state
        val current = (state as Either.Right).value ?: return saveOriginal(row)
        when (current.digest) {
            row.staged -> return storage.verify(row, row.staged).map { done(row) }
            row.backup -> {
                storage.verify(row, row.backup!!).onLeft { external(row, it) }
                fail(row, EditCommitFailure.INTERRUPTED)
                return Either.Right(Unit)
            }
            else -> Unit
        }
        if (current.generation != row.observedGeneration) return saveOriginal(row)
        return when (val restored = restoreInPlace(row, current.generation)) {
            is Either.Right -> { fail(row, EditCommitFailure.INTERRUPTED); Either.Right(Unit) }
            is Either.Left -> {
                if (restored.value.opened) park(journal.get(row.operationId) ?: row, restored.value.reason) else save(row)
                Either.Left(restored.value.reason)
            }
        }
    }

    override suspend fun acknowledge(id: OperationId) = withContext(io) {
        exclusive(id.value) {
            guarded {
                val row = journal.get(id.value) ?: return@guarded
                when {
                    row.step == EditStep.DONE || row.step == EditStep.FAILED -> journal.put(row.copy(acknowledged = true))
                    row.mode != EditCommitMode.REPLACE.name || row.step !in RESTORABLE -> Unit
                    !row.acknowledged -> journal.put(row.copy(acknowledged = true))
                    else -> {
                        storage.discard(row.operationId)
                        journal.finish(row.copy(phase = EditStep.FAILED.name, failure = row.failure ?: EditCommitFailure.INTERRUPTED.name,
                            originalKept = false, backupPath = null, backupSha256 = null))
                    }
                }
            }
        }
        Unit
    }

    override fun observe(id: OperationId): Flow<EditCommit?> =
        journal.observe(id.value).map { it?.model() }.catch { failure -> if (failure is SQLiteException) { storageFailure(failure); emit(null) } else throw failure }

    override fun interrupted(): Flow<List<EditCommit>> =
        combine(journal.interrupted(), busy) { rows, ids -> rows.filter { it.operationId !in ids }.map { it.model() } }
            .onStart { resettle() }
            .catch { failure -> if (failure is SQLiteException) { storageFailure(failure); emit(emptyList()) } else throw failure }

    private suspend fun recover() {
        journal.purge(System.currentTimeMillis() - DAY_MILLIS)
        val active = journal.active()
        val kept = active.mapTo(HashSet()) { it.operationId }
        storage.operations().filterNot { it in kept }.forEach { storage.discard(it) }
        for (row in active) exclusive(row.operationId) { resume(row) }
    }

    private fun resettle() {
        val scope = owner.get() ?: return
        scope.launch(io) {
            recovered.await()
            guarded {
                for (row in journal.active()) if (row.mode == EditCommitMode.REPLACE.name && row.step in UNSETTLED) {
                    exclusive(row.operationId) { journal.get(row.operationId)?.takeIf { it.step in UNSETTLED }?.let { settle(it) } }
                }
            }
        }
    }

    private suspend fun resume(row: EditCommitEntity) {
        transition(row, DiagnosticOperationPhase.UNRESOLVED, DiagnosticOperationTransition.STARTED)
        if (row.mode == EditCommitMode.SAVE_COPY.name) when (row.step) {
            EditStep.PUBLISHING, EditStep.PUBLISHED -> {
                val published = storage.publishedCopy(row).getOrNull()
                if (published != null) done(row) else abandonCopy(row, EditCommitFailure.INTERRUPTED)
            }
            else -> abandonCopy(row, EditCommitFailure.INTERRUPTED)
        } else when (row.step) {
            in UNSETTLED -> settle(row)
            EditStep.NEEDS_RESTORE -> recheck(row)
            EditStep.SAVING -> if (storage.publishedCopy(row.asOriginal()).getOrNull() != null) keptAsNewItem(row)
                else backToRestore(row, EditCommitFailure.INTERRUPTED)
            else -> fail(row, EditCommitFailure.INTERRUPTED)
        }
    }

    private suspend fun settle(row: EditCommitEntity) {
        val after = row.observedGeneration.takeIf { row.step != EditStep.VERIFYING }
        val state = storage.providerState(row, after)
        if (state is Either.Left) return if (state.value == EditCommitFailure.SOURCE_CHANGED) park(row, state.value) else Unit
        val current = (state as Either.Right).value ?: return park(row, EditCommitFailure.SOURCE_UNAVAILABLE)
        when (current.digest) {
            row.staged -> when (val verified = storage.verify(row, row.staged)) {
                is Either.Right -> done(row)
                is Either.Left -> if (verified.value == EditCommitFailure.VERIFY_FAILED) park(row, verified.value, current.generation)
            }
            row.backup -> {
                storage.verify(row, row.backup!!).onLeft { external(row, it) }
                fail(row, EditCommitFailure.INTERRUPTED)
            }
            else -> park(row, EditCommitFailure.INTERRUPTED, current.generation)
        }
    }

    private suspend fun recheck(row: EditCommitEntity) {
        val current = storage.providerState(row).getOrNull() ?: return
        when (current.digest) {
            row.staged -> if (storage.verify(row, row.staged) is Either.Right) done(row)
            row.backup -> { storage.verify(row, row.backup!!); fail(row, EditCommitFailure.INTERRUPTED) }
            else -> Unit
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

    private suspend fun park(row: EditCommitEntity, reason: EditCommitFailure, generation: Long? = null) {
        val seen = generation ?: storage.generation(row, row.observedGeneration).getOrNull() ?: row.observedGeneration
        save(row.copy(phase = EditStep.NEEDS_RESTORE.name, failure = reason.name, originalKept = false, acknowledged = false,
            observedGeneration = seen))
        external(row, reason)
        transition(row, DiagnosticOperationPhase.UNRESOLVED, DiagnosticOperationTransition.UNRESOLVED)
    }

    private suspend fun save(row: EditCommitEntity): EditCommitEntity {
        try { journal.put(row) } catch (failure: SQLiteException) { storageFailure(failure) }
        return row
    }

    private fun claim(id: String): Boolean {
        while (true) {
            val current = busy.value
            if (id in current) return false
            if (busy.compareAndSet(current, current + id)) return true
        }
    }

    private fun release(id: String) = busy.update { it - id }

    private suspend inline fun <T> exclusive(id: String, block: () -> T): T? {
        if (!claim(id)) return null
        return try { block() } finally { release(id) }
    }

    private suspend inline fun guarded(block: () -> Unit) {
        try { block() } catch (failure: SQLiteException) { storageFailure(failure) }
    }

    private suspend inline fun guardedResult(block: () -> Either<EditCommitFailure, Unit>): Either<EditCommitFailure, Unit> =
        try { block() } catch (failure: SQLiteException) { storageFailure(failure); Either.Left(EditCommitFailure.PROVIDER_FAILED) }

    private fun EditCommitEntity.model() = EditCommit(operationId(operationId), EditCommitMode.valueOf(mode), step.phase, key, sourceName,
        result = when {
            mode == EditCommitMode.REPLACE.name && step == EditStep.DONE -> key
            step == EditStep.DONE || step == EditStep.FAILED -> outputId?.let { MediaKey.create(COPY_VOLUME, MediaKind.valueOf(kind), it).getOrNull() }
            else -> null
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
        val UNSETTLED = setOf(EditStep.WRITING, EditStep.VERIFYING, EditStep.RESTORING)
        val RESTORABLE = UNSETTLED + EditStep.NEEDS_RESTORE
    }
}
