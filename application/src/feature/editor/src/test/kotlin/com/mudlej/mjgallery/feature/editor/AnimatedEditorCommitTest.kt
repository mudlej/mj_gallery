package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.GIF_MIME_TYPE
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AnimatedEditorCommitTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeAnimatedEngine()
    private val coordinator = FakeCoordinator()
    private val models = Models()
    private val item = gifTile()
    private val id = operation()
    private val result = tile(99, GIF_MIME_TYPE).key

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun edited(saved: SavedStateHandle = SavedStateHandle()) = models.animated(engine, coordinator, saved).apply {
        open(item)
        idle()
        stepStart(1)
        commitTrim()
    }

    private fun AnimatedEditorViewModel.choosing() {
        requestSave()
        idle()
        assertEquals(EditorCommitStage.Choosing, state.value.commit)
    }

    private fun commit(mode: EditCommitMode, phase: EditCommitPhase) =
        EditCommit(id, mode, phase, item.key, item.displayName, result.takeIf { phase == EditCommitPhase.DONE }, null, true)

    @Test fun `an untrimmed GIF cannot be saved and asks the engine nothing`() {
        val model = models.animated(engine, coordinator).apply { open(item) }
        idle()
        model.requestSave()
        idle()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertEquals(listOf("open"), engine.events)
    }

    @Test fun `the plan's named losses are on the sheet before it opens and Replace original is in place`() {
        engine.warningsResult = setOf(EditWarning.COLOURS_REDUCED, EditWarning.EXTRA_BLOCKS_NOT_KEPT).right()
        val model = edited()
        model.choosing()
        assertEquals(listOf(1..5), engine.warningRequests)
        assertEquals(setOf(EditWarning.COLOURS_REDUCED, EditWarning.EXTRA_BLOCKS_NOT_KEPT), model.state.value.warnings)
        assertEquals(ReplaceOffer.Available(EditCommitMode.REPLACE), model.state.value.replace)
        assertEquals(EditMetadataPolicy.KEEP, model.state.value.metadata)
        assertTrue(engine.exports.isEmpty())
    }

    @Test fun `a warnings failure is reported and nothing is exported`() {
        engine.warningsResult = EditError(EditFailure.SOURCE_CHANGED).left()
        val model = edited()
        model.requestSave()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.SOURCE_CHANGED)),
            model.state.value.commit)
        assertTrue(engine.exports.isEmpty())
    }

    @Test fun `save as copy exports the planned frames, commits a GIF and closes with the result`() {
        val gate = CompletableDeferred<Unit>()
        engine.exportGate = gate
        val model = edited()
        model.choosing()
        model.setMetadata(EditMetadataPolicy.REMOVE)
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.SAVE_COPY), model.state.value.commit)
        assertTrue(model.state.value.busy)
        model.stepStart(1)
        model.undo()
        assertEquals(TrimSpan(100, 550), model.state.value.trim)
        assertTrue(engine.sessions.last().pauses > 0)
        gate.complete(Unit)
        idle()
        assertEquals(listOf(1..5 to EditMetadataPolicy.REMOVE), engine.exports)
        val request = coordinator.requests.single()
        assertEquals(EditCommitMode.SAVE_COPY, request.mode)
        assertEquals(GIF_MIME_TYPE, request.mimeType)
        assertEquals("gif", request.extension)
        assertEquals(EditMetadataPolicy.REMOVE, request.metadata)
        assertEquals(EditorCommitStage.Committing(EditCommitMode.SAVE_COPY, id), model.state.value.commit)
        coordinator.progress(id).value = commit(EditCommitMode.SAVE_COPY, EditCommitPhase.DONE)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.SAVE_COPY, result)), model.state.value.exit)
        assertTrue(engine.discarded.isEmpty())
    }

    @Test fun `replace original asks Android first and then replaces in place`() {
        val model = edited()
        model.choosing()
        model.chooseReplace(locationGranted = true)
        idle()
        assertEquals(listOf(item.key), coordinator.consents)
        assertTrue(model.takeConsent() != null)
        model.consentResult(approved = true)
        idle()
        assertEquals(EditCommitMode.REPLACE, coordinator.requests.single().mode)
        coordinator.progress(id).value = commit(EditCommitMode.REPLACE, EditCommitPhase.DONE)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.REPLACE, result)), model.state.value.exit)
    }

    @Test fun `an export failure keeps the editor open and a refused commit discards the staged file`() {
        engine.exportResult = EditError(EditFailure.VERIFY_FAILED).left()
        val model = edited()
        model.choosing()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.VERIFY_FAILED)),
            model.state.value.commit)
        assertTrue(coordinator.requests.isEmpty())
        model.dismissCommit()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        assertNull(model.state.value.exit)
        engine.exportResult = gifStaged().right()
        coordinator.commitResult = EditCommitFailure.BUSY.left()
        model.choosing()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Commit(EditCommitFailure.BUSY)),
            model.state.value.commit)
        assertEquals(listOf(gifStaged()), engine.discarded)
    }

    @Test fun `a restored consent approved before the animated session opens waits and then replaces`() {
        val saved = SavedStateHandle()
        val first = edited(saved)
        first.choosing()
        first.chooseReplace(locationGranted = true)
        idle()
        assertTrue(first.takeConsent() != null)
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val second = models.animated(engine, coordinator, restored)
        assertEquals(EditorCommitStage.ConsentPending, second.state.value.commit)
        second.consentResult(approved = true)
        assertEquals(EditorCommitStage.Exporting(EditCommitMode.REPLACE), second.state.value.commit)
        idle()
        assertTrue(coordinator.requests.isEmpty())
        second.open(item)
        idle()
        assertEquals(EditCommitMode.REPLACE, coordinator.requests.single().mode)
        assertEquals(listOf(1..5 to EditMetadataPolicy.KEEP), engine.exports)
    }

    @Test fun `cancel during the export discards it and process death does not start it again`() {
        engine.exportGate = CompletableDeferred()
        val saved = SavedStateHandle()
        val model = edited(saved)
        model.choosing()
        model.chooseCopy()
        idle()
        model.back()
        assertEquals(EditorCommitStage.None, model.state.value.commit)
        model.choosing()
        model.chooseCopy()
        idle()
        val restored = models.animated(engine, coordinator, saved)
        restored.open(item)
        idle()
        assertEquals(EditorCommitStage.None, restored.state.value.commit)
        assertEquals(TrimSpan(100, 550), restored.state.value.trim)
        assertEquals(2, engine.exports.size)
        assertFalse(restored.state.value.busy)
    }
}
