package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.libraryTile
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.EditCommitRequest
import com.mudlej.mjgallery.library.MutationCoordinator
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.StagedEdit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CommitSlice(
    val stage: EditorCommitStage,
    val message: EditorMessage?,
    val exit: EditorExit?,
    val location: ReplaceLocation = ReplaceLocation.NONE,
    val metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP,
    val replace: ReplaceOffer = ReplaceOffer.Checking,
)

internal class EditCommitFlow(
    private val scope: CoroutineScope,
    private val saved: SavedStateHandle,
    private val coordinator: EditCommitCoordinator,
    mutations: MutationCoordinator,
    private val item: () -> EditSubject?,
    private val outputMimeType: () -> String?,
    private val read: () -> CommitSlice,
    private val write: (CommitSlice) -> Unit,
    private val export: suspend (metadata: EditMetadataPolicy, onProgress: (Int?) -> Unit) -> Either<EditError, StagedEdit>,
    private val discard: suspend (StagedEdit) -> Unit,
    private val afterExport: () -> Unit = {},
    private val jpegOffer: (EditFailure) -> Boolean = { false },
    private val awaitReady: suspend () -> Unit = {},
) {
    private var latest: Job? = null
    private var cancellable: Job? = null
    private var offering: Job? = null
    private val trash = OriginalTrash(scope, saved, mutations, { item()?.libraryTile }, { read().stage }, ::stage) { result ->
        update { it.copy(exit = EditorExit(result)) }
    }

    val stage: EditorCommitStage get() = read().stage

    private fun update(change: (CommitSlice) -> CommitSlice) = write(change(read()))

    private fun stage(stage: EditorCommitStage) = update { it.copy(stage = stage) }

    fun restore() {
        if (trash.restore()) return
        val offered = EditFailure.entries.firstOrNull { it.name == saved.get<String>(JPEG_OFFER) }
        val offeredMode = EditCommitMode.entries.firstOrNull { it.name == saved.get<String>(JPEG_OFFER_MODE) }
        val mode = EditCommitMode.entries.firstOrNull { it.name == saved.get<String>(COMMIT_MODE) }
        val metadata = EditMetadataPolicy.entries.firstOrNull { it.name == saved.get<String>(METADATA) } ?: EditMetadataPolicy.KEEP
        if (offered != null && offeredMode != null) {
            val offeredMetadata = EditMetadataPolicy.entries.firstOrNull { it.name == saved.get<String>(JPEG_OFFER_METADATA) }
                ?: EditMetadataPolicy.KEEP
            update { it.copy(stage = EditorCommitStage.Failed(offeredMode, EditorFailure.Export(offered, jpeg = true)), metadata = offeredMetadata) }
            return
        }
        if (saved.get<Boolean>(CONSENT) == true) {
            update { it.copy(stage = EditorCommitStage.ConsentPending, metadata = metadata) }
            return
        }
        val id = saved.get<String>(COMMIT_ID)?.let { OperationId.create(it).getOrNull() } ?: return
        if (mode == null) return
        update { it.copy(stage = EditorCommitStage.Committing(mode, id), metadata = metadata) }
        scope.launch { observe(mode, id, restored = true) }
    }

    fun choose(metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP) {
        if (stage != EditorCommitStage.None) return
        val item = item() ?: return
        val output = outputMimeType() ?: return
        update { it.copy(stage = EditorCommitStage.Choosing, location = ReplaceLocation.NONE, metadata = metadata,
            replace = ReplaceOffer.Checking) }
        offering?.cancel()
        val tile = when (item) {
            is EditSubject.Library -> item.tile
            is EditSubject.Imported -> {
                update { it.copy(replace = ReplaceOffer.CopyOnly) }
                return
            }
        }
        offering = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val offer = coordinator.replaceMode(tile, output).fold({ ReplaceOffer.Unavailable(it) }, { ReplaceOffer.Available(it) })
            if (stage == EditorCommitStage.Choosing) update { it.copy(replace = offer) }
        }
    }

    fun setMetadata(policy: EditMetadataPolicy) {
        if (stage == EditorCommitStage.Choosing) update { it.copy(metadata = policy) }
    }

    fun chooseCopy() {
        if (stage == EditorCommitStage.Choosing) begin(EditCommitMode.SAVE_COPY, read().metadata)
    }

    fun chooseReplace(locationGranted: Boolean) {
        if (stage != EditorCommitStage.Choosing || read().replace !is ReplaceOffer.Available) return
        if (locationGranted) replace() else update { it.copy(location = ReplaceLocation.REQUESTED) }
    }

    private fun replace() {
        when ((read().replace as? ReplaceOffer.Available)?.mode) {
            EditCommitMode.REPLACE -> requestConsent()
            EditCommitMode.CONVERT -> begin(EditCommitMode.CONVERT, read().metadata)
            else -> Unit
        }
    }

    fun takeLocationRequest(): Boolean {
        if (stage != EditorCommitStage.Choosing || read().location != ReplaceLocation.REQUESTED) return false
        update { it.copy(location = ReplaceLocation.WAITING) }
        return true
    }

    fun locationResult(granted: Boolean) {
        if (stage != EditorCommitStage.Choosing || read().location != ReplaceLocation.WAITING) return
        if (granted) {
            update { it.copy(location = ReplaceLocation.NONE) }
            replace()
        } else update { it.copy(location = ReplaceLocation.DENIED) }
    }

    private fun requestConsent() {
        val item = item()?.libraryTile ?: return
        update { it.copy(stage = EditorCommitStage.RequestingConsent, location = ReplaceLocation.NONE) }
        scope.launch {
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
        saved[CONSENT] = true
        saved[COMMIT_MODE] = EditCommitMode.REPLACE.name
        saved[METADATA] = read().metadata.name
        return current.sender
    }

    fun consentResult(approved: Boolean) {
        val current = stage
        if (current !is EditorCommitStage.AwaitingConsent && current != EditorCommitStage.ConsentPending) return
        saved.remove<Boolean>(CONSENT)
        val mode = EditCommitMode.entries.firstOrNull { it.name == saved.get<String>(COMMIT_MODE) } ?: EditCommitMode.REPLACE
        if (approved) begin(mode, read().metadata)
        else update { it.copy(stage = EditorCommitStage.None, message = EditorMessage.CONSENT_DENIED) }
    }

    fun consentLaunchFailed() {
        if (stage !is EditorCommitStage.AwaitingConsent) return
        saved.remove<Boolean>(CONSENT)
        update { it.copy(stage = EditorCommitStage.None, message = EditorMessage.CONSENT_UNAVAILABLE) }
    }

    private fun begin(mode: EditCommitMode, metadata: EditMetadataPolicy) {
        val previous = latest
        update { it.copy(stage = EditorCommitStage.Exporting(mode), location = ReplaceLocation.NONE, metadata = metadata) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = currentCoroutineContext().job
            var staged: StagedEdit? = null
            var handedOff = false
            try {
                withContext(NonCancellable) { previous?.join() }
                awaitReady()
                currentCoroutineContext().ensureActive()
                val item = item() ?: run {
                    fail(mode, EditorFailure.Export(EditFailure.UNREADABLE))
                    return@launch
                }
                val outcome = try {
                    export(metadata) { percent -> scope.launch { progress(mode, percent) } }
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (latest === self) exportStopped(mode)
                    return@launch
                }
                val exported = outcome.fold({ error ->
                    fail(mode, EditorFailure.Export(error.failure, error.requiredBytes, error.availableBytes, jpegOffer(error.failure)))
                    return@launch
                }, { it })
                staged = exported
                if (exported.metadata != metadata) {
                    fail(mode, EditorFailure.Export(EditFailure.VERIFY_FAILED))
                    return@launch
                }
                currentCoroutineContext().ensureActive()
                if (cancellable === self) cancellable = null
                stage(EditorCommitStage.Saving(mode))
                val request = EditCommitRequest(item, mode, exported.file, exported.mimeType, exported.extension,
                    exported.bytes, exported.sha256, metadata)
                val id = withContext(NonCancellable) { coordinator.commit(request) }.fold({ failure ->
                    fail(mode, EditorFailure.Commit(failure))
                    return@launch
                }, { it })
                handedOff = true
                saved[COMMIT_ID] = id.value
                saved[COMMIT_MODE] = mode.name
                saved[METADATA] = metadata.name
                stage(EditorCommitStage.Committing(mode, id))
                observe(mode, id, restored = false)
            } finally {
                if (cancellable === self) cancellable = null
                val leftover = staged
                if (leftover != null && !handedOff) withContext(NonCancellable) { discard(leftover) }
                if (!handedOff && latest === self) afterExport()
            }
        }
        latest = job
        cancellable = job
        job.start()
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

    private suspend fun observe(mode: EditCommitMode, id: OperationId, restored: Boolean) {
        val commit = coordinator.observe(id).first { it == null || it.terminal || it.phase == EditCommitPhase.NEEDS_RESTORE }
        val converted = commit?.result?.takeIf { mode == EditCommitMode.CONVERT && commit.phase == EditCommitPhase.DONE }
        if (converted != null) if (restored) trash.found(converted) else trash.start(converted)
        saved.remove<String>(COMMIT_ID)
        saved.remove<String>(COMMIT_MODE)
        saved.remove<String>(METADATA)
        when {
            commit == null -> fail(mode, EditorFailure.Lost)
            commit.phase == EditCommitPhase.DONE -> {
                coordinator.acknowledge(id)
                if (converted == null) update { it.copy(exit = EditorExit(EditorResult(mode, commit.result))) }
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
        if (failure is EditorFailure.Export && failure.jpeg) {
            saved[JPEG_OFFER] = failure.failure.name
            saved[JPEG_OFFER_MODE] = mode.name
            saved[JPEG_OFFER_METADATA] = read().metadata.name
        }
        stage(EditorCommitStage.Failed(mode, failure, originalKept))
    }

    fun takeJpegOffer(): Boolean {
        val current = stage as? EditorCommitStage.Failed ?: return false
        if ((current.failure as? EditorFailure.Export)?.jpeg != true) return false
        clearJpegOffer()
        stage(EditorCommitStage.None)
        return true
    }

    private fun clearJpegOffer() {
        saved.remove<String>(JPEG_OFFER)
        saved.remove<String>(JPEG_OFFER_MODE)
        saved.remove<String>(JPEG_OFFER_METADATA)
    }

    fun failBeforeChoice(failure: EditorFailure) {
        if (stage == EditorCommitStage.None) fail(EditCommitMode.SAVE_COPY, failure)
    }

    fun cancelExport() {
        if (stage !is EditorCommitStage.Exporting) return
        val job = cancellable ?: return
        cancellable = null
        job.cancel()
        stage(EditorCommitStage.None)
    }

    fun dismiss() {
        when (val current = stage) {
            EditorCommitStage.Choosing -> update { it.copy(stage = EditorCommitStage.None, location = ReplaceLocation.NONE) }
            is EditorCommitStage.Failed -> {
                clearJpegOffer()
                update { if (current.originalKept) it.copy(stage = EditorCommitStage.None) else it.copy(exit = EditorExit(null)) }
            }
            is EditorCommitStage.Kept -> trash.dismiss()
            else -> Unit
        }
    }

    fun takeTrashConsent(): IntentSender? = trash.takeConsent()

    fun trashResult(approved: Boolean) = trash.consentResult(approved)

    fun trashLaunchFailed() = trash.launchFailed()

    fun trashOriginal() = trash.again()

    fun messageShown() = update { it.copy(message = null) }

    fun close() = update { it.copy(exit = EditorExit(null)) }

    fun back(): Boolean {
        when (stage) {
            EditorCommitStage.None -> return false
            is EditorCommitStage.Exporting -> cancelExport()
            EditorCommitStage.ConsentPending -> {
                saved.remove<Boolean>(CONSENT)
                stage(EditorCommitStage.None)
            }
            EditorCommitStage.Choosing, is EditorCommitStage.Failed, is EditorCommitStage.Kept -> dismiss()
            else -> Unit
        }
        return true
    }

    private companion object {
        const val COMMIT_ID = "editor.commit.id"
        const val COMMIT_MODE = "editor.commit.mode"
        const val CONSENT = "editor.commit.consent"
        const val METADATA = "editor.commit.metadata"
        const val JPEG_OFFER = "editor.commit.jpegOffer"
        const val JPEG_OFFER_MODE = "editor.commit.jpegOfferMode"
        const val JPEG_OFFER_METADATA = "editor.commit.jpegOfferMetadata"
    }
}
