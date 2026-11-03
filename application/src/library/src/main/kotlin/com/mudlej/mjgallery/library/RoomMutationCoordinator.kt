package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import androidx.room.withTransaction
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticComponent
import com.mudlej.mjgallery.diagnostics.DiagnosticExternalFailureCode
import com.mudlej.mjgallery.diagnostics.DiagnosticSeverity
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticOperationPhase
import com.mudlej.mjgallery.diagnostics.DiagnosticOperationTransition
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MutationBatchEntity
import com.mudlej.mjgallery.library.db.MutationItemEntity
import com.mudlej.mjgallery.library.db.MutationKeyClaimEntity
import com.mudlej.mjgallery.library.db.MutationOperationEntity
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class RoomMutationCoordinator @Inject internal constructor(
    private val database: LibraryDatabase,
    private val authority: MutationAuthority,
    private val consent: MutationConsentGateway,
    private val diagnostics: DiagnosticSink,
    @LibraryIo private val io: CoroutineDispatcher,
    private val admission: MediaOperationAdmission = MediaOperationAdmission(),
) : MutationCoordinator {
    private val observations = MutationObservationRecovery { storageFailure() }
    override val observationFailure get() = observations.failure
    override fun retryObservation() = observations.retry()
    private val processOwner = AtomicReference<CoroutineScope?>()
    private val mutex = admission.mutex
    private var recoveryComplete = false
    private val blockedByStorage = MutableStateFlow<Set<String>>(emptySet())
    private val journal get() = database.mutationDao()

    override fun start(scope: CoroutineScope) {
        if (processOwner.compareAndSet(null, scope)) scope.launch { recover() }
    }

    override fun deliverConsentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) {
        checkNotNull(processOwner.get()) { "Mutation process owner must start before Activity callbacks" }
            .launch { consentResult(id, batchId, launchToken, approved) }
    }

    override fun deliverLaunchFailure(id: OperationId, batchId: Int, launchToken: String) {
        checkNotNull(processOwner.get()) { "Mutation process owner must start before Activity callbacks" }
            .launch { launchFailed(id, batchId, launchToken) }
    }

    override suspend fun prepare(action: MutationAction, keys: List<MediaKey>): Either<MutationFailure, MutationReview> =
        storageCall {
            val unique = keys.distinct()
            if (unique.isEmpty()) return@storageCall Either.Left(MutationFailure.EMPTY)
            val sources = mutableListOf<MutationSource>()
            val rejected = mutableListOf<MutationRejectedItem>()
            for (key in unique) {
                when (val source = authority.source(action, key)) {
                    is Either.Left -> rejected += MutationRejectedItem(key, source.value.reason)
                    is Either.Right -> sources += source.value
                }
            }
            Either.Right(MutationReview(action, sources.map { it.tile() }, mutationBatches(sources.map { it.key }).size, rejected.toList(), sources.toList()))
        }

    override suspend fun accept(review: MutationReview): Either<MutationFailure, OperationId> {
        var acceptingId: String? = null
        return try { storageCall {
        mutex.withLock {
            recoverLocked()
            val keys = review.sources.map { it.key }
            if (keys.isEmpty()) return@withLock Either.Left(MutationFailure.EMPTY)
            val claims = keys.mapNotNull { journal.claimant(it.volumeName, it.kind.name, it.mediaStoreId) }.distinct()
            if (claims.isNotEmpty()) {
                val existing = claims.singleOrNull()?.let { journal.operation(it) }
                return@withLock if (existing?.action == review.action.name && journal.items(existing.id).map { it.key() }.toSet() == keys.toSet()) {
                    Either.Right(operationId(existing.id))
                } else Either.Left(MutationFailure.BUSY)
            }
            for (source in review.sources) {
                val current = authority.source(review.action, source.key)
                if (current is Either.Left) return@withLock Either.Left(current.value.failure)
                if (!source.sameIdentity((current as Either.Right).value)) return@withLock Either.Left(MutationFailure.SOURCE_CHANGED)
            }
            val id = UUID.randomUUID().toString()
            acceptingId = id
            val batches = mutationBatches(keys)
            val batchByKey = batches.flatMapIndexed { index, batch -> batch.map { it to index } }.toMap()
            database.withTransaction {
                journal.insertOperation(MutationOperationEntity(id, review.action.name, System.currentTimeMillis(), MutationPhase.REVALIDATED.name, false))
                journal.insertItems(review.sources.mapIndexed { index, source -> source.entity(id, index, batchByKey.getValue(source.key)) })
                journal.insertBatches(batches.indices.map { MutationBatchEntity(id, it, "QUEUED", null) })
                journal.insertClaims(keys.map { MutationKeyClaimEntity(it.volumeName, it.kind.name, it.mediaStoreId, id) })
            }
            journal.updateOperation(checkNotNull(journal.operation(id)).copy(phase = MutationPhase.WAITING_CONSENT.name))
            transition(id, DiagnosticOperationPhase.ACCEPTED, DiagnosticOperationTransition.STARTED)
            Either.Right(operationId(id))
        }
        } } catch (cancelled: CancellationException) {
            acceptingId?.let { accepted ->
                withContext(NonCancellable) { effect(null) { mutex.withLock {
                    journal.operation(accepted)?.let { stop(it, MutationReason.CANCELLED) }
                } } }
            }
            throw cancelled
        }
    }

    override fun observe(id: OperationId): Flow<MutationOperation?> = observations.guard(
        combine(journal.observeOperation(id.value), blockedByStorage) { _, _ ->
            database.withTransaction { journal.operation(id.value)?.model() }
        },
    )
    override fun pending(): Flow<List<MutationOperation>> = observations.guard(
        combine(journal.observePending(), blockedByStorage) { rows, _ ->
            database.withTransaction { rows.mapNotNull { journal.operation(it.id)?.takeUnless { current -> current.acknowledged }?.model() } }
        },
    )

    override suspend fun claimConsent(id: OperationId): Either<MutationFailure, MutationConsent?> {
        var claimingToken: String? = null
        return try { storageCall {
        mutex.withLock {
            val operation = journal.operation(id.value) ?: return@withLock Either.Right(null)
            if (operation.phase != MutationPhase.WAITING_CONSENT.name) return@withLock Either.Right(null)
            if (database.transferDao().operation()?.consentToken != null) {
                stop(operation, MutationReason.NOT_ATTEMPTED)
                return@withLock Either.Left(MutationFailure.BUSY)
            }
            journal.activeLaunch()?.let { active ->
                if (active.operationId == id.value) return@withLock Either.Right(null)
                stop(operation, MutationReason.NOT_ATTEMPTED)
                return@withLock Either.Left(MutationFailure.BUSY)
            }
            val batch = journal.batches(id.value).firstOrNull { it.phase == "QUEUED" } ?: return@withLock Either.Right(null)
            val items = journal.items(id.value).filter { it.batchId == batch.batchId }
            val action = MutationAction.valueOf(operation.action)
            for (item in items) {
                val source = authority.source(action, item.key())
                if (source is Either.Left || !item.matches((source as Either.Right).value)) {
                    val rejected = (source as? Either.Left)?.value
                    database.withTransaction {
                        journal.updateItem(item.copy(status = MutationItemStatus.UNCHANGED.name,
                            reason = (rejected?.reason ?: MutationReason.SOURCE_CHANGED).name))
                        stop(operation, MutationReason.NOT_ATTEMPTED)
                    }
                    return@withLock Either.Left(rejected?.failure ?: MutationFailure.SOURCE_CHANGED)
                }
            }
            val request = consent.create(action, items.map { it.uri })
            if (request is Either.Left) {
                stop(operation, MutationReason.LAUNCH_FAILED)
                return@withLock request
            }
            val token = UUID.randomUUID().toString()
            claimingToken = token
            database.withTransaction {
                journal.updateBatch(batch.copy(phase = "LAUNCHED", launchToken = token))
                items.forEach { journal.updateItem(it.unresolved(MutationReason.PROVIDER_UNAVAILABLE)) }
                journal.updateOperation(operation.copy(phase = MutationPhase.WAITING_CONSENT.name))
            }
            transition(id.value, DiagnosticOperationPhase.WAITING_FOR_CONSENT)
            Either.Right(MutationConsent(id, batch.batchId, token, (request as Either.Right).value))
        }
        } } catch (cancelled: CancellationException) {
            claimingToken?.let { token -> withContext(NonCancellable) { effect(null) { mutex.withLock {
                val batch = journal.batches(id.value).firstOrNull { it.phase == "LAUNCHED" && it.launchToken == token }
                val operation = journal.operation(id.value)
                if (batch != null && operation != null) database.withTransaction {
                    journal.updateBatch(batch.copy(phase = "STOPPED"))
                    journal.items(id.value).filter { it.batchId == batch.batchId }.forEach {
                        journal.updateItem(it.copy(status = MutationItemStatus.NOT_ATTEMPTED.name, reason = MutationReason.CANCELLED.name))
                    }
                    stop(operation, MutationReason.CANCELLED)
                }
            } } } }
            throw cancelled
        }
    }

    override suspend fun consentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) = effect(id, completedConsent = true) {
        mutex.withLock {
            val operation = journal.operation(id.value) ?: return@withLock
            val batch = journal.batches(id.value).firstOrNull { it.batchId == batchId && it.phase == "LAUNCHED" && it.launchToken == launchToken }
                ?: return@withLock
            journal.updateOperation(operation.copy(phase = MutationPhase.EXECUTING.name))
            val action = MutationAction.valueOf(operation.action)
            val items = journal.items(id.value).filter { it.batchId == batchId }
            journal.updateOperation(operation.copy(phase = MutationPhase.VERIFYING.name))
            val knownTime = System.currentTimeMillis().takeIf { action == MutationAction.TRASH && approved }
            val results = items.map { item ->
                val verified = authority.verify(action, item, knownTime)
                if (!approved && verified.status == MutationItemStatus.UNCHANGED.name && verified.reason == MutationReason.PROVIDER_DISAGREED.name) {
                    verified.copy(reason = MutationReason.CANCELLED.name).also { journal.updateItem(it) }
                } else verified
            }
            database.withTransaction {
                journal.updateBatch(batch.copy(phase = "VERIFIED"))
                if (approved && results.all { it.status == MutationItemStatus.CHANGED.name } &&
                    journal.batches(id.value).any { it.phase == "QUEUED" }) {
                    journal.updateOperation(operation.copy(phase = MutationPhase.WAITING_CONSENT.name))
                } else stop(operation, if (approved) MutationReason.NOT_ATTEMPTED else MutationReason.CANCELLED)
            }
        }
    }

    override suspend fun launchFailed(id: OperationId, batchId: Int, launchToken: String) = effect(id, completedConsent = true) {
        mutex.withLock {
            val operation = journal.operation(id.value) ?: return@withLock
            val batch = journal.batches(id.value).firstOrNull { it.batchId == batchId && it.phase == "LAUNCHED" && it.launchToken == launchToken }
                ?: return@withLock
            journal.items(id.value).filter { it.batchId == batchId }.forEach {
                val verified = authority.verify(MutationAction.valueOf(operation.action), it, null)
                if (verified.status == MutationItemStatus.UNCHANGED.name) journal.updateItem(verified.copy(reason = MutationReason.LAUNCH_FAILED.name))
            }
            database.withTransaction {
                journal.updateBatch(batch.copy(phase = "VERIFIED"))
                stop(operation, MutationReason.LAUNCH_FAILED)
            }
        }
    }

    override suspend fun checkAgain(id: OperationId) = effect(id) {
        mutex.withLock {
            val operation = journal.operation(id.value) ?: return@withLock
            if (journal.batches(id.value).any { it.phase == "LAUNCHED" }) {
                if (id.value !in blockedByStorage.value) return@withLock
                journal.batches(id.value).filter { it.phase == "LAUNCHED" }.forEach {
                    journal.updateBatch(it.copy(phase = "INTERRUPTED"))
                }
            }
            verifyUnresolved(operation)
            blockedByStorage.update { it - id.value }
        }
    }

    override suspend fun cancel(id: OperationId) = effect(id) {
        mutex.withLock {
            val operation = journal.operation(id.value) ?: return@withLock
            if (journal.batches(id.value).any { it.phase == "LAUNCHED" }) return@withLock
            stop(operation, MutationReason.CANCELLED)
        }
    }

    override suspend fun acknowledge(id: OperationId) = effect(null) {
        mutex.withLock {
            val operation = journal.operation(id.value) ?: return@withLock
            if (operation.phase == MutationPhase.COMPLETE.name || operation.phase == MutationPhase.PARTIAL.name) {
                database.withTransaction {
                    journal.releaseResolvedClaims(id.value)
                    journal.deleteItems(id.value)
                    journal.deleteBatches(id.value)
                    journal.deleteOperation(id.value)
                }
            }
        }
    }

    override suspend fun recover() = effect(null) { mutex.withLock { recoverLocked() } }

    private suspend fun recoverLocked() {
        if (recoveryComplete) return
        for (operation in journal.recoverable()) {
            journal.batches(operation.id).filter { it.phase == "LAUNCHED" }.forEach {
                journal.updateBatch(it.copy(phase = "INTERRUPTED"))
            }
            verifyUnresolved(operation)
        }
        recoveryComplete = true
    }

    private suspend fun verifyUnresolved(operation: MutationOperationEntity) {
        journal.items(operation.id).filter { it.status == MutationItemStatus.UNRESOLVED.name }.forEach {
            authority.verify(MutationAction.valueOf(operation.action), it, null)
        }
        stop(operation, MutationReason.NOT_ATTEMPTED)
    }

    private suspend fun stop(operation: MutationOperationEntity, reason: MutationReason) = database.withTransaction {
        journal.batches(operation.id).filter { it.phase == "QUEUED" }.forEach {
            journal.updateBatch(it.copy(phase = "STOPPED"))
        }
        journal.items(operation.id).filter { it.status == MutationItemStatus.NOT_ATTEMPTED.name }.forEach {
            journal.updateItem(it.copy(reason = reason.name))
        }
        val outcome = mutationPhase(journal.items(operation.id).map { it.result() })
        journal.updateOperation(operation.copy(phase = outcome.name))
        journal.releaseResolvedClaims(operation.id)
        transition(operation.id, if (outcome == MutationPhase.UNRESOLVED) DiagnosticOperationPhase.UNRESOLVED else DiagnosticOperationPhase.COMPLETED,
            if (outcome == MutationPhase.UNRESOLVED) DiagnosticOperationTransition.UNRESOLVED else DiagnosticOperationTransition.COMPLETED)
    }

    private suspend fun MutationOperationEntity.model(): MutationOperation {
        val blocked = id in blockedByStorage.value
        val items = journal.items(id).map { it.result() }
        return MutationOperation(operationId(id), MutationAction.valueOf(action),
            if (blocked) MutationPhase.UNRESOLVED else MutationPhase.valueOf(phase), items.map {
                if (blocked && it.status == MutationItemStatus.UNRESOLVED) it.copy(reason = MutationReason.PROVIDER_UNAVAILABLE) else it
            })
    }

    private suspend fun effect(id: OperationId?, completedConsent: Boolean = false, block: suspend () -> Unit): Unit = withContext(io) {
        try { block() }
        catch (cancelled: CancellationException) {
            if (id != null && completedConsent) withContext(NonCancellable) { effect(null) { mutex.withLock {
                val operation = journal.operation(id.value)
                if (operation != null) database.withTransaction {
                    journal.batches(id.value).filter { it.phase == "LAUNCHED" }.forEach {
                        journal.updateBatch(it.copy(phase = "INTERRUPTED"))
                    }
                    stop(operation, MutationReason.NOT_ATTEMPTED)
                }
            } } }
            throw cancelled
        }
        catch (_: SQLiteDiskIOException) { recordBlocked(id) }
        catch (_: SQLiteFullException) { recordBlocked(id) }
        catch (_: SQLiteCantOpenDatabaseException) { recordBlocked(id) }
    }

    private fun recordBlocked(id: OperationId?) {
        if (id != null) blockedByStorage.update { it + id.value }
        storageFailure()
    }

    private fun transition(id: String, phase: DiagnosticOperationPhase, transition: DiagnosticOperationTransition = DiagnosticOperationTransition.ADVANCED) {
        diagnostics.record(DiagnosticEvent.OperationTransition(operationId(id), phase, transition))
    }

    private suspend fun <T> storageCall(block: suspend () -> Either<MutationFailure, T>): Either<MutationFailure, T> =
        withContext(io) {
            try { block() }
            catch (_: SQLiteDiskIOException) { storageFailure() }
            catch (_: SQLiteFullException) { storageFailure() }
            catch (_: SQLiteCantOpenDatabaseException) { storageFailure() }
        }
    private fun storageFailure(): Either.Left<MutationFailure> {
        diagnostics.record(DiagnosticEvent.ExternalFailure(DiagnosticComponent.DATABASE,
            DiagnosticExternalFailureCode.STORAGE_UNAVAILABLE, DiagnosticSeverity.ERROR,
            checkNotNull(DiagnosticId.create(UUID.randomUUID().toString()).getOrNull())))
        return Either.Left(MutationFailure.STORAGE_UNAVAILABLE)
    }
}

private fun operationId(value: String): OperationId = checkNotNull(OperationId.create(value).getOrNull())
private fun MutationSource.entity(id: String, ordinal: Int, batchId: Int) = MutationItemEntity(
    id, ordinal, batchId, key.volumeName, key.kind.name, key.mediaStoreId, key.shareUri().toString(),
    row.displayName, version, accessEpoch, imageGrant, videoGrant, row.generationModified, row.generationAdded,
    row.size, row.isTrashed, row.dateAdded, MutationItemStatus.NOT_ATTEMPTED.name, MutationReason.NOT_ATTEMPTED.name,
    row.relativePath,
)
