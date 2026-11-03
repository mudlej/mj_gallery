package com.mudlej.mjgallery.library

import arrow.core.Either
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.library.db.TransferItemEntity
import com.mudlej.mjgallery.library.db.TransferJournalDao
import com.mudlej.mjgallery.library.db.TransferOperationEntity
import com.mudlej.mjgallery.library.db.MutationJournalDao
import com.mudlej.mjgallery.library.db.MutationKeyClaimEntity
import kotlinx.coroutines.sync.withLock

internal class TransferRunner(private val journal: TransferJournalDao, private val storage: TransferStorage,
    private val admission: MediaOperationAdmission, private val claims: MutationJournalDao,
    private val cancelled: () -> Boolean = { false }) {
    suspend fun run(id: String, foreground: () -> Boolean) {
        val operation = journal.operation()?.takeIf { it.id == id } ?: return
        val destination = operation.destination() ?: return
        for (initial in journal.items(id)) {
            if (initial.finished() || initial.failure != null) continue
            if (cancelled()) { finish(id, TransferPhase.PAUSED); return }
            if (!foreground()) { finish(id, TransferPhase.PAUSED); return }
            val result = item(operation, initial, destination, foreground)
            if (result == ItemResult.WAITING) return
        }
        val rows = journal.items(id)
        finish(id, if (rows.all { it.finished() }) TransferPhase.COMPLETE else TransferPhase.ATTENTION)
    }

    private suspend fun item(op: TransferOperationEntity, initial: TransferItemEntity, target: FolderId,
        foreground: () -> Boolean): ItemResult {
        var item = initial
        suspend fun save(next: TransferItemEntity) { item = next; journal.put(next) }
        suspend fun fail(reason: TransferFailure): ItemResult { save(item.copy(failure = reason.name)); return ItemResult.NEXT }
        val move = op.kind == TransferKind.MOVE.name
        val inPlace = move && item.sourceVolume == target.volumeName
        if (inPlace && item.sourcePath == target.relativePath) {
            if (storage.source(item.key()).getOrNull()?.let(item::sameSource) != true) return fail(TransferFailure.CHANGED)
            save(item.copy(phase = "SKIPPED"))
            return ItemResult.NEXT
        }

        if (item.phase == "MOVING") {
            val result = storage.checkMoved(item, target)
            if (result is Either.Right) {
                save(item.copy(phase = "DONE", outputId = item.sourceId, outputName = result.value.displayName))
                return ItemResult.NEXT
            }
            if (storage.source(item.key()).getOrNull()?.let(item::sameSource) != true) return fail(TransferFailure.CHANGED)
            save(item.copy(phase = "READY", writeGranted = false))
        }
        if (item.phase == "REMOVING") {
            when (val output = storage.readOutput(item, target)) {
                is Either.Left -> return fail(output.value)
                is Either.Right -> if (output.value?.isPending == true) {
                    if (storage.discardPending(item) is Either.Right) {
                        save(item.copy(phase = "READY", outputUri = null, outputVersion = null,
                            outputId = null, outputName = null, outputGeneration = null, digest = null, bytes = 0))
                    }
                    return fail(TransferFailure.VERIFY)
                } else if (output.value == null) return fail(TransferFailure.VERIFY)
            }
            if (storage.checkRemoved(item) is Either.Right) {
                if (storage.checkOutput(item, target) is Either.Left) return fail(TransferFailure.VERIFY)
                save(item.copy(phase = "DONE"))
                return ItemResult.NEXT
            }
            save(item.copy(phase = "COPIED", writeGranted = false))
        }
        if (move && !item.writeGranted) {
            val source = storage.source(item.key()).getOrNull()
            if (source == null || !item.sameSource(source)) return fail(TransferFailure.CHANGED)
            admission.mutex.withLock {
                journal.operation()?.takeIf { it.id == op.id && !it.cancelRequested }?.let {
                    journal.put(it.copy(phase = TransferPhase.CONSENT.name, consentOrdinal = item.ordinal, consentKind = "WRITE"))
                }
            }
            return ItemResult.WAITING
        }
        if (inPlace) {
            if (cancelled()) return fail(TransferFailure.CANCELLED)
            save(item.copy(phase = "MOVING"))
            return when (val result = storage.move(item, target)) {
                is Either.Left -> fail(result.value)
                is Either.Right -> {
                    save(item.copy(phase = "DONE", outputId = item.sourceId, outputName = result.value.displayName))
                    ItemResult.NEXT
                }
            }
        }
        if (item.outputUri == null) {
            if (storage.source(item.key()).getOrNull()?.let(item::sameSource) != true) return fail(TransferFailure.CHANGED)
            save(item.copy(phase = "CREATING"))
            when (val created = storage.create(item, target)) {
                is Either.Left -> return fail(created.value)
                is Either.Right -> {
                    val key = created.value.key
                    val claimed = admission.mutex.withLock {
                        val holder = claims.claimant(key.volumeName, key.kind.name, key.mediaStoreId)
                        if (holder != null && holder != op.id) false else {
                            if (holder == null) claims.insertClaims(listOf(MutationKeyClaimEntity(key.volumeName, key.kind.name, key.mediaStoreId, op.id)))
                            save(item.copy(phase = "COPYING", outputUri = created.value.uri,
                                outputVersion = created.value.version, outputId = key.mediaStoreId))
                            true
                        }
                    }
                    if (!claimed) return fail(TransferFailure.BUSY)
                }
            }
        }
        if (item.phase == "COPYING" || item.phase == "CREATING") {
            val output = TransferOutput(com.mudlej.mjgallery.domain.media.MediaKey.create(target.volumeName,
                com.mudlej.mjgallery.domain.media.MediaKind.valueOf(item.kind), item.outputId!!).getOrNull()!!,
                item.outputUri!!, item.outputVersion!!)
            val copied = storage.copy(item, output, cancelled)
            when (copied) {
                is Either.Left -> {
                    val discarded = storage.discardPending(item)
                    if (discarded is Either.Right) save(item.copy(phase = "READY", outputUri = null,
                        outputVersion = null, outputId = null, digest = null, bytes = 0))
                    return fail(copied.value)
                }
                is Either.Right -> save(item.copy(phase = "VERIFIED", digest = copied.value.hash, bytes = copied.value.bytes))
            }
        }
        if (item.phase == "VERIFIED" || item.phase == "PUBLISHING") {
            if (cancelled()) return fail(TransferFailure.CANCELLED)
            if (storage.source(item.key()).getOrNull()?.let(item::sameSource) != true) return fail(TransferFailure.CHANGED)
            save(item.copy(phase = "PUBLISHING"))
            when (val published = storage.publish(item, target)) {
                is Either.Left -> return fail(published.value)
                is Either.Right -> save(item.copy(phase = "COPIED", outputName = published.value.displayName,
                    outputGeneration = published.value.generationModified))
            }
        }
        if (!move) { save(item.copy(phase = "DONE")); return ItemResult.NEXT }
        if (cancelled()) return fail(TransferFailure.CANCELLED)
        if (!foreground()) { finish(op.id, TransferPhase.PAUSED); return ItemResult.WAITING }
        when (val verified = storage.verifyRemoval(item, target)) {
            is Either.Left -> return fail(verified.value)
            is Either.Right -> save(item.copy(phase = "REMOVING", sourceGeneration = verified.value))
        }
        return when (val removed = storage.removeSource(item, target)) {
            is Either.Left -> fail(if (removed.value == TransferFailure.ORIGINAL_ACCESS) TransferFailure.CONSENT else removed.value)
            is Either.Right -> { save(item.copy(phase = "DONE")); ItemResult.NEXT }
        }
    }

    private suspend fun finish(id: String, phase: TransferPhase) {
        admission.mutex.withLock {
            val operation = journal.operation()?.takeIf { it.id == id } ?: return
            journal.put(operation.copy(phase = phase.name, consentOrdinal = null, consentKind = null, consentToken = null, consentOrdinals = null))
        }
    }
    private enum class ItemResult { NEXT, WAITING }
}

internal fun TransferItemEntity.finished() = phase == "DONE" || phase == "SKIPPED"
internal fun TransferOperationEntity.destination() = destinationVolume?.let { FolderId(it, destinationPath ?: "") }
