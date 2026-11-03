package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import com.mudlej.mjgallery.diagnostics.*
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.room.withTransaction
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadContext
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MutationKeyClaimEntity
import com.mudlej.mjgallery.library.db.TransferItemEntity
import com.mudlej.mjgallery.library.db.TransferOperationEntity
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
internal class RoomMediaTransferCoordinator @Inject constructor(
    private val database: LibraryDatabase,
    private val storage: TransferStorage,
    private val admission: MediaOperationAdmission,
    @LibraryIo private val io: CoroutineDispatcher,
    private val diagnostics: DiagnosticSink,
) : MediaTransferCoordinator {
    private val journal get() = database.transferDao()
    private val owner = AtomicReference<CoroutineScope?>()
    private val working = AtomicBoolean(false)
    private val worker = AtomicReference<Job?>()
    private val foreground = AtomicBoolean(true)
    private val cancelSignal = AtomicBoolean(false)
    private var recovered = false
    private val storageFailure = MutableStateFlow<MutationFailure?>(null)
    private val observations = MutationObservationRecovery { recordStorageFailure() }
    override val observationFailure = storageFailure.asStateFlow()
    override fun retryObservation() {
        storageFailure.value = null
        observations.retry()
        owner.get()?.launch(io) { effect { admission.mutex.withLock {
            journal.operation()?.takeIf { !working.get() && it.phase == TransferPhase.RUNNING.name }
                ?.let { journal.put(it.copy(phase = TransferPhase.PAUSED.name)) }
        } } }
    }

    override fun start(scope: CoroutineScope) {
        if (owner.compareAndSet(null, scope)) scope.launch(io) { effect { admission.mutex.withLock { recover() } } }
    }
    override fun setForeground(foreground: Boolean) {
        this.foreground.set(foreground)
        if (foreground) owner.get()?.launch(io) { effect {
            admission.mutex.withLock {
                recover()
                journal.operation()?.takeIf { it.phase == TransferPhase.RUNNING.name && !it.cancelRequested }
            }?.let { launch(it.id) }
        } }
    }
    override fun observe() = observations.guard(database.invalidationTracker.createFlow("transfer_operation", "transfer_item", "access_state").map {
        database.withTransaction { journal.operation()?.let {
            val access = database.libraryDao().accessState()
            model(it, journal.items(it.id)).copy(directoryAuthorityVersion = "${access?.accessEpoch}:${access?.phase}:${access?.albumMetadataReady}")
        } }
    })

    override suspend fun begin(kind: TransferKind, items: List<MediaTile>): Either<TransferFailure, String> = request {
        admission.mutex.withLock {
            recover()
            if (journal.operation() != null || working.get()) return@withLock Either.Left(TransferFailure.BUSY)
            if (items.isEmpty() || items.any { it.readContext != MediaReadContext.ACTIVE }) return@withLock Either.Left(TransferFailure.UNAVAILABLE)
            val sources = mutableListOf<MutationSource>()
            for (tile in items.distinctBy { it.key }) {
                if (database.mutationDao().claimant(tile.key.volumeName, tile.key.kind.name, tile.key.mediaStoreId) != null) {
                    return@withLock Either.Left(TransferFailure.BUSY)
                }
                val source = storage.source(tile.key)
                if (source is Either.Left) return@withLock source
                val value = (source as Either.Right).value
                if (value.row.relativePath == null) {
                    return@withLock Either.Left(TransferFailure.CHANGED)
                }
                sources += value
            }
            val id = UUID.randomUUID().toString()
            database.withTransaction {
                journal.put(TransferOperationEntity(id = id, kind = kind.name, phase = TransferPhase.PICKING.name))
                journal.insert(sources.mapIndexed { index, source -> source.transferItem(id, index) })
                database.mutationDao().insertClaims(sources.map { MutationKeyClaimEntity(it.key.volumeName, it.key.kind.name, it.key.mediaStoreId, id) })
            }
            transition(id, DiagnosticOperationPhase.REQUESTED, DiagnosticOperationTransition.STARTED)
            Either.Right(id)
        }
    }

    override suspend fun browse(id: String, folder: FolderId?) { effect { admission.mutex.withLock {
        journal.operation()?.takeIf { it.id == id && it.phase !in setOf(TransferPhase.COMPLETE.name, TransferPhase.CANCELLED.name) }?.let {
            journal.put(it.copy(browseVolume = folder?.volumeName, browsePath = folder?.relativePath))
        }
    } } }
    override suspend fun pickerOpened(id: String) { effect { admission.mutex.withLock {
        journal.operation()?.takeIf { it.id == id }?.let { journal.put(it.copy(openPicker = false)) }
    } } }

    override suspend fun submit(id: String, destination: FolderId): Either<TransferFailure, Unit> = request {
        admission.mutex.withLock {
            recover()
            val op = journal.operation()?.takeIf { it.id == id && it.phase == TransferPhase.PICKING.name }
                ?: return@withLock Either.Left(TransferFailure.BUSY)
            val items = journal.items(id)
            if (!storage.writable(destination, items.map { MediaKind.valueOf(it.kind) }.toSet())) {
                return@withLock Either.Left(TransferFailure.DESTINATION)
            }
            journal.put(op.copy(destinationVolume = destination.volumeName, destinationPath = destination.relativePath,
                phase = TransferPhase.CHECKING.name, needsReview = false))
            transition(id, DiagnosticOperationPhase.ACCEPTED, DiagnosticOperationTransition.ADVANCED)
            cancelSignal.set(false)
            launch(id)
            Either.Right(Unit)
        }
    }

    override suspend fun retry(id: String, availableOnly: Boolean): Either<TransferFailure, Unit> = request {
        admission.mutex.withLock {
            recover()
            val op = journal.operation()?.takeIf { it.id == id && it.phase in setOf(TransferPhase.PAUSED.name, TransferPhase.ATTENTION.name) }
                ?: return@withLock Either.Left(TransferFailure.BUSY)
            if (op.cancelRequested) { scheduleCleanup(id); return@withLock Either.Right(Unit) }
            val target = op.destination() ?: return@withLock Either.Left(TransferFailure.DESTINATION)
            val items = journal.items(id)
            if (!storage.writable(target, items.map { MediaKind.valueOf(it.kind) }.toSet())) return@withLock Either.Left(TransferFailure.DESTINATION)
            for (item in items.filter { !it.finished() && (!availableOnly || it.failure == null) }) {
                journal.put(item.copy(failure = null, writeGranted = false))
            }
            val checking = items.filterNot { it.finished() }.all { it.phase == "READY" }
            journal.put(op.copy(phase = if (checking) TransferPhase.CHECKING.name else TransferPhase.RUNNING.name,
                cancelRequested = false, needsReview = false, consentKind = null, consentOrdinal = null, consentToken = null, consentOrdinals = null))
            cancelSignal.set(false)
            launch(id)
            Either.Right(Unit)
        }
    }

    override suspend fun claimConsent(id: String): Either<TransferFailure, TransferConsent?> {
        var claimingToken: String? = null
        return try { request {
            admission.mutex.withLock {
                recover()
                val op = journal.operation()?.takeIf { it.id == id && it.phase == TransferPhase.CONSENT.name }
                    ?: return@withLock Either.Right(null)
                if (op.consentToken != null || op.cancelRequested) return@withLock Either.Right(null)
                if (database.mutationDao().activeLaunch() != null) {
                    attention(op, TransferFailure.BUSY)
                    return@withLock Either.Left(TransferFailure.BUSY)
                }
                val batch = journal.items(id).filter { !it.finished() && !it.writeGranted && it.failure == null &&
                    !(it.sourceVolume == op.destinationVolume && it.sourcePath == op.destinationPath) }.take(2000)
                for (item in batch) {
                    if (storage.source(item.key()).getOrNull()?.let(item::sameSource) != true) {
                        attention(op, TransferFailure.CHANGED, item.ordinal)
                        return@withLock Either.Left(TransferFailure.CHANGED)
                    }
                }
                if (batch.isEmpty()) return@withLock Either.Right(null)
                when (val result = storage.consent(batch)) {
                    is Either.Left -> { attention(op, result.value); result }
                    is Either.Right -> {
                        val token = UUID.randomUUID().toString()
                        claimingToken = token
                        journal.put(op.copy(consentToken = token, consentOrdinals = batch.joinToString(",") { it.ordinal.toString() }))
                        Either.Right(TransferConsent(id, token, result.value))
                    }
                }
            }
        } } catch (cancelled: CancellationException) {
            claimingToken?.let { token -> withContext(NonCancellable) { abandonConsent(id, token) } }
            throw cancelled
        }
    }

    override suspend fun abandonConsent(id: String, token: String) { effect { admission.mutex.withLock {
        val op = journal.operation()?.takeIf { it.id == id && it.consentToken == token } ?: return@withLock
        database.withTransaction {
            journal.items(id).filterNot { it.finished() }.forEach { journal.put(it.copy(writeGranted = false)) }
            journal.put(op.copy(phase = TransferPhase.PAUSED.name, consentToken = null, consentKind = null,
                consentOrdinal = null, consentOrdinals = null))
        }
        if (op.cancelRequested) scheduleCleanup(id)
    } } }

    override fun consentResult(id: String, token: String, granted: Boolean) {
        checkNotNull(owner.get()).launch(io) { effect { admission.mutex.withLock {
            recover()
            val op = journal.operation()?.takeIf { it.id == id && it.consentToken == token } ?: return@withLock
            val ordinals = op.consentOrdinals?.split(',')?.map(String::toInt)?.toSet() ?: setOfNotNull(op.consentOrdinal)
            journal.items(id).filter { it.ordinal in ordinals }.forEach {
                journal.put(it.copy(writeGranted = granted, failure = if (granted) null else TransferFailure.CONSENT.name))
            }
            journal.put(op.copy(consentToken = null, consentKind = null, consentOrdinal = null, consentOrdinals = null,
                phase = when { op.cancelRequested -> TransferPhase.PAUSED.name; granted -> TransferPhase.RUNNING.name; else -> TransferPhase.ATTENTION.name }))
            if (op.cancelRequested) scheduleCleanup(id)
            else if (granted && foreground.get()) launch(id)
        } } }
    }

    override suspend fun cancel(id: String) { effect {
        val shouldClean = admission.mutex.withLock {
            recover()
            val op = journal.operation()?.takeIf { it.id == id } ?: return@withLock false
            if (op.phase == TransferPhase.PICKING.name) { clear(id); return@withLock false }
            cancelSignal.set(true)
            journal.put(op.copy(cancelRequested = true))
            if (op.phase in setOf(TransferPhase.CHECKING.name, TransferPhase.RUNNING.name)) worker.get()?.cancel()
            !working.get() && op.consentToken == null
        }
        if (shouldClean) scheduleCleanup(id)
    } }
    override suspend fun dismiss(id: String) { effect { admission.mutex.withLock {
        journal.operation()?.takeIf { it.id == id && it.phase in setOf(TransferPhase.COMPLETE.name, TransferPhase.CANCELLED.name) }
            ?.let { clear(id) }
    } } }

    private suspend fun recover() {
        if (recovered) return
        journal.operation()?.let { op ->
            if (op.phase in setOf(TransferPhase.CHECKING.name, TransferPhase.RUNNING.name, TransferPhase.CONSENT.name)) {
                journal.put(op.copy(phase = TransferPhase.PAUSED.name, consentToken = null, consentKind = null, consentOrdinal = null, consentOrdinals = null))
            }
            journal.items(op.id).filterNot { it.finished() }.forEach { journal.put(it.copy(writeGranted = false)) }
        }
        recovered = true
    }

    private fun launch(id: String) {
        if (!working.compareAndSet(false, true)) return
        val job = checkNotNull(owner.get()).launch(io, start = CoroutineStart.LAZY) {
            var completedRead = false
            try {
                val ready = journal.operation()?.takeIf { it.id == id }?.let {
                    it.phase != TransferPhase.CHECKING.name || preflight(it)
                } == true
                if (ready) TransferRunner(journal, storage, admission, database.mutationDao(), cancelSignal::get).run(id, foreground::get)
                journal.operation()?.takeIf { it.id == id }?.let {
                    if (it.phase == TransferPhase.COMPLETE.name) transition(id, DiagnosticOperationPhase.COMPLETED, DiagnosticOperationTransition.COMPLETED)
                    else if (it.phase == TransferPhase.ATTENTION.name) transition(id, DiagnosticOperationPhase.FAILED, DiagnosticOperationTransition.FAILED)
                }
                completedRead = true
            } catch (cancelled: CancellationException) {
                completedRead = false
                withContext(NonCancellable) { pause(id) }
                throw cancelled
            } catch (failure: SQLiteException) {
                completedRead = false
                if (!knownStorageFailure(failure)) throw failure
                recordStorageFailure()
                withContext(NonCancellable) { pause(id) }
            } finally {
                val self = currentCoroutineContext().job
                withContext(NonCancellable) {
                    try { effect {
                        journal.operation()?.takeIf { it.id == id && it.cancelRequested && it.consentToken == null }?.let { cleanup(id) }
                    } } finally { worker.compareAndSet(self, null); working.set(false) }
                    effect {
                        journal.operation()?.takeIf { completedRead && it.id == id && !it.cancelRequested && it.phase == TransferPhase.RUNNING.name }
                            ?.let { launch(id) }
                    }
                }
            }
        }
        worker.set(job)
        job.start()
    }

    private suspend fun preflight(operation: TransferOperationEntity): Boolean {
        val checked = mutableListOf<TransferItemEntity>()
        for (item in journal.items(operation.id).filter { !it.finished() && it.failure == null }) {
            if (cancelSignal.get()) return false
            val source = storage.source(item.key())
            val failure = if (source is Either.Left) source.value else
                TransferFailure.CHANGED.takeUnless { item.sameSource((source as Either.Right).value) }
            checked += item.copy(failure = failure?.name)
        }
        return admission.mutex.withLock {
            val current = journal.operation()?.takeIf { it.id == operation.id && !it.cancelRequested && it.phase == TransferPhase.CHECKING.name }
                ?: return@withLock false
            val rejected = checked.any { it.failure != null }
            database.withTransaction {
                checked.forEach { journal.put(it) }
                journal.put(current.copy(phase = if (rejected) TransferPhase.ATTENTION.name else TransferPhase.RUNNING.name, needsReview = rejected))
            }
            !rejected
        }
    }
    private suspend fun pause(id: String) { effect { admission.mutex.withLock {
        journal.operation()?.takeIf { it.id == id }?.let { journal.put(it.copy(phase = TransferPhase.PAUSED.name)) }
    } } }

    private fun scheduleCleanup(id: String) {
        if (!working.compareAndSet(false, true)) return
        checkNotNull(owner.get()).launch(io) {
            try { effect { cleanup(id) } } finally { working.set(false) }
        }
    }

    private suspend fun cleanup(id: String) {
        val op = journal.operation()?.takeIf { it.id == id } ?: return
        val target = op.destination() ?: return
        val copy = op.kind == TransferKind.COPY.name
        suspend fun unresolved(item: TransferItemEntity, reason: TransferFailure) =
            journal.put(item.copy(failure = item.failure ?: reason.name))
        for (original in journal.items(id)) {
            var item = original
            if (item.finished()) continue
            if (item.phase == "COPIED") {
                journal.put(item.copy(phase = if (copy) "DONE" else "COPIED",
                    failure = if (copy) null else TransferFailure.COPIED_ONLY.name))
                continue
            }
            if (item.phase == "MOVING") {
                if (storage.checkMoved(item, target) is Either.Right) journal.put(item.copy(phase = "DONE", failure = null, outputId = item.sourceId))
                else if (storage.source(item.key()).getOrNull()?.let(item::sameSource) == true) journal.put(item.copy(phase = "READY"))
                else unresolved(item, TransferFailure.CHANGED)
                continue
            }
            if (item.phase == "CREATING" && item.outputUri == null) {
                when (val found = storage.findStaging(item, target)) {
                    is Either.Left -> { unresolved(item, found.value); continue }
                    is Either.Right -> found.value?.let {
                        item = item.copy(outputUri = it.uri, outputVersion = it.version, outputId = it.key.mediaStoreId)
                        admission.mutex.withLock {
                            if (database.mutationDao().claimant(it.key.volumeName, it.key.kind.name, it.key.mediaStoreId) == null) {
                                database.mutationDao().insertClaims(listOf(MutationKeyClaimEntity(it.key.volumeName, it.key.kind.name, it.key.mediaStoreId, id)))
                            }
                            journal.put(item)
                        }
                    }
                }
            }
            if (item.outputUri != null) {
                val read = storage.readOutput(item, target)
                if (read is Either.Left) { unresolved(item, read.value); continue }
                val row = (read as Either.Right).value
                if (row != null && !row.isPending) {
                    val output = storage.checkOutput(item, target).getOrNull()
                    if (output == null || output.isPending) { unresolved(item, TransferFailure.VERIFY); continue }
                    if (item.phase == "REMOVING" && storage.checkRemoved(item) is Either.Right) {
                        journal.put(item.copy(phase = "DONE", failure = null))
                    } else if (item.phase == "REMOVING" && storage.source(item.key()).getOrNull()?.let(item::sameSource) != true) {
                        unresolved(item, TransferFailure.CHANGED)
                    } else {
                        journal.put(item.copy(phase = if (copy) "DONE" else "COPIED",
                            failure = if (copy) null else TransferFailure.COPIED_ONLY.name, outputName = output.displayName))
                    }
                    continue
                }
                val discarded = storage.discardPending(item)
                if (discarded is Either.Left) { unresolved(item, discarded.value); continue }
                journal.put(item.copy(phase = "READY", outputUri = null, outputVersion = null, outputId = null,
                    outputName = null, outputGeneration = null, digest = null, bytes = 0,
                    failure = if (item.phase == "REMOVING") TransferFailure.VERIFY.name
                        else item.failure?.takeUnless { it == TransferFailure.CANCELLED.name }))
            }
        }
        admission.mutex.withLock {
            journal.operation()?.takeIf { it.id == id }?.let {
                val rows = journal.items(id)
                journal.put(it.copy(phase = when {
                    rows.all { row -> row.finished() } -> TransferPhase.COMPLETE.name
                    else -> TransferPhase.CANCELLED.name
                }, needsReview = it.needsReview || rows.any { row -> !row.finished() && row.failure != null }))
            }
        }
    }

    private suspend fun attention(op: TransferOperationEntity, failure: TransferFailure, ordinal: Int? = op.consentOrdinal) {
        journal.items(op.id).firstOrNull { it.ordinal == ordinal }?.let { journal.put(it.copy(failure = failure.name)) }
        journal.put(op.copy(phase = TransferPhase.ATTENTION.name, consentKind = null, consentOrdinal = null, consentToken = null, consentOrdinals = null))
    }
    private suspend fun clear(id: String) = database.withTransaction {
        journal.releaseClaims(id); journal.deleteItems(id); journal.deleteOperation(id)
    }

    private fun model(op: TransferOperationEntity, items: List<TransferItemEntity>) = MediaTransfer(op.id,
        TransferKind.valueOf(op.kind), TransferPhase.valueOf(op.phase), op.destination(),
        op.browseVolume?.let { FolderId(it, op.browsePath ?: "") }, items.map { item ->
            val resultVolume = if (op.kind == TransferKind.MOVE.name && item.sourceVolume == op.destinationVolume) item.sourceVolume else op.destinationVolume
            TransferItem(item.key(), item.sourceName, item.phase == "DONE", item.phase == "SKIPPED",
                item.failure?.let(TransferFailure::valueOf), item.outputId?.let { id -> resultVolume?.let {
                    MediaKey.create(it, MediaKind.valueOf(item.kind), id).getOrNull()
                } }, FolderId(item.sourceVolume, item.sourcePath))
        }, op.openPicker, op.needsReview || op.phase == TransferPhase.CANCELLED.name && items.any { !it.finished() && it.failure != null })

    private suspend inline fun <T> request(crossinline action: suspend () -> Either<TransferFailure, T>): Either<TransferFailure, T> = withContext(io) {
        try { action() } catch (failure: SQLiteException) {
            if (!knownStorageFailure(failure)) throw failure
            recordStorageFailure()
            Either.Left(TransferFailure.UNAVAILABLE)
        }
    }
    private suspend inline fun effect(crossinline action: suspend () -> Unit): Unit = withContext(io) {
        try { action() } catch (failure: SQLiteException) {
            if (!knownStorageFailure(failure)) throw failure
            recordStorageFailure()
        }
    }
    private fun recordStorageFailure() {
        storageFailure.value = MutationFailure.STORAGE_UNAVAILABLE
        diagnostics.record(DiagnosticEvent.ExternalFailure(DiagnosticComponent.DATABASE,
            DiagnosticExternalFailureCode.STORAGE_UNAVAILABLE, DiagnosticSeverity.ERROR,
            DiagnosticId.create(UUID.randomUUID().toString()).getOrNull()!!))
    }
    private fun transition(id: String, phase: DiagnosticOperationPhase, transition: DiagnosticOperationTransition) {
        diagnostics.record(DiagnosticEvent.OperationTransition(com.mudlej.mjgallery.domain.diagnostics.OperationId.create(id).getOrNull()!!,
            phase, transition))
    }
    private fun knownStorageFailure(failure: SQLiteException) = failure is SQLiteDiskIOException ||
        failure is SQLiteFullException || failure is SQLiteCantOpenDatabaseException
}

private fun MutationSource.transferItem(id: String, ordinal: Int) = TransferItemEntity(
    operationId = id, ordinal = ordinal, sourceVolume = key.volumeName, kind = key.kind.name, sourceId = key.mediaStoreId,
    sourceVersion = version, sourceGeneration = row.generationModified, sourceGenerationAdded = row.generationAdded,
    sourceSize = row.size, sourceDateAdded = row.dateAdded, sourcePath = row.relativePath!!,
    sourceName = row.displayName, mimeType = row.mimeType, captureTime = row.dateTakenMillis,
)
