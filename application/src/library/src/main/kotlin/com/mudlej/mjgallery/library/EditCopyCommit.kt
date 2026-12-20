package com.mudlej.mjgallery.library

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
import com.mudlej.mjgallery.library.db.EditCommitEntity
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal class EditCommitRecorder(private val journal: EditJournal, private val storage: EditStorage, private val diagnostics: DiagnosticSink) {
    suspend fun save(row: EditCommitEntity): EditCommitEntity {
        try { journal.put(row) } catch (failure: SQLiteException) { storageFailure(failure) }
        return row
    }

    suspend fun done(row: EditCommitEntity) {
        storage.discard(row.operationId)
        journal.finish(row.copy(phase = EditStep.DONE.name, failure = null, originalKept = row.mode != EditCommitMode.REPLACE.name,
            backupPath = null, backupSha256 = null))
        transition(row, DiagnosticOperationPhase.COMPLETED, DiagnosticOperationTransition.COMPLETED)
    }

    suspend fun fail(row: EditCommitEntity, reason: EditCommitFailure) {
        storage.discard(row.operationId)
        journal.finish(row.copy(phase = EditStep.FAILED.name, failure = reason.name, originalKept = true,
            backupPath = null, backupSha256 = null))
        external(row, reason)
        transition(row, DiagnosticOperationPhase.FAILED, DiagnosticOperationTransition.FAILED)
    }

    fun transition(row: EditCommitEntity, phase: DiagnosticOperationPhase, transition: DiagnosticOperationTransition) =
        diagnostics.record(DiagnosticEvent.OperationTransition(editOperationId(row.operationId), phase, transition))

    fun external(row: EditCommitEntity, reason: EditCommitFailure) {
        val code = when (reason) {
            EditCommitFailure.WRITE_DENIED, EditCommitFailure.FOLDER_LOCKED -> DiagnosticExternalFailureCode.PERMISSION_DENIED
            EditCommitFailure.PROVIDER_FAILED -> DiagnosticExternalFailureCode.WRITE_FAILED
            EditCommitFailure.VERIFY_FAILED -> DiagnosticExternalFailureCode.MALFORMED_EXTERNAL_DATA
            EditCommitFailure.NO_SPACE -> DiagnosticExternalFailureCode.QUOTA_EXCEEDED
            EditCommitFailure.SOURCE_UNAVAILABLE -> DiagnosticExternalFailureCode.PROVIDER_UNAVAILABLE
            else -> return
        }
        diagnostics.record(DiagnosticEvent.ExternalFailure(DiagnosticComponent.EDITOR, code, DiagnosticSeverity.WARNING,
            diagnosticId(), editOperationId(row.operationId)))
    }

    fun storageFailure(@Suppress("UNUSED_PARAMETER") failure: SQLiteException) =
        diagnostics.record(DiagnosticEvent.ExternalFailure(DiagnosticComponent.DATABASE,
            DiagnosticExternalFailureCode.STORAGE_UNAVAILABLE, DiagnosticSeverity.ERROR, diagnosticId()))

    private fun diagnosticId() = DiagnosticId.create(UUID.randomUUID().toString()).getOrNull()!!
}

internal fun editOperationId(id: String) = OperationId.create(id).getOrNull()!!

internal class EditCopyCommit(private val storage: EditStorage, private val record: EditCommitRecorder) {
    suspend fun run(accepted: EditCommitEntity) {
        var row = accepted
        try {
            row = record.save(row.at(EditStep.CREATING))
            val created = storage.createCopy(row)
            if (created is Either.Left) return abandon(row, created.value)
            val output = (created as Either.Right).value
            row = record.save(row.copy(phase = EditStep.COPYING.name, outputUri = output.uri, outputId = output.id))
            record.transition(row, DiagnosticOperationPhase.APPLYING, DiagnosticOperationTransition.ADVANCED)
            storage.writeCopy(row).onLeft { return abandon(row, it) }
            row = record.save(row.at(EditStep.PUBLISHING))
            record.transition(row, DiagnosticOperationPhase.VERIFYING, DiagnosticOperationTransition.ADVANCED)
            storage.publishCopy(row).onLeft { return abandon(row, it) }
            row = record.save(row.at(EditStep.PUBLISHED))
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { if (row.step == EditStep.PUBLISHED) record.done(row) else abandon(row, EditCommitFailure.INTERRUPTED) }
            throw cancelled
        }
        record.done(row)
    }

    suspend fun resume(row: EditCommitEntity) = when (row.step) {
        EditStep.PUBLISHING, EditStep.PUBLISHED -> when (val published = storage.publishedCopy(row)) {
            is Either.Left -> record.external(row, published.value)
            is Either.Right -> if (published.value != null) record.done(row) else abandon(row, EditCommitFailure.INTERRUPTED)
        }
        else -> abandon(row, EditCommitFailure.INTERRUPTED)
    }

    suspend fun abandon(row: EditCommitEntity, reason: EditCommitFailure) {
        removeOutput(row)
        record.fail(row.copy(outputUri = null, outputId = null), reason)
    }

    suspend fun removeOutput(row: EditCommitEntity) {
        val output = row.outputUri?.let { row } ?: storage.findCopy(row).getOrNull()?.let { row.copy(outputUri = it.uri, outputId = it.id) }
        output?.let { storage.discardCopy(it).onLeft { failure -> record.external(row, failure) } }
    }
}
