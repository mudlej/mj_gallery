package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.EditCommitRequest
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.StagedEdit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CommitSlice(val stage: EditorCommitStage, val message: EditorMessage?, val exit: EditorExit?)

internal class EditCommitFlow(
    private val scope: CoroutineScope,
    private val saved: SavedStateHandle,
    private val coordinator: EditCommitCoordinator,
    private val item: () -> MediaTile?,
    private val read: () -> CommitSlice,
    private val write: (CommitSlice) -> Unit,
    private val export: suspend (onProgress: (Int?) -> Unit) -> Either<EditError, StagedEdit>,
    private val discard: suspend (StagedEdit) -> Unit,
    private val afterExport: () -> Unit = {},
) {
    private var work: Job? = null
    private var exportCancellable = false

    val stage: EditorCommitStage get() = read().stage

    private fun update(change: (CommitSlice) -> CommitSlice) = write(change(read()))

    private fun stage(stage: EditorCommitStage) = update { it.copy(stage = stage) }

    fun restore() {
        val id = saved.get<String>(COMMIT_ID)?.let { OperationId.create(it).getOrNull() } ?: return
        val mode = EditCommitMode.entries.firstOrNull { it.name == saved.get<String>(COMMIT_MODE) } ?: return
        stage(EditorCommitStage.Committing(mode, id))
        work = scope.launch { observe(mode, id) }
    }

    fun choose() {
        if (stage == EditorCommitStage.None) stage(EditorCommitStage.Choosing)
    }

    fun chooseCopy() {
        if (stage == EditorCommitStage.Choosing) begin(EditCommitMode.SAVE_COPY)
    }

    fun chooseReplace(allowed: Boolean) {
        val item = item() ?: return
        if (stage != EditorCommitStage.Choosing || !allowed) return
        stage(EditorCommitStage.RequestingConsent)
        work = scope.launch {
            coordinator.writeConsent(item.key).fold(
                { failure -> fail(EditCommitMode.REPLACE, EditorFailure.Commit(failure)) },
                { sender -> stage(EditorCommitStage.AwaitingConsent(sender)) },
            )
        }
    }

    fun takeConsent(): IntentSender? {
        val current = stage as? EditorCommitStage.AwaitingConsent ?: return null
        if (current.launched) return null
        stage(EditorCommitStage.AwaitingConsent(current.sender, launched = true))
        return current.sender
    }

    fun consentResult(approved: Boolean) {
        if (stage !is EditorCommitStage.AwaitingConsent) return
        if (approved) begin(EditCommitMode.REPLACE)
        else update { it.copy(stage = EditorCommitStage.None, message = EditorMessage.CONSENT_DENIED) }
    }

    fun consentLaunchFailed() {
        if (stage !is EditorCommitStage.AwaitingConsent) return
        update { it.copy(stage = EditorCommitStage.None, message = EditorMessage.CONSENT_UNAVAILABLE) }
    }

    private fun begin(mode: EditCommitMode) {
        val item = item() ?: return
        stage(EditorCommitStage.Exporting(mode))
        exportCancellable = true
        work = scope.launch {
            var staged: StagedEdit? = null
            var handedOff = false
            try {
                val outcome = try {
                    export { percent -> scope.launch { progress(mode, percent) } }
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    exportStopped(mode)
                    return@launch
                }
                val exported = outcome.fold({ error ->
                    fail(mode, EditorFailure.Export(error.failure, error.requiredBytes, error.availableBytes))
                    return@launch
                }, { it })
                staged = exported
                currentCoroutineContext().ensureActive()
                exportCancellable = false
                val request = EditCommitRequest(item, mode, exported.file, exported.mimeType, exported.extension,
                    exported.bytes, exported.sha256)
                val id = withContext(NonCancellable) { coordinator.commit(request) }.fold({ failure ->
                    fail(mode, EditorFailure.Commit(failure))
                    return@launch
                }, { it })
                handedOff = true
                saved[COMMIT_ID] = id.value
                saved[COMMIT_MODE] = mode.name
                stage(EditorCommitStage.Committing(mode, id))
                observe(mode, id)
            } finally {
                exportCancellable = false
                val leftover = staged
                if (leftover != null && !handedOff) withContext(NonCancellable) { discard(leftover) }
                if (!handedOff) afterExport()
            }
        }
    }

    private fun exportStopped(mode: EditCommitMode) {
        val current = stage as? EditorCommitStage.Exporting ?: return
        if (current.mode == mode) update { it.copy(stage = EditorCommitStage.None, message = EditorMessage.EXPORT_CANCELLED) }
    }

    private fun progress(mode: EditCommitMode, percent: Int?) {
        val current = stage as? EditorCommitStage.Exporting ?: return
        val value = percent?.coerceIn(0, 100)
        if (current.mode == mode && current.percent != value) stage(EditorCommitStage.Exporting(mode, value))
    }

    private suspend fun observe(mode: EditCommitMode, id: OperationId) {
        val commit = coordinator.observe(id).first { it == null || it.terminal || it.phase == EditCommitPhase.NEEDS_RESTORE }
        saved.remove<String>(COMMIT_ID)
        saved.remove<String>(COMMIT_MODE)
        when {
            commit == null -> fail(mode, EditorFailure.Lost)
            commit.phase == EditCommitPhase.DONE -> {
                coordinator.acknowledge(id)
                update { it.copy(exit = EditorExit(EditorResult(mode, commit.result))) }
                return
            }
            commit.phase == EditCommitPhase.NEEDS_RESTORE || !commit.originalKept -> {
                fail(mode, EditorFailure.Commit(commit.failure ?: EditCommitFailure.INTERRUPTED), originalKept = false)
                return
            }
            else -> {
                coordinator.acknowledge(id)
                fail(mode, EditorFailure.Commit(commit.failure ?: EditCommitFailure.PROVIDER_FAILED))
            }
        }
        afterExport()
    }

    private fun fail(mode: EditCommitMode, failure: EditorFailure, originalKept: Boolean = true) {
        stage(EditorCommitStage.Failed(mode, failure, originalKept))
    }

    fun failBeforeChoice(failure: EditorFailure) {
        if (stage == EditorCommitStage.None) fail(EditCommitMode.SAVE_COPY, failure)
    }

    fun cancelExport() {
        if (stage !is EditorCommitStage.Exporting || !exportCancellable) return
        exportCancellable = false
        work?.cancel()
        stage(EditorCommitStage.None)
    }

    fun dismiss() {
        when (val current = stage) {
            EditorCommitStage.Choosing -> stage(EditorCommitStage.None)
            is EditorCommitStage.Failed -> update {
                if (current.originalKept) it.copy(stage = EditorCommitStage.None) else it.copy(exit = EditorExit(null))
            }
            else -> Unit
        }
    }

    fun messageShown() = update { it.copy(message = null) }

    fun close() = update { it.copy(exit = EditorExit(null)) }

    fun back(): Boolean {
        when (stage) {
            EditorCommitStage.None -> return false
            is EditorCommitStage.Exporting -> cancelExport()
            EditorCommitStage.Choosing, is EditorCommitStage.Failed -> dismiss()
            else -> Unit
        }
        return true
    }

    private companion object {
        const val COMMIT_ID = "editor.commit.id"
        const val COMMIT_MODE = "editor.commit.mode"
    }
}
