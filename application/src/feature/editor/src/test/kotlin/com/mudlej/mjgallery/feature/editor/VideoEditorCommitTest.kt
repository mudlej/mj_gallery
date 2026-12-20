package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import arrow.core.left
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.VideoEdit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoEditorCommitTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeVideoEngine()
    private val coordinator = FakeCoordinator()
    private val models = Models()
    private val item = videoTile()
    private val id = operation()
    private val result = tile(99).key

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun edited(saved: SavedStateHandle = SavedStateHandle()) = models.video(engine, coordinator, saved).apply {
        open(item)
        idle()
        setStart(2_000)
        commitTrim()
    }

    private fun VideoEditorViewModel.choosing() {
        requestSave()
        idle()
        assertEquals(EditorCommitStage.Choosing, state.value.commit)
    }

    private fun commit(mode: EditCommitMode, phase: EditCommitPhase, failure: EditCommitFailure? = null, kept: Boolean = true) =
        EditCommit(id, mode, phase, item.key, item.displayName, result.takeIf { phase == EditCommitPhase.DONE }, failure, kept)

    @Test fun `the plan's warnings are asked for before the sheet opens`() {
        val model = models.video(engine, coordinator).apply { open(item) }
        idle()
        model.requestSave()
        assertTrue(engine.warningRequests.isEmpty())
        engine.source = videoSource(mime = "video/quicktime", warnings = setOf(EditWarning.LOCATION_NOT_READABLE))
        val converted = models.video(engine, coordinator).apply { open(item) }
        idle()
        engine.warningsResult = setOf(EditWarning.FORMAT_CONVERSION, EditWarning.HDR_NOT_KEPT).let { arrow.core.Either.Right(it) }
        engine.warningsGate = CompletableDeferred()
        converted.setMuted(true)
        converted.requestSave()
        idle()
        assertTrue(converted.state.value.preparingSave)
        assertEquals(EditorCommitStage.None, converted.state.value.commit)
        converted.requestSave()
        engine.warningsGate?.complete(Unit)
        idle()
        assertEquals(1, engine.warningRequests.size)
        assertEquals(VideoEdit(0, 10_000, muted = true), engine.warningRequests.single().video)
        assertEquals(EditorCommitStage.Choosing, converted.state.value.commit)
        assertFalse(converted.state.value.preparingSave)
        assertEquals(setOf(EditWarning.FORMAT_CONVERSION, EditWarning.HDR_NOT_KEPT), converted.state.value.warnings)
        assertTrue(engine.exports.isEmpty() && coordinator.consents.isEmpty())
    }

    @Test fun `a warnings failure is reported and nothing is exported`() {
        engine.warningsResult = EditError(EditFailure.UNREADABLE).left()
        val model = edited()
        model.requestSave()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.UNREADABLE)),
            model.state.value.commit)
        model.dismissCommit()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertTrue(engine.exports.isEmpty() && "suspend" !in engine.events)
    }

    @Test fun `save as copy suspends the preview, reports progress, commits and closes without resuming`() {
        val gate = CompletableDeferred<Unit>()
        engine.exportGate = gate
        engine.progressBeforeGate = listOf(null, 12, 140)
        engine.progressAfterGate = listOf(100)
        val model = edited()
        model.choosing()
        model.chooseCopy()
        idle()
        assertEquals(listOf("warnings", "suspend", "export"), engine.events)
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY, 100), model.state.value.commit)
        assertTrue(model.state.value.busy)
        gate.complete(Unit)
        idle()
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), model.state.value.commit)
        assertEquals(VideoEdit(2_000, 10_000), engine.exports.single().video)
        val request = coordinator.requests.single()
        assertEquals(EditCommitMode.SAVE_COPY, request.mode)
        assertEquals(videoStaged().file, request.staged)
        assertEquals("video/mp4", request.mimeType)
        coordinator.progress(id).value = commit(EditCommitMode.SAVE_COPY, EditCommitPhase.DONE)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.SAVE_COPY, result)), model.state.value.exit)
        assertFalse("resume" in engine.events)
        assertTrue(engine.discarded.isEmpty())
    }

    @Test fun `progress is indeterminate until known and clamped to a percentage`() {
        engine.exportGate = CompletableDeferred()
        engine.progressBeforeGate = listOf(null)
        val model = edited()
        model.choosing()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY, null), model.state.value.commit)
        engine.exportGate = CompletableDeferred()
        engine.progressBeforeGate = listOf(37, -4)
        val other = edited()
        other.choosing()
        other.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY, 0), other.state.value.commit)
    }

    @Test fun `an export failure resumes the preview and maps the failure`() {
        engine.exportResult = EditError(EditFailure.NO_SPACE, 900, 100).left()
        val model = edited()
        model.choosing()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.NO_SPACE, 900, 100)),
            model.state.value.commit)
        assertEquals(listOf("warnings", "suspend", "export", "resume"), engine.events)
        assertTrue(coordinator.requests.isEmpty())
        model.dismissCommit()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertNull(model.state.value.exit)
    }

    @Test fun `cancel stays available until the commit starts and resumes the preview once the export stops`() {
        val gate = CompletableDeferred<Unit>()
        engine.exportGate = gate
        engine.exportIgnoresCancel = true
        val model = edited()
        model.choosing()
        model.chooseCopy()
        idle()
        model.back()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertFalse("resume" in engine.events)
        gate.complete(Unit)
        idle()
        assertEquals(listOf("warnings", "suspend", "export", "resume"), engine.events)
        assertEquals(listOf(videoStaged()), engine.discarded)
        assertTrue(coordinator.requests.isEmpty())
        engine.exportGate = null
        engine.exportIgnoresCancel = false
        model.choosing()
        model.chooseCopy()
        idle()
        model.cancelExport()
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), model.state.value.commit)
    }

    @Test fun `a refused or failed commit resumes the preview`() {
        coordinator.commitResult = EditCommitFailure.BUSY.left()
        val model = edited()
        model.choosing(); model.chooseCopy(); idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Commit(EditCommitFailure.BUSY)),
            model.state.value.commit)
        assertEquals(listOf(videoStaged()), engine.discarded)
        assertEquals(1, engine.events.count { it == "resume" })
        coordinator.commitResult = arrow.core.Either.Right(id)
        model.dismissCommit()
        model.choosing(); model.chooseCopy(); idle()
        coordinator.progress(id).value = commit(EditCommitMode.SAVE_COPY, EditCommitPhase.FAILED, EditCommitFailure.PROVIDER_FAILED)
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Commit(EditCommitFailure.PROVIDER_FAILED)),
            model.state.value.commit)
        assertEquals(2, engine.events.count { it == "resume" })
    }

    @Test fun `replace converts a source MediaStore lists in another format and asks Android first only for MP4`() {
        val converted = models.video(engine, coordinator).apply { open(videoTile(mime = "video/x-matroska")); idle(); setStart(2_000); commitTrim() }
        converted.choosing()
        assertEquals(ReplaceOffer.Available(EditCommitMode.CONVERT), converted.state.value.replace)
        converted.chooseReplace()
        idle()
        assertTrue(coordinator.consents.isEmpty())
        assertEquals(EditCommitMode.CONVERT, coordinator.requests.single().mode)
        coordinator.requests.clear()
        engine.events.clear()
        val model = edited()
        model.choosing()
        model.chooseReplace()
        idle()
        assertEquals(listOf(item.key), coordinator.consents)
        assertFalse("suspend" in engine.events)
        assertSame(SENDER, model.takeConsent())
        model.consentResult(true)
        idle()
        assertEquals(EditCommitMode.REPLACE, coordinator.requests.single().mode)
        coordinator.progress(id).value = commit(EditCommitMode.REPLACE, EditCommitPhase.DONE)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.REPLACE, result)), model.state.value.exit)
    }

    @Test fun `replace follows the format the plan writes, not a fixed MP4`() {
        engine.outputMimeType = "video/webm"
        val kept = models.video(engine, coordinator).apply { open(videoTile(mime = "video/webm")); idle(); setStart(2_000); commitTrim() }
        kept.choosing()
        assertEquals(ReplaceOffer.Available(EditCommitMode.REPLACE), kept.state.value.replace)
        assertEquals("video/webm", kept.state.value.output?.mimeType)
        kept.dismissCommit()
        engine.outputMimeType = "video/mp4"
        val converted = models.video(engine, coordinator).apply { open(videoTile(mime = "video/webm")); idle(); setStart(2_000); commitTrim() }
        converted.choosing()
        assertEquals(ReplaceOffer.Available(EditCommitMode.CONVERT), converted.state.value.replace)
    }

    @Test fun `after allowing location access the open sheet asks for the warnings again`() {
        engine.source = videoSource(warnings = setOf(EditWarning.LOCATION_NOT_READABLE))
        engine.warningsResult = arrow.core.Either.Right(setOf(EditWarning.LOCATION_NOT_READABLE))
        val model = edited()
        model.choosing()
        assertEquals(setOf(EditWarning.LOCATION_NOT_READABLE), model.state.value.warnings)
        engine.warningsResult = arrow.core.Either.Right(emptySet())
        model.locationAccessChanged()
        idle()
        assertTrue(model.state.value.warnings.isEmpty())
        assertEquals(EditorCommitStage.Choosing, model.state.value.commit)
        assertEquals(2, engine.warningRequests.size)
    }

    @Test fun `a restored consent approved before the video session opens waits and then replaces`() {
        val saved = SavedStateHandle()
        val first = edited(saved)
        first.choosing()
        first.chooseReplace()
        idle()
        assertSame(SENDER, first.takeConsent())
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val second = models.video(engine, coordinator, restored)
        assertEquals(EditorCommitStage.ConsentPending, second.state.value.commit)
        second.consentResult(true)
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.REPLACE), second.state.value.commit)
        idle()
        assertTrue(coordinator.requests.isEmpty())
        second.open(item)
        idle()
        assertEquals(EditCommitMode.REPLACE, coordinator.requests.single().mode)
        assertEquals(VideoEdit(2_000, 10_000), engine.exports.single().video)
    }

    @Test fun `close asks before discarding a changed video`() {
        val model = edited()
        model.back()
        assertTrue(model.state.value.confirmingDiscard)
        model.back()
        assertFalse(model.state.value.confirmingDiscard)
        model.requestClose()
        model.confirmDiscard()
        assertEquals(EditorExit(null), model.state.value.exit)
    }

    @Test fun `an export cancelled from the notification ends the dialog, resumes the preview and commits nothing`() {
        engine.exportCancelledOutside = true
        engine.progressBeforeGate = listOf(40)
        val model = edited()
        model.choosing()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertEquals(EditorMessage.EXPORT_CANCELLED, model.state.value.message)
        assertFalse(model.state.value.busy)
        assertEquals(listOf("warnings", "suspend", "export", "resume"), engine.events)
        assertTrue(coordinator.requests.isEmpty() && engine.discarded.isEmpty())
        assertNull(model.state.value.exit)
        model.messageShown()
        assertTrue(model.state.value.canSave)
    }

    @Test fun `a user cancel still behaves as before and says nothing`() {
        engine.exportGate = CompletableDeferred()
        val model = edited()
        model.choosing()
        model.chooseCopy()
        idle()
        model.cancelExport()
        idle()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertNull(model.state.value.message)
        assertEquals(listOf("warnings", "suspend", "export", "resume"), engine.events)
        assertTrue(coordinator.requests.isEmpty())
    }

    @Test fun `stopping the host during an export keeps the export running and still delivers the result`() {
        val gate = CompletableDeferred<Unit>()
        engine.exportGate = gate
        engine.progressBeforeGate = listOf(30)
        val model = edited()
        model.choosing()
        model.chooseCopy()
        idle()
        model.hostStopped()
        idle()
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY, 30), model.state.value.commit)
        gate.complete(Unit)
        idle()
        coordinator.progress(id).value = commit(EditCommitMode.SAVE_COPY, EditCommitPhase.DONE)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.SAVE_COPY, result)), model.state.value.exit)
        assertFalse("resume" in engine.events)
    }

    @Test fun `the editor is locked while the save warnings load and Back cancels them`() {
        val gate = CompletableDeferred<Unit>()
        engine.warningsGate = gate
        val model = edited()
        val before = model.state.value.recipe
        model.requestSave()
        idle()
        assertTrue(model.state.value.preparingSave && model.state.value.busy)
        model.setStart(5_000); model.stepEnd(-1); model.setMuted(true); model.rotateRight(); model.undo(); model.reset()
        model.startAtPlayhead()
        model.requestClose()
        assertEquals(before, model.state.value.recipe)
        assertNull(model.state.value.exit)
        model.back()
        idle()
        assertFalse(model.state.value.preparingSave)
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        engine.warningsGate = null
        model.setMuted(true)
        model.choosing()
        model.chooseCopy()
        idle()
        assertEquals(engine.warningRequests.last(), engine.exports.single())
        assertEquals(VideoEdit(2_000, 10_000, muted = true), engine.exports.single().video)
    }

    @Test fun `a quick second save after a cancel is cancellable and the preview stays suspended for it`() {
        val first = CompletableDeferred<Unit>()
        engine.exportGate = first
        engine.exportIgnoresCancel = true
        val model = edited()
        model.choosing(); model.chooseCopy(); idle()
        model.cancelExport()
        val second = CompletableDeferred<Unit>()
        engine.exportGate = second
        engine.exportIgnoresCancel = false
        model.choosing(); model.chooseCopy(); idle()
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY), model.state.value.commit)
        first.complete(Unit)
        idle()
        assertEquals(listOf(videoStaged()), engine.discarded)
        assertEquals(listOf("warnings", "suspend", "export", "warnings", "suspend", "export"), engine.events)
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY), model.state.value.commit)
        model.cancelExport()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        idle()
        assertEquals("resume", engine.events.last())
        assertEquals(1, engine.events.count { it == "resume" })
        assertTrue(coordinator.requests.isEmpty())
    }

    @Test fun `video Replace also needs location access, and a refusal leaves only the copy`() {
        val model = edited()
        model.choosing()
        model.chooseReplace(locationGranted = false)
        assertTrue(model.takeLocationRequest())
        model.locationResult(false)
        idle()
        assertEquals(ReplaceLocation.DENIED, model.state.value.replaceLocation)
        assertTrue(coordinator.consents.isEmpty())
        model.chooseReplace(locationGranted = false)
        assertTrue(model.takeLocationRequest())
        model.locationResult(true)
        idle()
        assertEquals(listOf(item.key), coordinator.consents)
        assertFalse("suspend" in engine.events)
    }
}
