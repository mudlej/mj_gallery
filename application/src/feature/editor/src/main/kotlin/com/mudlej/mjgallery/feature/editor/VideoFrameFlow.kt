package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.EditCommitRequest
import com.mudlej.mjgallery.library.EditFrameOutput
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.StagedFrame
import com.mudlej.mjgallery.media.edit.VideoEditEngine
import com.mudlej.mjgallery.media.edit.VideoEditSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class VideoFrameFlow(
    private val scope: CoroutineScope,
    private val saved: SavedStateHandle,
    private val engine: VideoEditEngine,
    private val coordinator: EditCommitCoordinator,
    private val item: () -> EditSubject?,
    private val recipe: () -> EditRecipe?,
    private val session: () -> VideoEditSession?,
    private val update: (saving: Boolean, message: EditorMessage?) -> Unit,
) {
    private var job: Job? = null
    private var handedOff = false
    private var committing = false

    fun restore() {
        val id = saved.get<String>(COMMIT_ID)?.let { OperationId.create(it).getOrNull() }
        if (id != null) {
            update(true, null)
            job = scope.launch { observe(id, saved.get<Boolean>(HDR) == true) }
        } else if (saved.get<Boolean>(EXPORTING) == true) {
            saved.remove<Boolean>(EXPORTING)
            update(false, EditorMessage.FRAME_FAILED)
        }
    }

    fun save() {
        if (job?.isActive == true) return
        val subject = item() ?: return
        val edit = recipe() ?: return
        val preview = session() ?: return
        handedOff = false
        committing = false
        saved[EXPORTING] = true
        update(true, null)
        job = scope.launch {
            var staged: StagedFrame? = null
            try {
                val frameUs = preview.shownFrameUs() ?: return@launch finish(EditorMessage.FRAME_FAILED)
                val frame = engine.exportFrame(subject, edit, frameUs).fold({ return@launch finish(EditorMessage.FRAME_FAILED) }, { it })
                staged = frame
                val file = frame.staged
                val request = EditCommitRequest(subject, EditCommitMode.SAVE_COPY, file.file, file.mimeType, file.extension, file.bytes,
                    file.sha256, EditMetadataPolicy.KEEP, EditFrameOutput(frame.name, frame.date?.absoluteMillis))
                committing = true
                val id = withContext(NonCancellable) { coordinator.commit(request) }
                    .fold({ committing = false; return@launch finish(EditorMessage.FRAME_FAILED) }, { it })
                handedOff = true
                committing = false
                saved[COMMIT_ID] = id.value
                saved[HDR] = frame.hdr
                saved.remove<Boolean>(EXPORTING)
                observe(id, frame.hdr)
            } finally {
                committing = false
                val leftover = staged
                if (leftover != null && !handedOff) withContext(NonCancellable) { engine.discard(leftover.staged) }
            }
        }
    }

    fun cancel(): Boolean {
        if (job?.isActive != true || handedOff || committing) return false
        job?.cancel()
        saved.remove<Boolean>(EXPORTING)
        update(false, null)
        return true
    }

    private suspend fun observe(id: OperationId, hdr: Boolean) {
        val commit = coordinator.observe(id).first { it == null || it.terminal }
        if (commit != null) coordinator.acknowledge(id)
        saved.remove<String>(COMMIT_ID)
        saved.remove<Boolean>(HDR)
        finish(when {
            commit?.phase != EditCommitPhase.DONE -> EditorMessage.FRAME_FAILED
            hdr -> EditorMessage.FRAME_SAVED_HDR
            else -> EditorMessage.FRAME_SAVED
        })
    }

    private fun finish(message: EditorMessage) {
        saved.remove<Boolean>(EXPORTING)
        update(false, message)
    }

    private companion object {
        const val COMMIT_ID = "video.frame.id"
        const val HDR = "video.frame.hdr"
        const val EXPORTING = "video.frame.exporting"
    }
}
